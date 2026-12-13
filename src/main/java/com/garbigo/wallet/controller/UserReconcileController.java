package com.garbigo.wallet.controller;

import com.garbigo.wallet.dto.ApiResponse;
import com.garbigo.wallet.service.UserReconciliationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Reconcile button on a pending deposit or withdrawal. The person can only check their own records.
 */
@RestController
@RequestMapping("/wallet/reconcile")
@RequiredArgsConstructor
public class UserReconcileController {

    private final UserReconciliationService reconciliationService;

    @PostMapping("/deposit/{id}")
    public ResponseEntity<ApiResponse<UserReconciliationService.Outcome>> deposit(
            @PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Deposit checked",
                reconciliationService.reconcileDeposit(userId(request), id)));
    }

    /** Closes a deposit the person started but does not want to finish. Money that was already paid is settled, not cancelled. */
    @PostMapping("/deposit/{id}/cancel")
    public ResponseEntity<ApiResponse<UserReconciliationService.Outcome>> cancelDeposit(
            @PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Deposit checked",
                reconciliationService.cancelDeposit(userId(request), id)));
    }

    @PostMapping("/withdrawal/{id}")
    public ResponseEntity<ApiResponse<UserReconciliationService.Outcome>> withdrawal(
            @PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Withdrawal checked",
                reconciliationService.reconcileWithdrawal(userId(request), id)));
    }

    private String userId(HttpServletRequest request) {
        String userId = (String) request.getAttribute("userId");
        if (userId == null || userId.isBlank()) {
            throw new IllegalStateException("Authenticated request is missing a userId claim.");
        }
        return userId;
    }
}
