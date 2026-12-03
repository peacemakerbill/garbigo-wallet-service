package com.garbigo.wallet.controller;

import com.garbigo.wallet.config.StripeConfig;
import com.garbigo.wallet.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/payments/stripe")
@RequiredArgsConstructor
public class PaymentBridgeController {

    private final StripeConfig stripeConfig;

    @GetMapping("/config")
    public ResponseEntity<ApiResponse<Map<String, String>>> config() {
        String key = stripeConfig.getPublishableKey();
        if (key == null || key.isBlank()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("Card payments are not configured. Set STRIPE_PUBLISHABLE_KEY."));
        }
        return ResponseEntity.ok(ApiResponse.success("Stripe configuration", Map.of("publishableKey", key)));
    }
}
