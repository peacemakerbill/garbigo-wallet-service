package com.garbigo.wallet.controller;

import com.garbigo.wallet.dto.ApiResponse;
import com.garbigo.wallet.service.StripeDepositService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.Map;

/**
 * Adding a card to the wallet. In every environment the person types the card on Stripe's own page. In a sandbox
 * deployment with Stripe test keys they can also save one of Stripe's test cards in one tap, to try the whole flow.
 */
@RestController
@RequestMapping("/wallet/stripe/card-setup")
@RequiredArgsConstructor
public class StripeCardSetupController {

    private final StripeDepositService stripeDepositService;

    /** Whether test cards are on, and which ones, so the app shows the right options. */
    @GetMapping("/mode")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mode() {
        return ResponseEntity.ok(ApiResponse.success("Card setup mode retrieved", stripeDepositService.cardSetupMode()));
    }

    /** Opens Stripe's card page. Answers with the address to open and the id to check on. */
    @PostMapping("/checkout")
    public ResponseEntity<ApiResponse<Map<String, String>>> checkout(Authentication auth, HttpServletRequest request) {
        String base = ServletUriComponentsBuilder.fromContextPath(request).build().toUriString();
        return ResponseEntity.ok(ApiResponse.success("Card page created",
                stripeDepositService.startCardCheckout(userId(request), auth.getName(), base)));
    }

    /** Waiting, saved or expired. Once the card is on Stripe this saves it, so the app can simply keep asking. */
    @GetMapping("/checkout/{sessionId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@PathVariable String sessionId, HttpServletRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Card page status retrieved",
                stripeDepositService.cardCheckoutStatus(userId(request), sessionId)));
    }

    /** Sandbox only. Body: {"card": "visa"}. */
    @PostMapping("/simulate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> simulate(
            @RequestBody Map<String, String> body, Authentication auth, HttpServletRequest request) {
        String card = body == null ? null : body.get("card");
        if (card == null || card.isBlank()) {
            throw new IllegalArgumentException("Choose a test card.");
        }
        return ResponseEntity.ok(ApiResponse.success("Test card saved",
                stripeDepositService.saveTestCard(userId(request), auth.getName(), card.trim())));
    }

    /** The caller's real userId, stashed on the request by the JWT filter, as every wallet endpoint reads it. */
    private static String userId(HttpServletRequest request) {
        String userId = (String) request.getAttribute("userId");
        if (userId == null || userId.isBlank()) {
            throw new IllegalStateException("Authenticated request is missing a userId claim. The token may be malformed.");
        }
        return userId;
    }
}
