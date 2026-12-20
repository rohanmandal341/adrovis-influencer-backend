package com.adrovis.influencer.controller;

import com.adrovis.influencer.campaign.access.ApplyAccessResponse;
import com.adrovis.influencer.campaign.access.CampaignApplyAccessService;
import com.adrovis.influencer.campaign.access.GuestApplyCookie;
import com.adrovis.influencer.dto.ApiResponse;
import com.adrovis.influencer.dto.CampaignFilterRequest;
import com.adrovis.influencer.dto.PublicCampaignResponse;
import com.adrovis.influencer.service.CampaignService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.adrovis.influencer.campaign.access.ZeroBridge;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/campaigns")
@RequiredArgsConstructor
public class CampaignController {

    private final CampaignService campaignService;
    private final CampaignApplyAccessService applyAccess;
    private final GuestApplyCookie guestCookies;
    private final ZeroBridge zero;

    private String reference(ObjectNode input, String fallback){
        String device=input==null?"":input.path("zeroDevice").asText("");
        return device.matches("[a-f0-9]{64}")?guestCookies.hash("zero:"+device):fallback;
    }

    @PostMapping("/zero-profile")
    public ResponseEntity<?> guestDetails(@RequestBody ObjectNode input,@AuthenticationPrincipal Jwt account){
        java.util.Map<?,?> saved=java.util.Map.of();
        String session=reference(input,null);
        if(session!=null && account!=null){
            saved=zero.previous(session,applyAccess.guestAccountEmail(account));
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(ApiResponse.ok(saved));
    }

    /** Preserves public campaign discovery and the existing filter contract. */
    @GetMapping
    public ResponseEntity<ApiResponse<Page<PublicCampaignResponse>>> getPublicCampaigns(
            @ModelAttribute CampaignFilterRequest filter) {
        Page<PublicCampaignResponse> campaigns = campaignService.getFilteredCampaigns(filter);
        return ResponseEntity.ok()
                .header("Cache-Control", "public, max-age=0, s-maxage=60")
                .body(ApiResponse.ok(campaigns));
    }

    /** Preserves public campaign details without exposing the direct application destination. */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<PublicCampaignResponse>> getCampaignDetails(@PathVariable UUID id) {
        PublicCampaignResponse campaign = campaignService.getCampaignById(id);
        return ResponseEntity.ok(ApiResponse.ok(campaign));
    }

    @Value("${app.campaign-views.batch-enabled:false}")
    private boolean batchCampaignViews;

    @GetMapping("/{id}/brief")
    public ResponseEntity<ApiResponse<PublicCampaignResponse>> getPublicBrief(@PathVariable UUID id) {
        if (!batchCampaignViews) {
            return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(ApiResponse.ok(campaignService.getCampaignById(id)));
        }
        return ResponseEntity.ok()
                .header("Cache-Control", "public, max-age=0, s-maxage=60")
                .body(ApiResponse.ok(campaignService.getCampaignBrief(id)));
    }

    /**
     * Application Link Proxy:
     * Logs the click-through / analytics and securely redirects the creator
     * to the pre-filled Google Form without exposing destination links up-front.
     */
    @GetMapping("/{id}/apply")
    public ResponseEntity<Void> applyToCampaign(
            @PathVariable UUID id,
            @CookieValue(name = GuestApplyCookie.NAME, required = false) String guest,
            @AuthenticationPrincipal Jwt account,
            HttpServletResponse response) {
        if (account==null) {
            String identity=guestCookies.identity(guest);
            var state=zero.call(id,guestCookies.hash(identity),null);
            if(state!=null && !"OFF".equals(state.path("status").asText()))
                return ResponseEntity.status(HttpStatus.FOUND).location(URI.create("https://brandcollabz.in/campaigns/"+id))
                    .header(HttpHeaders.CACHE_CONTROL,"no-store").build();
        }
        ApplyAccessResponse result = grantAccess(id, guest, account, response);
        String destination = (result.getApplicationUrl() != null && !result.getApplicationUrl().isBlank())
                ? result.getApplicationUrl()
                : campaignService.getApplicationDestination(id);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(destination))
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }

    /** Returns a gated JSON destination (with pre-filled form URL or missing profile fields). */
    @PostMapping("/{id}/apply-access")
    public ResponseEntity<?> applyAccess(
            @RequestBody(required=false) ObjectNode input,
            @PathVariable UUID id,
            @CookieValue(name = GuestApplyCookie.NAME, required = false) String guest,
            @AuthenticationPrincipal Jwt account,
            HttpServletResponse response) {
        if(account==null) {
            String identity=guestCookies.identity(guest);
            if(!identity.equals(guest)) guestCookies.write(response,identity);
            String hash=guestCookies.hash(identity);
            campaignService.getApplicationDestination(id);
            String session=reference(input,hash);
            if(input!=null) input.remove("zeroDevice");
            var state=zero.call(id,session,input);
            if(input!=null && !input.path("testCode").asText("").isBlank() &&
                    (state==null || "OFF".equals(state.path("status").asText())))
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"Guest testing is disabled.");
            if(state!=null && !"OFF".equals(state.path("status").asText())) {
                if(!"READY".equals(state.path("status").asText()))
                    return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(ApiResponse.ok(state));
                var grant=applyAccess.grantGuest(id,hash,ZeroBridge.vault(state),state.path("test").asBoolean());
                return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(ApiResponse.ok(grant));
            }
            guest=identity;
        }
        ApplyAccessResponse result = grantAccess(id, guest, account, response);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.ok(result));
    }

    /** Validates the destination and atomically enforces the selected guest policy before recording a click. */
    private ApplyAccessResponse grantAccess(UUID id, String raw, Jwt account, HttpServletResponse response) {
        if (account != null) {
            return applyAccess.grantWithPrefill(id, null, account);
        }
        String identity = guestCookies.identity(raw);
        ApplyAccessResponse result = applyAccess.grantWithPrefill(id, guestCookies.hash(identity), null);
        if (!identity.equals(raw)) {
            guestCookies.write(response, identity);
        }
        return result;
    }
}