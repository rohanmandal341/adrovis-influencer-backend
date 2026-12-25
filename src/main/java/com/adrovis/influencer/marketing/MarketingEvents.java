package com.adrovis.influencer.marketing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Turns outbox rows into events. Each campaign event is a full snapshot of the campaign as it is now, so a late or
 * repeated event can never bring back an old approval.
 */
public class MarketingEvents {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final String siteUrl;

    public MarketingEvents(DataSource dataSource, ObjectMapper json, String siteUrl) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.json = json;
        this.siteUrl = siteUrl;
    }

    public record Row(long id, UUID eventId, String kind, String source, UUID campaignId, UUID applicationId,
                      Instant occurredAt) {
    }

    private static final String COLUMNS = " id, event_id, kind, source, campaign_id, application_id, occurred_at ";

    /** Takes a two-minute lease, so two instances do not publish the same row at once. */
    public List<Row> lease(int limit) {
        return jdbc.query("UPDATE public.marketing_event_outbox SET available_at = now() + interval '2 minutes' "
                + "WHERE id IN (SELECT id FROM public.marketing_event_outbox WHERE delivered_at IS NULL "
                + "AND available_at <= now() ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING" + COLUMNS,
                (row, index) -> row(row), limit).stream().sorted(java.util.Comparator.comparingLong(Row::id)).toList();
    }

    public List<Row> page(long after, int limit) {
        return jdbc.query("SELECT" + COLUMNS + "FROM public.marketing_event_outbox WHERE id > ? ORDER BY id LIMIT ?",
                (row, index) -> row(row), after, limit);
    }

    public void delivered(long id) {
        jdbc.update("UPDATE public.marketing_event_outbox SET delivered_at = now(), last_error = NULL WHERE id = ?", id);
    }

    public void failed(long id, String error) {
        jdbc.update("UPDATE public.marketing_event_outbox SET attempts = attempts + 1, last_error = left(?, 200), "
                + "available_at = now() + least(3600, 15 * power(2, least(attempts, 8))) * interval '1 second' WHERE id = ?",
                error, id);
    }

    /** Announces live campaigns that were approved before events existed. They carry no approval time. */
    public int announceMissing() {
        return jdbc.update("""
                INSERT INTO public.marketing_event_outbox(kind, source, campaign_id)
                SELECT 'CHANGED', 'SCRAPED', c.id FROM public.campaigns c WHERE c.approval_status = 'APPROVED' AND c.is_active
                  AND (c.expires_at IS NULL OR c.expires_at > now())
                  AND NOT EXISTS (SELECT 1 FROM public.marketing_event_outbox o WHERE o.campaign_id = c.id)
                UNION ALL
                SELECT 'CHANGED', 'MANAGED', m.id FROM public.managed_campaigns m WHERE m.status = 'PUBLISHED'
                  AND NOT EXISTS (SELECT 1 FROM public.marketing_event_outbox o WHERE o.campaign_id = m.id)
                """);
    }

    private static Row row(java.sql.ResultSet row) throws java.sql.SQLException {
        return new Row(row.getLong("id"), row.getObject("event_id", UUID.class), row.getString("kind"),
                row.getString("source"), row.getObject("campaign_id", UUID.class),
                row.getObject("application_id", UUID.class), row.getTimestamp("occurred_at").toInstant());
    }

    /** @return null when an application no longer exists */
    public ObjectNode payload(Row row) {
        ObjectNode event = json.createObjectNode();
        event.put("eventId", row.eventId().toString()).put("campaignId", row.campaignId().toString())
                .put("occurredAt", row.occurredAt().toString());
        if (row.kind().equals("APPLICATION")) {
            return jdbc.query("SELECT creator_account_id, creator_email, submitted_at "
                    + "FROM public.managed_campaign_applications WHERE id = ?", (found, index) -> event
                    .put("type", "APPLICATION_SUBMITTED").put("applicationId", row.applicationId().toString())
                    .put("accountId", found.getString(1)).put("email", found.getString(2))
                    .put("occurredAt", found.getTimestamp(3).toInstant().toString()), row.applicationId())
                    .stream().findFirst().orElse(null);
        }
        event.put("revision", row.id()).put("source", row.source());
        List<Map<String, Object>> approved = jdbc.queryForList("SELECT occurred_at FROM public.marketing_event_outbox "
                + "WHERE campaign_id = ? AND kind = 'APPROVED' AND id <= ? ORDER BY id DESC LIMIT 1", row.campaignId(), row.id());
        if (!approved.isEmpty()) {
            event.put("approvedAt", ((java.sql.Timestamp) approved.get(0).get("occurred_at")).toInstant().toString());
        }
        boolean found = row.source().equals("SCRAPED") ? scraped(row.campaignId(), event) : managed(row.campaignId(), event);
        if (!found) {
            event.put("type", "CAMPAIGN_CANCELLED"); // Deleted, so there is nothing else to report.
        }
        return event;
    }

    private boolean scraped(UUID id, ObjectNode event) {
        return !jdbc.query("SELECT brand_name, campaign_title, approval_status, is_active, expires_at, canonical_data::text "
                + "FROM public.campaigns WHERE id = ?", (row, index) -> {
                    boolean live = "APPROVED".equals(row.getString(3)) && row.getBoolean(4);
                    event.put("type", live ? "CAMPAIGN_APPROVED" : "CAMPAIGN_CANCELLED");
                    event.put("name", row.getString(2)).put("brand", row.getString(1));
                    event.put("applicationUrl", siteUrl + "/campaigns/" + id);
                    if (row.getTimestamp(5) != null) {
                        event.put("endsAt", row.getTimestamp(5).toInstant().toString());
                    }
                    JsonNode data = read(row.getString(6));
                    JsonNode rules = data.path("eligibility");
                    copy(event, "minFollowers", rules.path("minimum_followers"));
                    copy(event, "minFollowersText", rules.path("minimum_followers_display"));
                    ArrayNode genders = event.putArray("genders");
                    if (rules.path("gender").isTextual()) {
                        genders.add(rules.path("gender").asText());
                    } else if (rules.path("gender").isArray()) {
                        genders.addAll((ArrayNode) rules.path("gender"));
                    }
                    copy(event, "locations", rules.path("locations"));
                    copy(event, "niches", data.path("categories"));
                    copy(event, "deadlineText", data.path("schedule").path("application_deadline"));
                    copy(event, "payout", data.path("compensation").path("creator_payout"));
                    copy(event, "product", data.path("product_name"));
                    copy(event, "requirements", data.path("important_requirements"));
                    copy(event, "deliverables", data.path("deliverables"));
                    return true;
                }, id).isEmpty();
    }

    private boolean managed(UUID id, ObjectNode event) {
        return !jdbc.query("SELECT m.title, m.status, m.published_at, m.details::text, p.display_name "
                + "FROM public.managed_campaigns m JOIN public.campaign_publisher_profiles p ON p.id = m.publisher_profile_id "
                + "WHERE m.id = ?", (row, index) -> {
                    event.put("type", switch (row.getString(2)) {
                        case "PUBLISHED" -> "CAMPAIGN_APPROVED";
                        case "PAUSED" -> "CAMPAIGN_PAUSED";
                        case "CLOSED" -> "CAMPAIGN_CLOSED";
                        case "DRAFT" -> "CAMPAIGN_UPDATED";
                        default -> "CAMPAIGN_CANCELLED";
                    });
                    JsonNode data = read(row.getString(4));
                    event.put("name", row.getString(1));
                    event.put("brand", data.path("advertisedBrand").path("name").asText(row.getString(5)));
                    event.put("applicationUrl", siteUrl + "/campaigns/managed/" + id);
                    if (row.getTimestamp(3) != null) {
                        event.put("startsAt", row.getTimestamp(3).toInstant().toString());
                    }
                    JsonNode timeline = data.path("timeline");
                    boolean fixed = "FIXED".equals(timeline.path("applicationMode").asText());
                    JsonNode end = fixed && timeline.path("applicationDeadline").isTextual()
                            ? timeline.path("applicationDeadline") : timeline.path("closesAt");
                    copy(event, "endsAt", end);
                    JsonNode rules = data.path("eligibility");
                    copy(event, "minFollowers", rules.path("minimumFollowers"));
                    copy(event, "maxFollowers", rules.path("maximumFollowers"));
                    copy(event, "genders", rules.path("genders"));
                    copy(event, "niches", data.path("categories"));
                    JsonNode places = rules.path("locations");
                    boolean everywhere = "COUNTRY".equals(places.path("scope").asText());
                    event.put("allLocations", everywhere);
                    ArrayNode locations = event.putArray("locations");
                    if (!everywhere) {
                        places.path("states").forEach(locations::add);
                        places.path("cities").forEach(locations::add);
                    }
                    JsonNode pay = data.path("compensation");
                    if (pay.path("cashAmount").decimalValue().signum() > 0) {
                        event.put("payout", "₹" + pay.path("cashAmount").decimalValue().stripTrailingZeros().toPlainString());
                    }
                    copy(event, "product", data.path("product").path("name"));
                    copy(event, "requirements", data.path("guidelines"));
                    ArrayNode deliverables = event.putArray("deliverables");
                    for (JsonNode item : data.path("deliverables")) {
                        String text = item.isTextual() ? item.asText() : (item.path("quantity").asText("") + " "
                                + item.path("type").asText("").replace('_', ' ').toLowerCase(java.util.Locale.ROOT)).strip();
                        if (!text.isBlank()) {
                            deliverables.add(text);
                        }
                    }
                    return true;
                }, id).isEmpty();
    }

    private static void copy(ObjectNode event, String field, JsonNode value) {
        if (!value.isMissingNode() && !value.isNull()) {
            event.set(field, value);
        }
    }

    private JsonNode read(String value) {
        try {
            return value == null ? json.createObjectNode() : json.readTree(value);
        } catch (JsonProcessingException exception) {
            return json.createObjectNode();
        }
    }
}
