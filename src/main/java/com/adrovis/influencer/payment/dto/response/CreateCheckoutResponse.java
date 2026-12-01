package com.adrovis.influencer.payment.dto.response;

public record CreateCheckoutResponse(
        String referenceId,
        String checkoutUrl
) {}