package com.garbigo.wallet.service;

import com.garbigo.wallet.entity.Deposit;
import com.garbigo.wallet.entity.Disbursement;
import com.garbigo.wallet.entity.Wallet;
import com.garbigo.wallet.enums.DepositStatus;
import com.garbigo.wallet.enums.DisbursementStatus;
import com.garbigo.wallet.exception.ResourceNotFoundException;
import com.garbigo.wallet.dto.TransactionStatusRequest;
import com.garbigo.wallet.repository.DepositRepository;
import com.garbigo.wallet.repository.DisbursementRepository;
import com.garbigo.wallet.repository.WalletRepository;
import com.stripe.model.PaymentIntent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets a person check a pending deposit or withdrawal of their own with the payment service, and settles it when the
 * service gives a clear answer.
 *
 * It never decides anything itself. It asks the service (Stripe, PayPal, Flutterwave, NOWPayments or Safaricom) and then
 * calls the same methods that service's own callback calls, so the wallet is credited or refunded in exactly one place
 * and exactly one way. Those methods ignore a payment that is already settled, so a callback arriving at the same moment
 * is harmless. An unclear answer leaves the record pending and says why.
 *
 * Each record can be checked once every 20 seconds, so the button cannot be used to hammer a payment service.
 *
 * It also reads how old a record is. A payment the person never finished (a PayPal order that was never approved, a card
 * page that was closed) holds no money, so once the provider's own window to finish it has passed the record is closed
 * as failed, with a plain reason, instead of staying pending for ever. A record that is still inside that window stays
 * pending, and the answer says how long is left and how to finish or cancel it. Money is never closed on a guess: the
 * provider has to say the payment was not approved, and an order the provider reports as approved or completed is
 * settled, never cancelled.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserReconciliationService {

    /**
     * status is SUCCESS, FAILED or PENDING. changed is true when this check settled the record. actionUrl, when set, is where
     * the person can finish the payment. canCancel is true when the person may close the deposit themselves.
     */
    public record Outcome(String status, String message, boolean changed, String actionUrl, boolean canCancel) {
        public Outcome(String status, String message, boolean changed) {
            this(status, message, changed, null, false);
        }
    }

    /** What a provider check found when it could not settle the record. */
    private record Waiting(String message, String actionUrl, boolean canCancel) {
        static Waiting of(String message) {
            return message == null ? null : new Waiting(message, null, false);
        }
    }

    private static final long COOLDOWN_MS = 20_000L;

    /** How long PayPal lets a payer approve an order. After this an order nobody approved is closed. */
    @Value("${reconcile.paypal-approval-window-minutes:180}")
    private long paypalApprovalWindowMinutes = 180;

    /** PayPal not knowing an order at all is closed after this long, which leaves time for its lookup to catch up. */
    private static final long PAYPAL_UNKNOWN_ORDER_MINUTES = 30;

    private final Map<String, Long> lastChecked = new ConcurrentHashMap<>();

    private final DepositRepository depositRepository;
    private final DisbursementRepository disbursementRepository;
    private final WalletRepository walletRepository;
    private final MpesaService mpesaService;
    private final MpesaDepositService mpesaDepositService;
    private final MpesaOperationsService mpesaOperationsService;
    private final StripeService stripeService;
    private final StripeDepositService stripeDepositService;
    private final PaypalService paypalService;
    private final PaypalDepositService paypalDepositService;
    private final FlutterwaveService flutterwaveService;
    private final FlutterwaveDepositService flutterwaveDepositService;
    private final FlutterwaveDisbursementService flutterwaveDisbursementService;
    private final NowPaymentsService nowPaymentsService;
    private final NowPaymentsDepositService nowPaymentsDepositService;
    private final NowPaymentsDisbursementService nowPaymentsDisbursementService;

    // ─── Deposits ────────────────────────────────────────────────────────────

    public Outcome reconcileDeposit(String userId, String depositId) {
        Deposit deposit = depositRepository.findById(depositId)
                .orElseThrow(() -> new ResourceNotFoundException("Deposit not found: " + depositId));
        if (!userId.equals(deposit.getUserId())) {
            throw new IllegalArgumentException("This deposit does not belong to you.");
        }
        if (deposit.getStatus() == DepositStatus.SUCCESS) {
            return new Outcome("SUCCESS", "This deposit is already completed.", false);
        }
        if (deposit.getStatus() == DepositStatus.FAILED) {
            return new Outcome("FAILED", deposit.getFailureReason() != null
                    ? deposit.getFailureReason() : "This deposit did not go through.", false);
        }
        if (tooSoon("D:" + depositId)) {
            return pending("This was checked a moment ago. Give it a few seconds and try again.");
        }
        return runDepositCheck(deposit, userId);
    }

    /** The same check without the ownership test or the cooldown, for the background sweep that settles old pending deposits. */
    public Outcome sweepDeposit(Deposit deposit) {
        if (deposit.getStatus() != DepositStatus.PENDING) {
            return new Outcome(deposit.getStatus().name(), "Already settled.", false);
        }
        return runDepositCheck(deposit, deposit.getUserId());
    }

    private Outcome runDepositCheck(Deposit deposit, String userId) {
        String depositId = deposit.getId();
        String provider = deposit.getProvider() == null ? "" : deposit.getProvider().toUpperCase();
        Waiting waiting;
        try {
            waiting = switch (provider) {
                case "MPESA" -> Waiting.of(checkMpesaDeposit(deposit));
                case "STRIPE" -> Waiting.of(checkStripeDeposit(deposit, userId));
                case "PAYPAL" -> checkPaypalDeposit(deposit, userId);
                case "FLUTTERWAVE" -> Waiting.of(checkFlutterwaveDeposit(deposit));
                case "NOWPAYMENTS" -> Waiting.of(checkNowPaymentsDeposit(deposit));
                default -> Waiting.of("Checking " + provider + " deposits is not supported yet. The support team reviews them.");
            };
        } catch (Exception e) {
            log.warn("Deposit reconcile failed: depositId={} provider={} error={}", depositId, provider, e.getMessage());
            return pending("The payment service could not be reached just now. Try again in a minute.");
        }

        Deposit after = depositRepository.findById(depositId).orElse(deposit);
        if (after.getStatus() == DepositStatus.SUCCESS) {
            return new Outcome("SUCCESS", "Confirmed with " + label(provider) + ". Your wallet has been credited.", true);
        }
        if (after.getStatus() == DepositStatus.FAILED) {
            return new Outcome("FAILED", after.getFailureReason() != null
                    ? after.getFailureReason() : label(provider) + " reports that this payment did not go through.", true);
        }
        if (waiting == null) {
            return pending(label(provider) + " has not confirmed this payment yet.");
        }
        return new Outcome("PENDING", waiting.message(), false, waiting.actionUrl(), waiting.canCancel());
    }

    /**
     * Closes a deposit the person started but does not want to finish. It asks the provider first and never cancels money
     * that was paid: an order the provider reports as approved or completed is settled instead.
     */
    public Outcome cancelDeposit(String userId, String depositId) {
        Deposit deposit = depositRepository.findById(depositId)
                .orElseThrow(() -> new ResourceNotFoundException("Deposit not found: " + depositId));
        if (!userId.equals(deposit.getUserId())) {
            throw new IllegalArgumentException("This deposit does not belong to you.");
        }
        if (deposit.getStatus() == DepositStatus.SUCCESS) {
            return new Outcome("SUCCESS", "This deposit is already completed, so it cannot be cancelled.", false);
        }
        if (deposit.getStatus() == DepositStatus.FAILED) {
            return new Outcome("FAILED", deposit.getFailureReason() != null
                    ? deposit.getFailureReason() : "This deposit is already closed.", false);
        }

        String provider = deposit.getProvider() == null ? "" : deposit.getProvider().toUpperCase();
        try {
            if ("PAYPAL".equals(provider)) {
                PaypalService.OrderInfo info = paypalService.getOrderInfo(deposit.getReference());
                if (info.found() && ("COMPLETED".equals(info.status()) || "APPROVED".equals(info.status()))) {
                    return runDepositCheck(deposit, userId);
                }
                paypalDepositService.markPaypalTransactionFailed(deposit.getReference(), CANCELLED_BY_USER);
            } else if ("STRIPE".equals(provider)) {
                Wallet wallet = walletRepository.findByUserId(userId).orElse(null);
                String customerId = wallet == null ? null : wallet.getStripeCustomerId();
                PaymentIntent intent = customerId == null ? null
                        : stripeService.findPaymentIntentByReference(customerId, deposit.getReference());
                String status = intent == null ? "" : String.valueOf(intent.getStatus());
                if ("succeeded".equals(status) || "processing".equals(status)) {
                    return runDepositCheck(deposit, userId);
                }
                stripeDepositService.markStripeTransactionFailed(deposit.getReference(), CANCELLED_BY_USER);
            } else {
                return pending("This kind of deposit cannot be cancelled here. It settles by itself once "
                        + label(provider) + " answers.");
            }
        } catch (Exception e) {
            log.warn("Deposit cancel failed: depositId={} provider={} error={}", depositId, provider, e.getMessage());
            return pending("The payment service could not be reached just now, so nothing was cancelled. Try again in a minute.");
        }
        log.info("Deposit cancelled by its owner: depositId={} provider={}", depositId, provider);
        return new Outcome("FAILED", "Deposit cancelled. Nothing was taken from your " + label(provider) + " account.", true);
    }

    private String checkMpesaDeposit(Deposit deposit) {
        MpesaService.StkQueryResult answer = mpesaService.queryStkPushStatus(deposit.getReference());
        if (!answer.answered()) {
            return "Safaricom has not finished with this prompt yet (" + answer.message() + "). Try again in a minute.";
        }
        if ("0".equals(answer.resultCode())) {
            Wallet wallet = walletRepository.findById(deposit.getWalletId()).orElse(null);
            String phone = wallet != null && wallet.getMpesaPhoneNumber() != null ? wallet.getMpesaPhoneNumber() : "";
            // The pending record holds the KES amount that was asked for. Safaricom's query does not return the
            // receipt number, so the record is marked with the checkout id instead.
            mpesaDepositService.creditWalletFromStkCallback(deposit.getReference(), deposit.getAmount(),
                    "CHECKED-" + deposit.getReference(), phone);
        } else {
            mpesaDepositService.markStkTransactionFailed(deposit.getReference(),
                    answer.message().isBlank() ? "Safaricom result code " + answer.resultCode() : answer.message());
        }
        return null;
    }

    private String checkStripeDeposit(Deposit deposit, String userId) {
        Wallet wallet = walletRepository.findByUserId(userId).orElse(null);
        String customerId = wallet == null ? null : wallet.getStripeCustomerId();
        if (customerId == null) {
            return "Stripe has no payment for this deposit.";
        }
        PaymentIntent intent = stripeService.findPaymentIntentByReference(customerId, deposit.getReference());
        if (intent == null) {
            return "Stripe has no payment for this deposit yet. The card page may not have been finished.";
        }
        String status = intent.getStatus();
        if ("succeeded".equals(status)) {
            stripeDepositService.confirmStripeDeposit(intent.getId(), userId);
            return null;
        }
        if ("canceled".equals(status)) {
            stripeDepositService.markStripeTransactionFailed(deposit.getReference(), "Stripe cancelled this payment");
            return null;
        }
        return "Stripe says this payment is still " + String.valueOf(status).replace('_', ' ') + ".";
    }

    /**
     * PayPal reports an order as CREATED or PAYER_ACTION_REQUIRED until the payer approves it. Such an order holds no money,
     * so what to do depends on how long it has been waiting and whether PayPal still allows it to be approved.
     */
    private Waiting checkPaypalDeposit(Deposit deposit, String userId) {
        PaypalService.OrderInfo info = paypalService.getOrderInfo(deposit.getReference());
        long age = ageMinutes(deposit);

        if (!info.found()) {
            if (age >= PAYPAL_UNKNOWN_ORDER_MINUTES) {
                paypalDepositService.markPaypalTransactionFailed(deposit.getReference(),
                        "PayPal has no record of this payment, so it was closed. Nothing was taken. Start a new deposit to try again.");
                return null;
            }
            return new Waiting("PayPal does not show this payment yet. Give it a few minutes and check again.", null, true);
        }

        String status = info.status() == null ? "" : info.status();
        if ("COMPLETED".equals(status) || "APPROVED".equals(status)) {
            // Captures an approved order, or reads an already captured one, and credits the wallet.
            paypalDepositService.confirmPaypalDeposit(deposit.getReference(), userId);
            return null;
        }
        if ("VOIDED".equals(status)) {
            paypalDepositService.markPaypalTransactionFailed(deposit.getReference(),
                    "PayPal cancelled this payment before it was approved. Nothing was taken. Start a new deposit to try again.");
            return null;
        }

        // CREATED or PAYER_ACTION_REQUIRED: the payer has not approved it, so no money has moved.
        if (age >= paypalApprovalWindowMinutes) {
            paypalDepositService.markPaypalTransactionFailed(deposit.getReference(),
                    "This PayPal payment was never approved and has now expired. Nothing was taken from your PayPal account. "
                            + "Start a new deposit to try again.");
            return null;
        }
        long left = Math.max(1, paypalApprovalWindowMinutes - age);
        return new Waiting("You started this PayPal payment but have not approved it yet, so no money has been taken. "
                + "Finish it on PayPal within about " + readable(left) + ", or cancel it. If you do nothing it is closed "
                + "automatically after that.", info.approveUrl(), true);
    }

    private String checkFlutterwaveDeposit(Deposit deposit) {
        String chargeId = deposit.getProviderReference();
        if (chargeId == null || chargeId.isBlank()) {
            return "Flutterwave has not given this charge an id yet.";
        }
        FlutterwaveService.VerifyResult result = flutterwaveService.verifyChargeById(chargeId);
        String status = result.status() == null ? "" : result.status().toLowerCase();
        if (result.success()) {
            flutterwaveDepositService.creditWalletFromFlutterwaveCallback(deposit.getReference(), chargeId);
            return null;
        }
        if ("failed".equals(status)) {
            flutterwaveDepositService.markFlutterwaveTransactionFailed(deposit.getReference(),
                    "Flutterwave reports that the charge failed");
            return null;
        }
        return "Flutterwave says this charge is " + (status.isBlank() ? "not confirmed yet" : status) + ".";
    }

    private String checkNowPaymentsDeposit(Deposit deposit) {
        String paymentId = deposit.getProviderReference();
        if (paymentId == null || paymentId.isBlank()) {
            return "NOWPayments has not given this payment an id yet.";
        }
        NowPaymentsService.PaymentStatusResult result = nowPaymentsService.getPaymentStatus(paymentId);
        if (!result.success()) {
            return "NOWPayments could not be asked just now. Try again in a minute.";
        }
        String status = result.paymentStatus() == null ? "" : result.paymentStatus();
        if ("finished".equals(status)) {
            nowPaymentsDepositService.creditWalletFromNowPaymentsCallback(deposit.getReference(), paymentId);
            return null;
        }
        if ("failed".equals(status) || "expired".equals(status) || "refunded".equals(status)) {
            nowPaymentsDepositService.markNowPaymentsTransactionFailed(deposit.getReference(),
                    "NOWPayments reported status=" + status);
            return null;
        }
        if ("partially_paid".equals(status)) {
            nowPaymentsDepositService.flagNowPaymentsPartialPayment(deposit.getReference(), paymentId);
            return "NOWPayments received only part of the amount. The support team will review it.";
        }
        return "NOWPayments says this payment is " + (status.isBlank() ? "not confirmed yet" : status.replace('_', ' ')) + ".";
    }

    // ─── Withdrawals ─────────────────────────────────────────────────────────

    public Outcome reconcileWithdrawal(String userId, String disbursementId) {
        Disbursement d = disbursementRepository.findById(disbursementId)
                .orElseThrow(() -> new ResourceNotFoundException("Withdrawal not found: " + disbursementId));
        if (!userId.equals(d.getUserId())) {
            throw new IllegalArgumentException("This withdrawal does not belong to you.");
        }
        if (d.getStatus() == DisbursementStatus.SUCCESS) {
            return new Outcome("SUCCESS", "This withdrawal is already completed.", false);
        }
        if (d.getStatus() == DisbursementStatus.FAILED) {
            return new Outcome("FAILED", d.getFailureReason() != null
                    ? d.getFailureReason() : "This withdrawal did not go through.", false);
        }
        if (tooSoon("W:" + disbursementId)) {
            return pending("This was checked a moment ago. Give it a few seconds and try again.");
        }

        String provider = d.getProvider() == null ? "" : d.getProvider().toUpperCase();
        String waiting;
        try {
            waiting = switch (provider) {
                case "FLUTTERWAVE" -> checkFlutterwaveWithdrawal(d);
                case "NOWPAYMENTS" -> checkNowPaymentsWithdrawal(d);
                case "MPESA" -> askSafaricomAboutWithdrawal(userId, d);
                case "PAYPAL" -> "PayPal reports payouts to us by notification only, and we cannot ask it. If this stays "
                        + "pending, the support team will check it.";
                case "STRIPE" -> "Stripe reports payouts to us by notification only, and we cannot ask it. If this stays "
                        + "pending, the support team will check it.";
                default -> "Checking " + provider + " withdrawals is not supported yet. The support team reviews them.";
            };
        } catch (Exception e) {
            log.warn("Withdrawal reconcile failed: id={} provider={} error={}", disbursementId, provider, e.getMessage());
            return pending("The payment service could not be reached just now. Try again in a minute.");
        }

        Disbursement after = disbursementRepository.findById(disbursementId).orElse(d);
        if (after.getStatus() == DisbursementStatus.SUCCESS) {
            return new Outcome("SUCCESS", "Confirmed with " + label(provider) + ". The money was sent.", true);
        }
        if (after.getStatus() == DisbursementStatus.FAILED) {
            return new Outcome("FAILED", after.getFailureReason() != null
                    ? after.getFailureReason() : label(provider) + " reports that this withdrawal failed.", true);
        }
        return pending(waiting != null ? waiting : label(provider) + " has not confirmed this withdrawal yet.");
    }

    private String checkFlutterwaveWithdrawal(Disbursement d) {
        String transferId = d.getProviderReference();
        if (transferId == null || transferId.isBlank()) {
            return "Flutterwave has not given this transfer an id yet.";
        }
        FlutterwaveService.TransferResult result = flutterwaveService.getTransferStatus(transferId);
        String message = result.message() == null ? "" : result.message();
        if (result.success()) {
            flutterwaveDisbursementService.completeFlutterwaveDisbursement(transferId, true, null);
            return null;
        }
        if (message.toUpperCase().contains("FAILED")) {
            flutterwaveDisbursementService.completeFlutterwaveDisbursement(transferId, false, message);
            return null;
        }
        return "Flutterwave says: " + message.replace("Transfer status: ", "the transfer is ").toLowerCase() + ".";
    }

    private String checkNowPaymentsWithdrawal(Disbursement d) {
        String payoutId = d.getProviderReference();
        if (payoutId == null || payoutId.isBlank()) {
            return "This withdrawal has not been sent to NOWPayments yet. Enter its verification code first.";
        }
        NowPaymentsService.PayoutStatusResult result = nowPaymentsService.getPayoutStatus(payoutId);
        if (!result.success()) {
            return "NOWPayments could not be asked just now. Try again in a minute.";
        }
        String status = result.status() == null ? "" : result.status();
        if ("FINISHED".equalsIgnoreCase(status)) {
            nowPaymentsDisbursementService.completeNowPaymentsDisbursement(payoutId, true, null);
            return null;
        }
        if ("FAILED".equalsIgnoreCase(status) || "REJECTED".equalsIgnoreCase(status)
                || "REJECTED_NOT_CHECKED".equalsIgnoreCase(status)) {
            nowPaymentsDisbursementService.completeNowPaymentsDisbursement(payoutId, false,
                    "NOWPayments reported status=" + status);
            return null;
        }
        return "NOWPayments says this payout is " + (status.isBlank() ? "not confirmed yet" : status.toLowerCase()) + ".";
    }

    /**
     * Safaricom answers a Transaction Status query by calling us back a little later, and that answer is recorded as an
     * operation but does not settle the withdrawal on its own. So this asks the question and says so, rather than
     * pretending to know.
     */
    private String askSafaricomAboutWithdrawal(String userId, Disbursement d) {
        String conversationId = d.getProviderReference();
        if (conversationId == null || conversationId.isBlank()) {
            return "Safaricom has not given this withdrawal an id yet.";
        }
        TransactionStatusRequest request = new TransactionStatusRequest();
        request.setOriginalConversationId(conversationId);
        request.setRemarks("Customer status check");
        var ack = mpesaOperationsService.queryTransactionStatus("user:" + userId, request);
        return ack != null && ack.isSuccess()
                ? "Safaricom has been asked about this payout. Its answer arrives by notification, so check again in a "
                        + "minute. If it stays pending, the support team will settle it."
                : "Safaricom could not be asked just now. Try again in a minute.";
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private boolean tooSoon(String key) {
        long now = System.currentTimeMillis();
        Long last = lastChecked.get(key);
        if (last != null && now - last < COOLDOWN_MS) {
            return true;
        }
        lastChecked.put(key, now);
        return false;
    }

    private static final String CANCELLED_BY_USER = "You cancelled this deposit before paying.";

    private static long ageMinutes(Deposit deposit) {
        return deposit.getCreatedAt() == null ? 0 : Duration.between(deposit.getCreatedAt(), LocalDateTime.now()).toMinutes();
    }

    private static String readable(long minutes) {
        if (minutes < 90) {
            return minutes + (minutes == 1 ? " minute" : " minutes");
        }
        long hours = Math.round(minutes / 60.0);
        return hours + (hours == 1 ? " hour" : " hours");
    }

    private static Outcome pending(String message) {
        return new Outcome("PENDING", message, false);
    }

    private static String label(String provider) {
        return switch (provider) {
            case "MPESA" -> "M-Pesa";
            case "STRIPE" -> "Stripe";
            case "PAYPAL" -> "PayPal";
            case "FLUTTERWAVE" -> "Flutterwave";
            case "NOWPAYMENTS" -> "NOWPayments";
            default -> provider.isBlank() ? "the payment service" : provider;
        };
    }
}
