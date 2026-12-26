package com.adrovis.influencer.maintenance;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * During maintenance, visitors can read but not act. Admins keep full access. Payment confirmations still pass,
 * because that money has already been taken. Runs after security, so roles come from the verified token.
 */
@Configuration(proxyBeanMethods = false)
class MaintenanceGuard implements WebMvcConfigurer, HandlerInterceptor {

    private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> ALWAYS = Set.of("/api/v1/webhooks/razorpay", "/api/v1/payments/verify");
    private final ObjectProvider<SiteStatus> status;

    MaintenanceGuard(ObjectProvider<SiteStatus> status) {
        this.status = status;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String path = ServletRequestPathUtils.getCachedPathValue(request);
        boolean reading = READS.contains(request.getMethod()) && !path.endsWith("/apply");
        SiteStatus site = reading || ALWAYS.contains(path) ? null : status.getIfAvailable();
        if (site == null || !site.current().maintenance() || admin()) {
            return true;
        }
        response.setStatus(503);
        response.setHeader("Retry-After", "300");
        response.setContentType("application/json");
        response.getWriter().write("{\"success\":false,\"errorCode\":\"MAINTENANCE\","
                + "\"message\":\"The website is under maintenance. Please try again later.\"}");
        return false;
    }

    private static boolean admin() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(role -> "ROLE_ADMIN".equals(role.getAuthority()));
    }
}
