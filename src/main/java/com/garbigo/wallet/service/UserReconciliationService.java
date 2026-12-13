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

    /** A card page that was opened and never completed holds nothing. Stripe has no later window to wait for. */
    private static final long STRIPE_ABANDON_MINUTES = 30;

    /** A card that asked for the bank's confirmation (3-D Secure) and never got it. */
    private static final long STRIPE_BANK_CONFIRMATION_MINUTES = 60;

    /** Safaricom still not answering about a prompt this long after it was sent. Its prompts last about a minute. */
    private static final long MPESA_UNANSWERED_MINUTES = 120;

    /** Mobile money that was never approved on the phone, and crypto that never arrived, are closed after a day. */
    private static final long MOBILE_MONEY_EXPIRE_MINUTES = 24 * 60;
    private static final long CRYPTO_EXPIRE_MINUTES = 24 * 60;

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
    private final PaypalDisbursementService paypalDisbursementService;
    private final StripeDisbursementService stripeDisbursementService;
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
                case "MPESA" -> checkMpesaDeposit(deposit);
                case "STRIPE" -> checkStripeDeposit(deposit, userId);
                case "PAYPAL" -> checkPaypalDeposit(deposit, userId);
                case "FLUTTERWAVE" -> checkFlutterwaveDeposit(deposit);
                case "NOWPAYMENTS" -> checkNowPaymentsDeposit(deposit);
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
                if (intent != null) {
                    stripeService.cancelPaymentIntent(intent.getId());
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

    private Waiting checkMpesaDeposit(Deposit deposit) {
        MpesaService.StkQueryResult answer = mpesaService.queryStkPushStatus(deposit.getReference());
        if (!answer.answered()) {
            // Safaricom's prompts last about a minute. A prompt it still cannot answer about after hours was never completed,
            // but only when Safaricom itself could be reached, so a network fault on our side never closes a deposit.
            if (answer.reachable() && ageMinutes(deposit) >= MPESA_UNANSWERED_MINUTES) {
                mpesaDepositService.markStkTransactionFailed(deposit.getReference(),
                        expired("Safaricom has no completed payment for this M-Pesa prompt. If M-Pesa did take money from "
                                + "you, send the M-Pesa message to support and it will be credited."));
                return null;
            }
            return new Waiting("Safaricom has not finished with this prompt yet (" + answer.message() + "). If the prompt is "
                    + "still on your phone, enter your PIN, then check again in a minute.", null, false);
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
                    plainMpesaReason(answer.resultCode(), answer.message()));
        }
        return null;
    }

    /** Safaricom's own wording is for developers. These are the results a person can act on, in words they can. */
    private static String plainMpesaReason(String code, String description) {
        String known = switch (code == null ? "" : code) {
            case "1" -> "Your M-Pesa balance was too low for this payment.";
            case "1001" -> "Another M-Pesa transaction was in progress on this phone. Wait a moment and try again.";
            case "1019" -> "The M-Pesa transaction expired before it was completed.";
            case "1032" -> "You cancelled the M-Pesa prompt on your phone.";
            case "1037" -> "The M-Pesa prompt was not answered in time. Check that your phone has network and try again.";
            case "2001" -> "The wrong M-Pesa PIN was entered.";
            default -> null;
        };
        if (known != null) {
            return known + " No money was taken.";
        }
        return description == null || description.isBlank() ? "Safaricom result code " + code : description;
    }

    private Waiting checkStripeDeposit(Deposit deposit, String userId) {
        Wallet wallet = walletRepository.findByUserId(userId).orElse(null);
        String customerId = wallet == null ? null : wallet.getStripeCustomerId();
        long age = ageMinutes(deposit);
        PaymentIntent intent = customerId == null ? null
                : stripeService.findPaymentIntentByReference(customerId, deposit.getReference());

        if (intent == null) {
            if (age >= STRIPE_ABANDON_MINUTES) {
                stripeDepositService.markStripeTransactionFailed(deposit.getReference(),
                        expired("The card page was never completed, so no payment was made. Start a new deposit to try again."));
                return null;
            }
            return new Waiting("Stripe has no payment for this deposit yet. If the card page was closed, nothing has been "
                    + "taken. Finish it on the card page, or cancel it.", null, true);
        }

        String status = String.valueOf(intent.getStatus());
        switch (status) {
            case "succeeded" -> {
                stripeDepositService.confirmStripeDeposit(intent.getId(), userId);
                return null;
            }
            case "canceled" -> {
                stripeDepositService.markStripeTransactionFailed(deposit.getReference(),
                        "Stripe cancelled this payment. Nothing was taken from your card.");
                return null;
            }
            case "processing" -> {
                return new Waiting("Your bank is still processing this card payment. This can take a few minutes, and it is "
                        + "credited as soon as the bank confirms it.", null, false);
            }
            case "requires_payment_method" -> {
                var error = intent.getLastPaymentError();
                if (error != null) {
                    String why = error.getMessage() == null || error.getMessage().isBlank()
                            ? "The card was declined." : error.getMessage();
                    stripeService.cancelPaymentIntent(intent.getId());
                    stripeDepositService.markStripeTransactionFailed(deposit.getReference(),
                            "The card payment did not go through: " + why + " Nothing was taken. Try another card.");
                    return null;
                }
                if (age >= STRIPE_ABANDON_MINUTES) {
                    stripeService.cancelPaymentIntent(intent.getId());
                    stripeDepositService.markStripeTransactionFailed(deposit.getReference(),
                            expired("No card was entered, so no payment was made. Start a new deposit to try again."));
                    return null;
                }
                return new Waiting("Stripe is waiting for card details. If the card page was closed, nothing has been taken. "
                        + "Finish it on the card page, or cancel it.", null, true);
            }
            case "requires_action", "requires_confirmation" -> {
                if (age >= STRIPE_BANK_CONFIRMATION_MINUTES) {
                    stripeService.cancelPaymentIntent(intent.getId());
                    stripeDepositService.markStripeTransactionFailed(deposit.getReference(),
                            expired("Your bank's confirmation step was never completed, so the card was not charged. "
                                    + "Start a new deposit to try again."));
                    return null;
                }
                return new Waiting("Your bank asked you to confirm this card payment and it has not been confirmed yet. "
                        + "Complete the bank's confirmation, then check again, or cancel it.", null, true);
            }
            default -> {
                return new Waiting("Stripe says this payment is " + status.replace('_', ' ') + ".", null, false);
            }
        }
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
                        expired("PayPal has no record of this payment. Nothing was taken. Start a new deposit to try again."));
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
                    expired("This PayPal payment was never approved in time. Nothing was taken from your PayPal account. "
                            + "Start a new deposit to try again."));
            return null;
        }
        long left = Math.max(1, paypalApprovalWindowMinutes - age);
        return new Waiting("You started this PayPal payment but have not approved it yet, so no money has been taken. "
                + "Finish it on PayPal within about " + readable(left) + ", or cancel it. If you do nothing it is closed "
                + "automatically after that.", info.approveUrl(), true);
    }

    private Waiting checkFlutterwaveDeposit(Deposit deposit) {
        long age = ageMinutes(deposit);
        String chargeId = deposit.getProviderReference();
        if (chargeId == null || chargeId.isBlank()) {
            if (age >= MOBILE_MONEY_EXPIRE_MINUTES) {
                flutterwaveDepositService.markFlutterwaveTransactionFailed(deposit.getReference(),
                        expired("Flutterwave never started this charge, so nothing was taken. Start a new deposit to try again."));
                return null;
            }
            return new Waiting("Flutterwave has not given this charge an id yet. Give it a few minutes and check again.", null, false);
        }
        FlutterwaveService.VerifyResult result = flutterwaveService.verifyChargeById(chargeId);
        if (result.status() == null) {
            return new Waiting("Flutterwave could not be reached just now. Try again in a minute.", null, false);
        }
        String status = result.status().toLowerCase();
        if (result.success()) {
            flutterwaveDepositService.creditWalletFromFlutterwaveCallback(deposit.getReference(), chargeId);
            return null;
        }
        if (java.util.List.of("failed", "cancelled", "canceled", "timeout", "expired").contains(status)) {
            flutterwaveDepositService.markFlutterwaveTransactionFailed(deposit.getReference(),
                    "Flutterwave reports that the charge did not go through (" + status + "). Nothing was taken from your "
                            + "mobile money account.");
            return null;
        }
        if (age >= MOBILE_MONEY_EXPIRE_MINUTES) {
            flutterwaveDepositService.markFlutterwaveTransactionFailed(deposit.getReference(),
                    expired("The charge was never approved on your phone. Nothing was taken. Start a new deposit to try again."));
            return null;
        }
        return new Waiting("Flutterwave is waiting for you to approve this charge on your phone. Check for the prompt, "
                + "approve it, then check again.", null, false);
    }

    private Waiting checkNowPaymentsDeposit(Deposit deposit) {
        long age = ageMinutes(deposit);
        String paymentId = deposit.getProviderReference();
        if (paymentId == null || paymentId.isBlank()) {
            if (age >= CRYPTO_EXPIRE_MINUTES) {
                nowPaymentsDepositService.markNowPaymentsTransactionFailed(deposit.getReference(),
                        expired("No crypto payment was ever started for this deposit. Start a new deposit to try again."));
                return null;
            }
            return new Waiting("NOWPayments has not given this payment an id yet. Give it a few minutes and check again.", null, false);
        }
        NowPaymentsService.PaymentStatusResult result = nowPaymentsService.getPaymentStatus(paymentId);
        if (!result.success()) {
            return new Waiting("NOWPayments could not be asked just now. Try again in a minute.", null, false);
        }
        String status = result.paymentStatus() == null ? "" : result.paymentStatus();
        switch (status) {
            case "finished" -> {
                nowPaymentsDepositService.creditWalletFromNowPaymentsCallback(deposit.getReference(), paymentId);
                return null;
            }
            case "failed" -> {
                nowPaymentsDepositService.markNowPaymentsTransactionFailed(deposit.getReference(),
                        "NOWPayments reports that this crypto payment failed. If you sent crypto, contact support with your transaction id.");
                return null;
            }
            case "expired" -> {
                nowPaymentsDepositService.markNowPaymentsTransactionFailed(deposit.getReference(),
                        "The crypto payment window closed before the full amount arrived. If you sent crypto, contact support "
                                + "with your transaction id.");
                return null;
            }
            case "refunded" -> {
                nowPaymentsDepositService.markNowPaymentsTransactionFailed(deposit.getReference(),
                        "NOWPayments refunded this crypto payment, so it was not credited.");
                return null;
            }
            case "partially_paid" -> {
                nowPaymentsDepositService.flagNowPaymentsPartialPayment(deposit.getReference(), paymentId);
                return Waiting.of("NOWPayments received only part of the amount. The support team will review it.");
            }
            case "waiting" -> {
                if (age >= CRYPTO_EXPIRE_MINUTES) {
                    nowPaymentsDepositService.markNowPaymentsTransactionFailed(deposit.getReference(),
                            expired("No crypto arrived for this deposit. If you sent crypto later, it is credited when "
                                    + "NOWPayments confirms it."));
                    return null;
                }
                return new Waiting("NOWPayments is waiting for your crypto to arrive at the address shown on the deposit. "
                        + "Nothing has been received yet.", null, false);
            }
            case "confirming", "confirmed", "sending" -> {
                return new Waiting("NOWPayments has received your crypto and is confirming it on the blockchain. This can "
                        + "take a while, and it is credited automatically once confirmed.", null, false);
            }
            default -> {
                return new Waiting("NOWPayments says this payment is " + (status.isBlank() ? "not confirmed yet" : status.replace('_', ' ')) + ".", null, false);
            }
        }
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
        return runWithdrawalCheck(d, userId);
    }

    /** The same check without the ownership test or the cooldown, for the background sweep. */
    public Outcome sweepWithdrawal(Disbursement d) {
        if (d.getStatus() != DisbursementStatus.PENDING || d.getUserId() == null) {
            return new Outcome(String.valueOf(d.getStatus()), "Already settled.", false);
        }
        return runWithdrawalCheck(d, d.getUserId());
    }

    /**
     * A withdrawal is never closed because it is old. The wallet is only charged when the provider confirms the money was
     * sent, so a pending withdrawal has not touched the wallet, and closing one on a guess could leave money paid out and
     * never charged. Only the provider's own answer settles it.
     */
    private Outcome runWithdrawalCheck(Disbursement d, String userId) {
        String disbursementId = d.getId();
        String provider = d.getProvider() == null ? "" : d.getProvider().toUpperCase();
        String waiting;
        try {
            waiting = switch (provider) {
                case "FLUTTERWAVE" -> checkFlutterwaveWithdrawal(d);
                case "NOWPAYMENTS" -> checkNowPaymentsWithdrawal(d);
                case "MPESA" -> askSafaricomAboutWithdrawal(userId, d);
                case "PAYPAL" -> checkPaypalWithdrawal(d);
                case "STRIPE" -> checkStripeWithdrawal(d);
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

    private String checkPaypalWithdrawal(Disbursement d) {
        String batchId = d.getProviderReference();
        if (batchId == null || batchId.isBlank()) {
            return "PayPal has not given this payout an id yet.";
        }
        PaypalService.PayoutInfo info = paypalService.getPayoutStatus(batchId);
        if (!info.found()) {
            return "PayPal does not show this payout yet. Give it a few minutes and check again.";
        }
        String batch = info.batchStatus() == null ? "" : info.batchStatus().toUpperCase();
        String item = info.itemStatus() == null ? "" : info.itemStatus().toUpperCase();

        if ("SUCCESS".equals(item)) {
            paypalDisbursementService.completePaypalDisbursement(batchId, "SUCCESS", info.transactionId(), null);
            return null;
        }
        if (java.util.List.of("FAILED", "BLOCKED", "RETURNED", "REFUNDED", "REVERSED").contains(item)) {
            paypalDisbursementService.completePaypalDisbursement(batchId, item, info.transactionId(),
                    info.error() != null ? info.error() : "PayPal reports that this payout was " + item.toLowerCase() + ".");
            return null;
        }
        if ("DENIED".equals(batch) || "CANCELED".equals(batch)) {
            paypalDisbursementService.completePaypalDisbursement(batchId, batch, null,
                    "PayPal " + (batch.equals("DENIED") ? "denied" : "cancelled") + " this payout.");
            return null;
        }
        if ("UNCLAIMED".equals(item)) {
            return "PayPal sent the money, but the PayPal account it was sent to has not accepted it yet. It is charged to "
                    + "your wallet once PayPal confirms it. PayPal returns it after 30 days if it is never claimed.";
        }
        if ("ONHOLD".equals(item)) {
            return "PayPal has put this payout on hold for a review. It is charged to your wallet if PayPal releases it.";
        }
        return "PayPal is still processing this payout" + (batch.isBlank() ? "." : " (" + batch.toLowerCase() + ").");
    }

    private String checkStripeWithdrawal(Disbursement d) {
        String payoutId = d.getProviderReference();
        if (payoutId == null || payoutId.isBlank()) {
            return "Stripe has not given this payout an id yet.";
        }
        Wallet wallet = d.getWalletId() == null ? null : walletRepository.findById(d.getWalletId()).orElse(null);
        String accountId = wallet == null ? null : wallet.getStripeConnectedAccountId();
        if (accountId == null || accountId.isBlank()) {
            return "This wallet has no Stripe payout account on record, so Stripe cannot be asked. The support team will check it.";
        }
        StripeService.ConnectPayoutStatus payout = stripeService.getConnectPayoutStatus(accountId, payoutId);
        String status = payout.status() == null ? "" : payout.status();
        switch (status) {
            case "paid" -> {
                stripeDisbursementService.completeStripeConnectDisbursement(payoutId, true, null);
                return null;
            }
            case "failed", "canceled" -> {
                String why = payout.failureMessage() != null && !payout.failureMessage().isBlank()
                        ? payout.failureMessage() : "Stripe " + (status.equals("failed") ? "could not complete" : "cancelled") + " this payout.";
                stripeDisbursementService.completeStripeConnectDisbursement(payoutId, false, why);
                return null;
            }
            case "pending", "in_transit" -> {
                return "Stripe is sending this payout to your bank (" + status.replace('_', ' ') + "). Bank payouts can take "
                        + "a few business days, and it is charged to your wallet once Stripe confirms it was paid.";
            }
            default -> {
                return "Stripe says this payout is " + (status.isBlank() ? "not confirmed yet" : status.replace('_', ' ')) + ".";
            }
        }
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
                ? "Safaricom has been asked about this payout. Its answer arrives by notification and settles the "
                        + "withdrawal when it does, so check again in a minute. If it stays pending, the support team will settle it."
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

    /**
     * The reason on a deposit closed only because it waited too long. The word at the start marks it, so that money which does
     * arrive later for such a deposit is still credited (see Deposit.closedByTimeout).
     */
    private static String expired(String detail) {
        return "Expired. " + detail;
    }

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
