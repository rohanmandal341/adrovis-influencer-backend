package com.adrovis.influencer.maintenance;

import com.adrovis.influencer.security.CurrentAccount;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Everyone may read the switch; only admins see who changed it or change it. */
@RestController
class SiteStatusController {

    static final String ADMIN = "/api/v1/admin/site-status";
    private final SiteStatus status;
    private final CurrentAccount account;

    SiteStatusController(SiteStatus status, CurrentAccount account) {
        this.status = status;
        this.account = account;
    }

    @GetMapping("/api/v1/site-status")
    ResponseEntity<?> read() {
        SiteStatus.State state = status.current();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("maintenance", state.maintenance(), "message", state.message()));
    }

    @GetMapping(ADMIN)
    SiteStatus.State details() {
        return status.current();
    }

    @PutMapping(ADMIN)
    ResponseEntity<?> change(@RequestBody Change change) {
        String message = change.message() == null ? "" : change.message().trim();
        if (change.maintenance() == null || message.length() > 200) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "errorCode", "INVALID_SITE_STATUS",
                    "message", "Choose on or off, and keep the message within 200 characters."));
        }
        try {
            return ResponseEntity.ok(status.change(change.maintenance(), message, account.require().email()));
        } catch (DataAccessException exception) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("success", false,
                    "errorCode", "SITE_STATUS_NOT_SAVED",
                    "message", "The switch was not saved. Check that 007_site_status.sql was run in the core database."));
        }
    }

    record Change(Boolean maintenance, String message) { }
}
