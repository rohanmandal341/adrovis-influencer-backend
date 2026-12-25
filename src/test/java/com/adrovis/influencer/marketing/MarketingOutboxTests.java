package com.adrovis.influencer.marketing;

import com.adrovis.influencer.entity.CampaignEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Uses its own disposable local database. See the marketing service's TEST_REPORT.md for the commands. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "MARKETING_TEST_DATABASE_URL", matches = ".+")
class MarketingOutboxTests {

    private static final String SECRET = "0123456789012345678901234567890123";
    private LocalContainerEntityManagerFactoryBean factory;
    private jakarta.persistence.EntityManager entities;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private MarketingOutbox outbox;
    private MarketingEvents events;

    @BeforeAll
    void connect() throws Exception {
        String url = System.getenv("MARKETING_TEST_DATABASE_URL");
        if (!url.startsWith("jdbc:postgresql://127.0.0.1:") || !url.endsWith("/marketing_core_test")) {
            throw new IllegalStateException("Only the disposable local test database is permitted");
        }
        DriverManagerDataSource source = new DriverManagerDataSource(url, "postgres", "");
        jdbc = new JdbcTemplate(source);
        factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPackagesToScan("com.adrovis.influencer.entity", "com.adrovis.influencer.campaignmanagement");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "update",
                "hibernate.physical_naming_strategy", "org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy"));
        factory.afterPropertiesSet();
        entities = SharedEntityManagerCreator.createSharedEntityManager(factory.getObject());
        transactions = new TransactionTemplate(new JpaTransactionManager(factory.getObject()));
        try (var stream = new ClassPathResource("db/manual/006_marketing_event_outbox.sql").getInputStream()) {
            jdbc.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        outbox = new MarketingOutbox(source, true);
        events = new MarketingEvents(source, new ObjectMapper(), "https://brandcollabz.in");
    }

    @AfterAll
    void close() {
        factory.destroy();
    }

    @BeforeEach
    void empty() {
        jdbc.execute("DELETE FROM public.marketing_event_outbox");
        jdbc.execute("DELETE FROM public.managed_campaigns");
        jdbc.execute("DELETE FROM public.campaigns");
    }

    private UUID campaign(String status, boolean active) {
        CampaignEntity entity = CampaignEntity.builder().brandName("Brand").campaignTitle("Cafe visit").campaignType("PAID")
                .applicationFormUrl("https://forms.example/" + UUID.randomUUID()).approvalStatus(status).isActive(active)
                .canonicalData(Map.of("eligibility", Map.of("minimum_followers", 5000, "gender", "FEMALE",
                        "locations", List.of("Mumbai")), "categories", List.of("Food"),
                        "compensation", Map.of("creator_payout", "₹2,000"))).build();
        entities.persist(entity);
        return entity.getId();
    }

    @Test
    void approvalAndEventCommitTogether() {
        UUID id = transactions.execute(status -> {
            UUID created = campaign("APPROVED", true);
            outbox.campaign("SCRAPED", created, true);
            return created;
        });
        transactions.executeWithoutResult(status -> {
            outbox.campaign("SCRAPED", campaign("APPROVED", true), true);
            status.setRollbackOnly();
        });
        var rows = events.page(0, 10);
        assertThat(rows).hasSize(1);
        var event = events.payload(rows.get(0));
        assertThat(event.path("type").asText()).isEqualTo("CAMPAIGN_APPROVED");
        assertThat(event.path("approvedAt").asText()).isEqualTo(rows.get(0).occurredAt().toString());
        assertThat(event.path("applicationUrl").asText()).isEqualTo("https://brandcollabz.in/campaigns/" + id);
        assertThat(event.path("genders").toString()).isEqualTo("[\"FEMALE\"]");
        assertThat(event.path("minFollowers").asInt()).isEqualTo(5000);
        assertThat(event.path("payout").asText()).isEqualTo("₹2,000");
    }

    @Test
    void laterStateWinsAndApprovalTimeStays() {
        UUID id = transactions.execute(status -> campaign("APPROVED", true));
        transactions.executeWithoutResult(status -> outbox.campaign("SCRAPED", id, true));
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE public.campaigns SET approval_status = 'REJECTED', is_active = false WHERE id = ?", id);
            outbox.campaign("SCRAPED", id, false);
        });
        var rows = events.page(0, 10);
        assertThat(events.payload(rows.get(0)).path("type").asText()).isEqualTo("CAMPAIGN_CANCELLED");
        assertThat(events.payload(rows.get(1)).path("approvedAt").asText()).isEqualTo(rows.get(0).occurredAt().toString());
        jdbc.update("DELETE FROM public.campaigns WHERE id = ?", id);
        var deleted = events.payload(rows.get(1));
        assertThat(deleted.path("type").asText()).isEqualTo("CAMPAIGN_CANCELLED");
        assertThat(deleted.has("name")).isFalse();
    }

    @Test
    void announcesOlderApprovalsOnceWithoutAnApprovalTime() {
        transactions.executeWithoutResult(status -> {
            campaign("APPROVED", true);
            campaign("PENDING", false);
        });
        assertThat(events.announceMissing()).isEqualTo(1);
        assertThat(events.announceMissing()).isZero();
        assertThat(events.payload(events.page(0, 10).get(0)).has("approvedAt")).isFalse();
    }

    @Test
    void readsManagedCampaignDetails() {
        UUID publisher = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        String details = "{\"advertisedBrand\":{\"name\":\"Glow\"},\"categories\":[\"Beauty\"],\"product\":{\"name\":\"Serum\"},"
                + "\"compensation\":{\"cashAmount\":5000.00},\"eligibility\":{\"minimumFollowers\":1000,\"maximumFollowers\":50000,"
                + "\"genders\":[\"MALE\"],\"locations\":{\"scope\":\"SELECTED_LOCATIONS\",\"states\":[],\"cities\":[\"Pune\"]}},"
                + "\"timeline\":{\"applicationMode\":\"ROLLING\",\"closesAt\":\"2027-01-01T00:00:00Z\"},"
                + "\"deliverables\":[{\"platform\":\"INSTAGRAM\",\"type\":\"REEL\",\"quantity\":2}],\"guidelines\":[]}";
        jdbc.execute("SET session_replication_role = replica");
        jdbc.update("INSERT INTO public.campaign_publisher_profiles(id, owner_account_id, publisher_type, display_name, version, "
                + "created_at, updated_at) VALUES (?, ?, 'BRAND', 'Publisher', 0, now(), now())", publisher, UUID.randomUUID());
        jdbc.update("INSERT INTO public.managed_campaigns(id, publisher_profile_id, created_by_account_id, title, "
                + "collaboration_type, status, version, published_at, created_at, updated_at, application_mode, details) "
                + "VALUES (?, ?, ?, 'Serum launch', (SELECT 'PAID'), 'PUBLISHED', 1, now(), now(), now(), 'PLATFORM', "
                + "CAST(? AS jsonb))", id, publisher, UUID.randomUUID(), details);
        assertThat(events.announceMissing()).isEqualTo(1);
        var event = events.payload(events.page(0, 10).get(0));
        assertThat(event.path("type").asText()).isEqualTo("CAMPAIGN_APPROVED");
        assertThat(event.path("brand").asText()).isEqualTo("Glow");
        assertThat(event.path("payout").asText()).isEqualTo("₹5000");
        assertThat(event.path("locations").toString()).isEqualTo("[\"Pune\"]");
        assertThat(event.path("allLocations").asBoolean()).isFalse();
        assertThat(event.path("endsAt").asText()).isEqualTo("2027-01-01T00:00:00Z");
        assertThat(event.path("deliverables").toString()).isEqualTo("[\"2 reel\"]");
    }

    @Test
    void publishesSignedEventsAndKeepsFailuresForRetry() throws Exception {
        transactions.executeWithoutResult(status -> outbox.campaign("SCRAPED", campaign("APPROVED", true), true));
        AtomicReference<String> seen = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/v1/internal/events", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var headers = exchange.getRequestHeaders();
            boolean first = seen.get() == null;
            try {
                if (MarketingConfiguration.sign(SECRET, headers.getFirst("X-Marketing-Timestamp") + "." + body)
                        .equals(headers.getFirst("X-Marketing-Signature"))) {
                    seen.set(body);
                }
            } catch (java.security.GeneralSecurityException exception) {
                throw new IllegalStateException(exception);
            }
            exchange.sendResponseHeaders(first ? 500 : 200, -1);
            exchange.close();
        });
        server.start();
        try {
            var publisher = new MarketingConfiguration.Publisher(events, new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), SECRET);
            publisher.publish();
            assertThat(seen.get()).contains("CAMPAIGN_APPROVED");
            assertThat(jdbc.queryForObject("SELECT attempts FROM public.marketing_event_outbox", Integer.class)).isEqualTo(1);
            jdbc.update("UPDATE public.marketing_event_outbox SET available_at = now()");
            publisher.publish();
            assertThat(jdbc.queryForObject("SELECT delivered_at IS NOT NULL FROM public.marketing_event_outbox", Boolean.class)).isTrue();
        } finally {
            server.stop(0);
        }
    }
}
