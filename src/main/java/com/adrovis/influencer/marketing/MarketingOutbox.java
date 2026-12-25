package com.adrovis.influencer.marketing;

import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records that a campaign or application changed, in the caller's transaction. The row and the change commit together,
 * so an approval can never be saved without its event. Does nothing until marketing events are switched on.
 */
@Component
public class MarketingOutbox {

    private final JdbcTemplate jdbc;
    private final boolean enabled;

    public MarketingOutbox(@Qualifier("primaryDataSource") DataSource dataSource,
                           @Value("${app.marketing.events-enabled:false}") boolean enabled) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.enabled = enabled;
    }

    /** @param newlyApproved true only when this change is the approval itself; it sets the batch the campaign joins */
    @Transactional(value = "primaryTransactionManager", propagation = Propagation.MANDATORY)
    public void campaign(String source, UUID campaignId, boolean newlyApproved) {
        if (enabled) {
            jdbc.update("INSERT INTO public.marketing_event_outbox(kind, source, campaign_id) VALUES (?, ?, ?)",
                    newlyApproved ? "APPROVED" : "CHANGED", source, campaignId);
        }
    }

    @Transactional(value = "primaryTransactionManager", propagation = Propagation.MANDATORY)
    public void application(UUID campaignId, UUID applicationId) {
        if (enabled) {
            jdbc.update("INSERT INTO public.marketing_event_outbox(kind, source, campaign_id, application_id) "
                    + "VALUES ('APPLICATION', 'MANAGED', ?, ?)", campaignId, applicationId);
        }
    }
}
