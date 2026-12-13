package com.garbigo.wallet.service;

import com.garbigo.wallet.entity.Deposit;
import com.garbigo.wallet.entity.Disbursement;
import com.garbigo.wallet.enums.DepositStatus;
import com.garbigo.wallet.enums.DisbursementStatus;
import com.garbigo.wallet.repository.DepositRepository;
import com.garbigo.wallet.repository.DisbursementRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * Settles pending deposits and withdrawals nobody is watching, using the same check the Reconcile button uses.
 *
 * Each run asks the provider about every pending record older than ten minutes. If the provider says the money moved, the
 * wallet is credited or charged. If it says the payment was never completed, or a deposit's time to be completed has passed,
 * the record is closed with a plain reason. Anything unclear stays pending for the next run.
 *
 * This replaces the old Stripe and NOWPayments sweepers, which failed a deposit after a fixed time without asking the
 * provider and so could fail a payment that was still on its way.
 *
 * M-Pesa deposits are only looked at for the first day, because Safaricom stops answering about old prompts. M-Pesa
 * withdrawals are left to the existing stuck-withdrawal flagging, since Safaricom answers a status question by callback.
 * Withdrawals are only ever settled by the provider's answer, never because they are old.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PendingPaymentSweeper {

    private static final long MIN_AGE_MINUTES = 10;
    private static final long MPESA_MAX_AGE_HOURS = 24;
    private static final List<String> DEPOSIT_PROVIDERS = List.of("PAYPAL", "STRIPE", "FLUTTERWAVE", "NOWPAYMENTS", "MPESA");
    private static final Set<String> WITHDRAWAL_PROVIDERS = Set.of("PAYPAL", "STRIPE", "FLUTTERWAVE", "NOWPAYMENTS");

    private final DepositRepository depositRepository;
    private final DisbursementRepository disbursementRepository;
    private final UserReconciliationService reconciliationService;

    @Scheduled(initialDelay = 2 * 60 * 1000, fixedDelay = 10 * 60 * 1000)
    public void settleOldPendingPayments() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(MIN_AGE_MINUTES);
        settleDeposits(cutoff);
        settleWithdrawals(cutoff);
    }

    private void settleDeposits(LocalDateTime cutoff) {
        LocalDateTime mpesaOldest = LocalDateTime.now().minusHours(MPESA_MAX_AGE_HOURS);
        int looked = 0;
        int settled = 0;
        for (String provider : DEPOSIT_PROVIDERS) {
            List<Deposit> pending = depositRepository.findByProviderAndStatusAndCreatedAtBefore(provider, DepositStatus.PENDING, cutoff);
            for (Deposit deposit : pending) {
                if ("MPESA".equals(provider) && (deposit.getCreatedAt() == null || deposit.getCreatedAt().isBefore(mpesaOldest))) {
                    continue;
                }
                looked++;
                try {
                    if (reconciliationService.sweepDeposit(deposit).changed()) {
                        settled++;
                    }
                } catch (Exception e) {
                    log.warn("Sweep of pending deposit failed: depositId={} provider={} error={}",
                            deposit.getId(), provider, e.getMessage());
                }
            }
        }
        if (settled > 0) {
            log.info("Pending deposit sweep settled {} of {} record(s)", settled, looked);
        }
    }

    private void settleWithdrawals(LocalDateTime cutoff) {
        List<Disbursement> pending = disbursementRepository.findByStatusAndCreatedAtBefore(DisbursementStatus.PENDING, cutoff);
        int looked = 0;
        int settled = 0;
        for (Disbursement d : pending) {
            String provider = d.getProvider() == null ? "" : d.getProvider().toUpperCase();
            if (d.getUserId() == null || !WITHDRAWAL_PROVIDERS.contains(provider)) {
                continue;
            }
            looked++;
            try {
                if (reconciliationService.sweepWithdrawal(d).changed()) {
                    settled++;
                }
            } catch (Exception e) {
                log.warn("Sweep of pending withdrawal failed: id={} provider={} error={}", d.getId(), provider, e.getMessage());
            }
        }
        if (settled > 0) {
            log.info("Pending withdrawal sweep settled {} of {} record(s)", settled, looked);
        }
    }
}
