package com.adrovis.influencer.marketing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lets the marketing service re-read events, so a missed delivery is always recoverable. */
@RestController
@ConditionalOnProperty(name = "app.marketing.events-enabled", havingValue = "true")
class MarketingEventsController {

    private final MarketingEvents events;
    private final String key;

    MarketingEventsController(MarketingEvents events, @Value("${app.marketing.internal-key:}") String key) {
        if (key.length() < 32) {
            throw new IllegalStateException("Set MARKETING_INTERNAL_KEY to 32+ characters");
        }
        this.events = events;
        this.key = key;
    }

    @GetMapping(MarketingConfiguration.PATH)
    ResponseEntity<?> list(@RequestHeader(name = "X-Marketing-Key", required = false) String given,
                           @RequestParam(name = "after", defaultValue = "0") long after,
                           @RequestParam(name = "limit", defaultValue = "200") int limit) {
        if (given == null || !MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false));
        }
        List<MarketingEvents.Row> rows = events.page(after, Math.max(1, Math.min(500, limit)));
        return ResponseEntity.ok(Map.of("events", rows.stream().map(events::payload).filter(java.util.Objects::nonNull).toList(),
                "next", rows.isEmpty() ? after : rows.get(rows.size() - 1).id()));
    }
}
