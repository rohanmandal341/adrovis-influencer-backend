package com.adrovis.influencer.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.ObjectPostProcessor;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfigurationSource;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    // ADDED: logger used by unauthorized()
    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);


    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, @Qualifier("coreCorsSource") CorsConfigurationSource coreCorsSource)
            throws Exception {
        JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        return http
                .cors(cors -> cors.configurationSource(coreCorsSource))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> unauthorized(response, error))
                        .accessDeniedHandler((request, response, error) -> error(response, 403, "FORBIDDEN")))
                .oauth2ResourceServer(resource -> resource
                        .withObjectPostProcessor(new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                            /** Returns sanitized 503 for identity-service outages instead of leaking an authentication exception. */
                            @Override
                            public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
                                filter.setAuthenticationFailureHandler(
                                        (request, response, error) -> unauthorized(response, error));
                                return filter;
                            }
                        })
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, error) -> unauthorized(response, error))
                        .accessDeniedHandler((request, response, error) -> error(response, 403, "FORBIDDEN")))
                .authorizeHttpRequests(routes -> routes
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.POST,"/api/v1/campaigns/zero-profile").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/api/v1/health", "/api/v1/site-status",
                                "/api/v1/campaigns", "/api/v1/campaigns/{id}", "/api/v1/campaigns/{id}/brief",
                                "/api/v1/campaigns/{id}/apply").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/inquiries",
                                "/api/v1/analytics/track", "/api/v1/analytics/heartbeat",
                                "/api/v1/analytics/conversion", "/api/v1/analytics/lead",
                                "/api/v1/analytics/event", "/api/v1/analytics/identify",
                                "/api/v1/campaigns/{id}/apply-access").permitAll()
                        .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**",
                                "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        // Razorpay cannot send user Bearer tokens; its controller requires a verified HMAC signature.
                        .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/razorpay").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments/create-order","/api/v1/payments/create-checkout",
                                "/api/v1/payments/verify", "/api/v1/newsletter/subscribe").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/account/me", "/api/v1/campaigns/prefill-profile").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/campaigns/prefill-profile").authenticated()
                        .requestMatchers("/api/v1/collector/**", "/api/v1/inquiries/**", "/api/v1/inquiries",
                                "/api/v1/newsletter/subscribers", "/api/v1/analytics/**",
                                "/api/v1/admin/**", "/api/v1/agencies", "/api/v1/agencies/**").hasRole("ADMIN")
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/portal/publisher-profiles"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/portal/publisher-profiles/me"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/portal/campaigns"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/portal/campaigns",
                                "/api/v1/portal/campaigns/{id}"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/portal/campaigns/{campaignId}/application-form/versions"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/portal/campaigns/{campaignId}/application-form"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")
                        .requestMatchers(
                                HttpMethod.PUT,
                                "/api/v1/portal/campaigns/{campaignId}/application-settings"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")
                        .requestMatchers(
                                HttpMethod.PUT,
                                "/api/v1/portal/campaigns/{campaignId}/draft",
                                "/api/v1/portal/campaigns/{campaignId}/details"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.DELETE,
                                "/api/v1/portal/campaigns/{campaignId}"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/portal/campaigns/{campaignId}/publish",
                                "/api/v1/portal/campaigns/{campaignId}/pause",
                                "/api/v1/portal/campaigns/{campaignId}/resume",
                                "/api/v1/portal/campaigns/{campaignId}/close"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/campaigns/managed",
                                "/api/v1/campaigns/managed/{campaignId}"
                        ).permitAll()

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/campaigns/managed/{campaignId}/application-form"
                        ).hasRole("CREATOR")
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/campaigns/managed/{campaignId}/applications"
                        ).hasRole("CREATOR")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/users/me/campaign-applications",
                                "/api/v1/users/me/campaign-applications/{applicationId}"
                        ).hasRole("CREATOR")
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/portal/campaigns/{campaignId}/applications",
                                "/api/v1/portal/campaigns/{campaignId}/applications/{applicationId}"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.PATCH,
                                "/api/v1/portal/campaigns/{campaignId}/applications/{applicationId}/status"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/users/me/campaign-applications/{applicationId}/updates"
                        ).hasRole("CREATOR")
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/portal/dashboard/overview",
                                "/api/v1/portal/dashboard/campaigns",
                                "/api/v1/portal/dashboard/campaigns/{campaignId}/applications",
                                "/api/v1/portal/dashboard/campaigns/{campaignId}/applications/export"
                        ).hasAnyRole("BRAND", "AGENCY", "ADMIN")
                        .anyRequest().denyAll())
                .build();
    }

    /** Separates invalid credentials from an unavailable trusted account check. */
    private static void unauthorized(HttpServletResponse response, Exception exception) throws IOException {
        log.warn("Auth rejected: {} - {}", exception.getClass().getSimpleName(), exception.getMessage());
        if (exception instanceof AuthenticationServiceException) {
            error(response, 503, "AUTHENTICATION_UNAVAILABLE");
        } else {
            response.setHeader("WWW-Authenticate", "Bearer");
            error(response, 401, "UNAUTHORIZED");
        }
    }

    /** Writes a minimal security error without token, exception or infrastructure details. */
    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"success\":false,\"errorCode\":\"" + code + "\"}");
    }
}