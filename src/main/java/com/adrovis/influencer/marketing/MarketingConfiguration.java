package com.adrovis.influencer.marketing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/** Everything here exists only when MARKETING_EVENTS_ENABLED=true. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "app.marketing.events-enabled", havingValue = "true")
public class MarketingConfiguration {

    static final String PATH = "/api/v1/internal/marketing/events";

    @Bean
    MarketingEvents marketingEvents(@Qualifier("primaryDataSource") DataSource dataSource, ObjectMapper json,
                                    @Value("${app.marketing.site-url:https://brandcollabz.in}") String siteUrl) {
        return new MarketingEvents(dataSource, json, siteUrl);
    }

    @Bean
    Publisher marketingPublisher(MarketingEvents events, ObjectMapper json, @Value("${app.marketing.url:}") String url,
                                 @Value("${app.marketing.event-secret:}") String secret) {
        return new Publisher(events, json, url, secret);
    }

    /** The route checks its own service key. The existing chain and its deny-by-default rule are unchanged. */
    @Bean
    @Order(1)
    SecurityFilterChain marketingInternalChain(HttpSecurity http) throws Exception {
        return http.securityMatcher(PATH).csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes.anyRequest().permitAll()).build();
    }

    static class Publisher {

        private static final Logger log = LoggerFactory.getLogger(Publisher.class);
        private final MarketingEvents events;
        private final ObjectMapper json;
        private final URI target;
        private final String secret;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

        Publisher(MarketingEvents events, ObjectMapper json, String url, String secret) {
            boolean local = url.startsWith("http://localhost:") || url.startsWith("http://127.0.0.1:");
            if (secret.length() < 32 || !url.startsWith("https://") && !local) {
                throw new IllegalStateException("Set MARKETING_URL to an HTTPS address and MARKETING_EVENT_SECRET to 32+ characters");
            }
            this.events = events;
            this.json = json;
            this.target = URI.create(url + "/api/v1/internal/events");
            this.secret = secret;
        }

        @Scheduled(initialDelay = 20000, fixedDelayString = "${app.marketing.publish-delay-ms:5000}")
        public void publish() {
            for (MarketingEvents.Row row : events.lease(50)) {
                try {
                    ObjectNode payload = events.payload(row);
                    int status = payload == null ? 200 : send(json.writeValueAsString(payload));
                    if (status / 100 == 2) {
                        events.delivered(row.id());
                    } else {
                        events.failed(row.id(), "HTTP " + status);
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception exception) {
                    log.warn("Marketing event {} not delivered: {}", row.id(), exception.getClass().getSimpleName());
                    events.failed(row.id(), exception.getClass().getSimpleName());
                }
            }
        }

        @Scheduled(initialDelay = 60000, fixedDelay = 900000)
        public void announceMissing() {
            events.announceMissing();
        }

        private int send(String body) throws Exception {
            String time = String.valueOf(Instant.now().getEpochSecond());
            return http.send(HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json").header("X-Marketing-Source", "core")
                    .header("X-Marketing-Timestamp", time).header("X-Marketing-Signature", sign(secret, time + "." + body))
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    static String sign(String secret, String value) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }
}
