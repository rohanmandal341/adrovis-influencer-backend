package com.adrovis.influencer.campaign.access;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/** Only CORE knows the guest cookie. The campaign service sees a one-way reference. */
@Component
public class ZeroBridge {
    private final RestClient client;
    private final String key;

    public ZeroBridge(@Value("${ZERO_BRIDGE_KEY:}") String key,
                      @Value("${ZERO_CAMPAIGN_URL:https://brandcollabz-campaign-service.onrender.com}") String url) {
        this.key=key;
        if (!key.isBlank() && (key.length()<32 || !url.startsWith("https://")))
            throw new IllegalStateException("Set an HTTPS campaign endpoint and a long Zero bridge key");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3500);
        factory.setReadTimeout(12000);
        client=RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    public Map<?,?> previous(String session, String email){
        if(key.isBlank()||email==null||email.isBlank())return Map.of();
        try{
            return client.post().uri("/api/v1/internal/zero/profile").header("X-Zero-Key",key)
                .body(Map.of("visitor",session,"email",email)).retrieve().body(Map.class);
        } catch(Exception ignored){return Map.of();}
    }

    public JsonNode call(UUID id, String guest, ObjectNode input) {
        if (key.isBlank()) return null; // disabled until both services are configured
        ObjectNode body=input==null?com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode():input.deepCopy();
        body.put("campaign",id.toString()).put("session",guest);
        try {
            JsonNode result=client.post().uri("/api/v1/internal/zero").header("X-Zero-Key",key)
                .body(body).retrieve().body(JsonNode.class);
            if(result==null || !Set.of("OFF","DETAILS","READY","INVALID").contains(result.path("status").asText()))
                throw new IllegalStateException();
            return result;
        } catch (Exception ignored) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Unable to check saved details. Please retry.");
        }
    }

    public static CreatorPrefillProfileService.CreatorVault vault(JsonNode row) {
        String name=row.path("name").asText(), phone=row.path("phone").asText(), city=row.path("city").asText();
        var values=new HashMap<String,String>();
        if(name.isBlank())return CreatorPrefillProfileService.CreatorVault.builder().scalarValues(Map.of())
            .customFields(Map.of()).quickCopyData(Map.of()).nichesList(List.of()).build();
        values.put("full_name",name);
        String[] parts=name.split(" ",2);
        values.put("first_name",parts[0]);
        if(parts.length>1) values.put("last_name",parts[1]);
        if(row.hasNonNull("enteredEmail")) values.put("email",row.get("enteredEmail").asText());
        values.put("phone_e164","+91"+phone);
        values.put("phone_10_digit",phone);
        values.put("city",city);
        values.put("state",row.path("state").asText());
        values.put("city_state",city+", "+values.get("state"));
        if(!row.path("gender").asText().equals("Prefer not to say")) values.put("gender",row.path("gender").asText());
        return CreatorPrefillProfileService.CreatorVault.builder().fullName(name).city(city).scalarValues(values)
            .customFields(Map.of()).quickCopyData(Map.of()).nichesList(List.of()).build();
    }
}
