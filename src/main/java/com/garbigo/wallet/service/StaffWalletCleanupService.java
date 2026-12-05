package com.garbigo.wallet.service;

import com.garbigo.wallet.client.AuthServiceClient;
import com.garbigo.wallet.entity.RemovedStaffWallet;
import com.garbigo.wallet.entity.Wallet;
import com.garbigo.wallet.repository.RemovedStaffWalletRepository;
import com.garbigo.wallet.repository.WalletRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Admin and finance accounts must not hold a wallet. Opening one is refused (see WalletController.createWallet), and this
 * job removes any that exist anyway, for example one that was opened before the rule or one that someone credited. Each
 * removed wallet is written to removed_staff_wallets first, with the balance it held, so a credit can still be traced.
 *
 * If the auth service cannot be reached the run is skipped and tried again next time. Nothing is removed on a guess.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StaffWalletCleanupService {

    private static final List<String> STAFF_ROLES = List.of("ADMIN", "FINANCE");

    private final AuthServiceClient authServiceClient;
    private final WalletRepository walletRepository;
    private final RemovedStaffWalletRepository removedRepository;

    @Value("${wallet.staff-cleanup.enabled:true}")
    private boolean enabled;

    @Scheduled(initialDelayString = "${wallet.staff-cleanup.initial-delay-ms:45000}",
            fixedDelayString = "${wallet.staff-cleanup.interval-ms:600000}")
    public void scheduledRun() {
        if (!enabled) {
            return;
        }
        try {
            int removed = removeStaffWallets();
            if (removed > 0) {
                log.warn("Staff wallet cleanup removed {} wallet(s)", removed);
            }
        } catch (Exception e) {
            log.warn("Staff wallet cleanup skipped this run: {}", e.getMessage());
        }
    }

    /** Removes every staff wallet found. Returns how many were removed. */
    public int removeStaffWallets() {
        List<Map<String, Object>> staff = authServiceClient.getUsersByRoles(STAFF_ROLES);
        int removed = 0;
        for (Map<String, Object> person : staff) {
            Object email = person.get("email");
            Object id = person.get("id");
            Optional<Wallet> found = Optional.empty();
            if (email != null) {
                found = walletRepository.findByAccountNumber(email.toString());
            }
            if (found.isEmpty() && id != null) {
                found = walletRepository.findByUserId(id.toString());
            }
            if (found.isEmpty()) {
                continue;
            }
            Wallet wallet = found.get();
            BigDecimal held = wallet.getBalance() == null ? BigDecimal.ZERO : wallet.getBalance();
            RemovedStaffWallet record = new RemovedStaffWallet();
            record.setUserId(wallet.getUserId());
            record.setAccountNumber(wallet.getAccountNumber());
            record.setRole(String.valueOf(person.get("role")));
            record.setBalanceAtRemoval(held);
            record.setCurrency(wallet.getCurrency() == null ? null : wallet.getCurrency().name());
            record.setReason(held.signum() > 0
                    ? "Staff account held a credited wallet"
                    : "Staff account held an empty wallet");
            record.setWalletCreatedAt(wallet.getCreatedAt());
            removedRepository.save(record);
            walletRepository.delete(wallet);
            if (held.signum() > 0) {
                log.warn("Removed credited staff wallet for {} ({}) holding {} {}", wallet.getAccountNumber(),
                        record.getRole(), held, record.getCurrency());
            } else {
                log.info("Removed empty staff wallet for {} ({})", wallet.getAccountNumber(), record.getRole());
            }
            removed++;
        }
        return removed;
    }
}
