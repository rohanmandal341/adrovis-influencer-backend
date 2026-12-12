package com.adrovis.influencer.service;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "app.campaign-views.batch-enabled", havingValue = "true")
public class CampaignViewBatch {

    private final JdbcTemplate jdbc;

    public CampaignViewBatch(@Qualifier("primaryDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Scheduled(initialDelay = 30000, fixedDelayString = "${app.campaign-views.batch-delay-ms:300000}")
    public void flush() {
        // One statement makes consuming the queue and updating totals atomic.
        jdbc.update("""
                WITH pending AS (
                    SELECT sequence_id FROM public.campaign_view_queue
                    ORDER BY sequence_id
                    LIMIT 10000
                    FOR UPDATE SKIP LOCKED
                ), consumed AS (
                    DELETE FROM public.campaign_view_queue AS queue
                    USING pending
                    WHERE queue.sequence_id = pending.sequence_id
                    RETURNING queue.campaign_id
                ), totals AS (
                    SELECT campaign_id, count(*) AS views
                    FROM consumed GROUP BY campaign_id
                )
                UPDATE public.campaigns AS campaign
                SET views_count = COALESCE(campaign.views_count, 0) + totals.views
                FROM totals WHERE campaign.id = totals.campaign_id
                """);
    }
}
