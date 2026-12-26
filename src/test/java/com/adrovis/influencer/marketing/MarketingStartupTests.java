package com.adrovis.influencer.marketing;

import com.fasterxml.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class MarketingStartupTests {

    private final WebApplicationContextRunner application = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebMvcAutoConfiguration.class, SecurityAutoConfiguration.class))
            .withUserConfiguration(App.class);

    @Configuration
    @ComponentScan(basePackages = "com.adrovis.influencer.marketing",
            excludeFilters = @ComponentScan.Filter(type = org.springframework.context.annotation.FilterType.REGEX, pattern = ".*Tests.*"))
    static class App {

        @Bean
        DataSource primaryDataSource() {
            return mock(DataSource.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @Test
    void nothingRunsUntilEnabled() {
        application.run(context -> assertThat(context).hasNotFailed().hasSingleBean(MarketingOutbox.class)
                .doesNotHaveBean(MarketingEventsController.class).doesNotHaveBean(MarketingConfiguration.class));
    }

    @Test
    void refusesToStartWithoutSecrets() {
        application.withPropertyValues("app.marketing.events-enabled=true").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void startsWhenConfigured() {
        application.withPropertyValues("app.marketing.events-enabled=true", "app.marketing.url=https://marketing.example",
                "app.marketing.event-secret=" + "s".repeat(32), "app.marketing.internal-key=" + "k".repeat(32))
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(MarketingEventsController.class));
    }
}
