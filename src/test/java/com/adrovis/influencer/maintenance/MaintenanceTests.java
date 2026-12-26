package com.adrovis.influencer.maintenance;

import com.adrovis.influencer.config.CorsConfig;
import com.adrovis.influencer.security.CurrentAccount;
import com.adrovis.influencer.security.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = {SiteStatusController.class, MaintenanceTests.Routes.class}, properties = {
        "spring.profiles.active=test", "adrovis.frontend-origin=https://app.example.com"})
@Import({SecurityConfig.class, CorsConfig.class, CurrentAccount.class, MaintenanceTests.Routes.class})
class MaintenanceTests {

    private static final String ID = "7c0de4a2-32c5-4c5e-9d1c-3a6f4f7f2b10";
    @Autowired private MockMvc mvc;
    @MockBean private JwtDecoder decoder;
    @MockBean private SiteStatus status;

    @BeforeEach
    void accounts() {
        for (String role : new String[]{"ADMIN", "CREATOR"}) {
            when(decoder.decode(role)).thenReturn(Jwt.withTokenValue(role).header("alg", "RS256").subject(ID)
                    .claim("roles", java.util.List.of(role)).claim("account_email", "team@example.com").build());
        }
        set(true);
    }

    private void set(boolean on) {
        when(status.current()).thenReturn(new SiteStatus.State(on, "Back soon", "team@example.com", null));
    }

    @Test
    void visitorsReadButCannotAct() throws Exception {
        mvc.perform(get("/api/v1/campaigns")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/campaigns/" + ID + "/apply")).andExpect(status().isServiceUnavailable());
        mvc.perform(post("/api/v1/inquiries").header("Origin", "https://app.example.com"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.errorCode").value("MAINTENANCE"))
                .andExpect(header().string("Access-Control-Allow-Origin", "https://app.example.com"));
        mvc.perform(post("/api/v1/payments/create-order").header("Authorization", "Bearer CREATOR"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void takenPaymentsAndAdminsPass() throws Exception {
        mvc.perform(post("/api/v1/webhooks/razorpay")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/payments/verify").header("Authorization", "Bearer CREATOR")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/inquiries").header("Authorization", "Bearer ADMIN")).andExpect(status().isOk());
    }

    @Test
    void goingLiveRestoresActions() throws Exception {
        set(false);
        mvc.perform(post("/api/v1/inquiries")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/campaigns/" + ID + "/apply")).andExpect(status().isOk());
    }

    @Test
    void anyoneReadsTheSwitchButOnlyAdminsChangeIt() throws Exception {
        mvc.perform(get("/api/v1/site-status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.maintenance").value(true)).andExpect(jsonPath("$.message").value("Back soon"))
                .andExpect(jsonPath("$.updatedBy").doesNotExist());
        String body = "{\"maintenance\":false,\"message\":\" Hi \"}";
        mvc.perform(put("/api/v1/admin/site-status").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/admin/site-status").header("Authorization", "Bearer CREATOR").contentType("application/json")
                .content(body)).andExpect(status().isForbidden());
        when(status.change(anyBoolean(), any(), any())).thenReturn(new SiteStatus.State(false, "Hi", "team@example.com", null));
        mvc.perform(put("/api/v1/admin/site-status").header("Authorization", "Bearer ADMIN").contentType("application/json")
                .content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.maintenance").value(false));
        verify(status).change(false, "Hi", "team@example.com");
    }

    @Test
    void aFailedSaveIsReported() throws Exception {
        when(status.change(anyBoolean(), any(), any())).thenThrow(new DataAccessResourceFailureException("down"));
        mvc.perform(put("/api/v1/admin/site-status").header("Authorization", "Bearer ADMIN").contentType("application/json")
                .content("{\"maintenance\":true}")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("SITE_STATUS_NOT_SAVED"));
        mvc.perform(put("/api/v1/admin/site-status").header("Authorization", "Bearer ADMIN").contentType("application/json")
                .content("{}")).andExpect(status().isBadRequest());
    }

    /** Stand-ins for the real routes, so only the guard is under test. */
    @RestController
    static class Routes {
        @GetMapping({"/api/v1/campaigns", "/api/v1/campaigns/{id}/apply"}) String read() { return "ok"; }
        @PostMapping({"/api/v1/inquiries", "/api/v1/payments/create-order", "/api/v1/payments/verify",
                "/api/v1/webhooks/razorpay"}) String act() { return "ok"; }
    }
}
