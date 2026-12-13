package com.garbigo.wallet.service;

import com.garbigo.wallet.entity.Deposit;
import com.garbigo.wallet.enums.DepositStatus;
import com.garbigo.wallet.repository.DepositRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Settles pending deposits nobody is watching, using the same check the Reconcile button uses.
 *
 * A PayPal payment that was started and never finished would otherwise sit pending for ever, and a missed M-Pesa callback
 * would leave a paid deposit uncredited until the person pressed Reconcile. Each run asks the provider about every such
 * record. If the provider says the money arrived, the wallet is credited; if it says the payment was never approved, or the
 * time to finish it has passed, the record is closed as failed. Anything unclear stays pending for the next run.
 *
 * M-Pesa records are only looked at for the first day, because Safaricom stops answering about old prompts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PendingDepositSweeper {

    private static final long MIN_AGE_MINUTES = 10;
    private static final long MPESA_MAX_AGE_HOURS = 24;

    private final DepositRepository depositRepository;
    private final UserReconciliationService reconciliationService;

    @Scheduled(initialDelay = 2 * 60 * 1000, fixedDelay = 10 * 60 * 1000)
    public void settleOldPendingDeposits() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(MIN_AGE_MINUTES);
        LocalDateTime mpesaOldest = LocalDateTime.now().minusHours(MPESA_MAX_AGE_HOURS);

        List<Deposit> paypal = depositRepository.findByProviderAndStatusAndCreatedAtBefore("PAYPAL", DepositStatus.PENDING, cutoff);
        List<Deposit> mpesa = depositRepository.findByProviderAndStatusAndCreatedAtBefore("MPESA", DepositStatus.PENDING, cutoff)
                .stream().filter(d -> d.getCreatedAt() != null && d.getCreatedAt().isAfter(mpesaOldest)).toList();

        int settled = 0;
        for (Deposit deposit : concat(paypal, mpesa)) {
            try {
                if (reconciliationService.sweepDeposit(deposit).changed()) {
                    settled++;
                }
            } catch (Exception e) {
                log.warn("Sweep of pending deposit failed: depositId={} provider={} error={}",
                        deposit.getId(), deposit.getProvider(), e.getMessage());
            }
        }
        if (settled > 0) {
            log.info("Pending deposit sweep settled {} of {} record(s)", settled, paypal.size() + mpesa.size());
        }
    }

    private static List<Deposit> concat(List<Deposit> a, List<Deposit> b) {
        List<Deposit> all = new java.util.ArrayList<>(a);
        all.addAll(b);
        return all;
    }
}
