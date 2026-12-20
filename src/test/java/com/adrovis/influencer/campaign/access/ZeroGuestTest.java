package com.adrovis.influencer.campaign.access;

import com.adrovis.influencer.entity.CampaignEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ZeroGuestTest {
    @Test void guestOnlySuppliesProvidedFields() {
        var row=new ObjectMapper().createObjectNode().put("name","Test User").put("phone","9876543210").put("city","Karjat").put("state","Maharashtra").put("gender","Prefer not to say");
        var vault=ZeroBridge.vault(row);
        assertFalse(vault.getScalarValues().containsKey("email"));
        assertFalse(vault.getScalarValues().containsKey("gender"));
        assertEquals("+919876543210",vault.getScalarValues().get("phone_e164"));
        var campaign=CampaignEntity.builder().canonicalData(new HashMap<>(Map.of("form_prefill_map",List.of(
            Map.of("entry_id","entry.123","semantic_key","city","field_type","TEXT"),
            Map.of("entry_id","entry.234","semantic_key","confirm_yes","field_type","TEXT"),
            Map.of("entry_id","entry.345","semantic_key","followers_count","required",true))))).build();
        var builder=new FormPrefillUrlBuilder();
        var result=builder.guest(campaign,"https://docs.google.com/forms/d/e/123/viewform",vault);
        assertEquals("READY",result.getStatus());
        assertTrue(result.getApplicationUrl().contains("123=Karjat"));
        assertFalse(result.getApplicationUrl().contains("234"));
        assertFalse(builder.guest(campaign,"https://example.org/form",vault).getApplicationUrl().contains("Karjat"));
    }
}
