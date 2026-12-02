package com.adrovis.influencer.payment.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateCheckoutRequest(
        @NotBlank @Size(max = 50) String planId
) {}