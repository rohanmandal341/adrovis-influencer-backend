package com.adrovis.influencer.maintenance;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the real SQL file on the disposable local database, twice, as someone might paste it twice. */
@EnabledIfEnvironmentVariable(named = "MARKETING_TEST_DATABASE_URL", matches = ".+")
class SiteStatusDatabaseTests {

    @Test
    void switchSurvivesARestartAndAMissingTableMeansLive() throws Exception {
        String url = System.getenv("MARKETING_TEST_DATABASE_URL");
        if (!url.startsWith("jdbc:postgresql://127.0.0.1:") || !url.endsWith("/marketing_core_test")) {
            throw new IllegalStateException("Only the disposable local test database is permitted");
        }
        DriverManagerDataSource source = new DriverManagerDataSource(url, "postgres", "");
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute("DROP TABLE IF EXISTS public.site_status");
        assertThat(new SiteStatus(source).current().maintenance()).isFalse();
        String sql = new String(new ClassPathResource("db/manual/007_site_status.sql").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        jdbc.execute(sql);
        SiteStatus status = new SiteStatus(source);
        assertThat(status.current().maintenance()).isFalse();
        status.change(true, "Back at 6", "team@example.com");
        jdbc.execute(sql);
        SiteStatus.State restarted = new SiteStatus(source).current();
        assertThat(restarted.maintenance()).isTrue();
        assertThat(restarted.message()).isEqualTo("Back at 6");
        assertThat(restarted.updatedBy()).isEqualTo("team@example.com");
        assertThat(status.change(false, "", "team@example.com").maintenance()).isFalse();
    }
}
