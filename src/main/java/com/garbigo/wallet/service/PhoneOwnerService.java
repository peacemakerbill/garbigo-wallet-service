package com.garbigo.wallet.service;

import com.garbigo.wallet.config.MpesaConfig;
import com.garbigo.wallet.dto.PhoneOwnerRequest;
import com.garbigo.wallet.dto.PhoneOwnerResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * B2C Hakikisha for people: lets a person see the name registered on an M-Pesa number before money is sent to it or the
 * number is saved.
 *
 * Two protections keep the lookup from being used to scan numbers for names. Each person may check a limited number of
 * numbers an hour (mpesa.daraja.b2c-hakikisha.max-checks-per-hour), and every check, including a repeat of a number, counts.
 * Found names are kept for a short time (mpesa.daraja.b2c-hakikisha.keep-minutes) so checking the same number again does not
 * ask Safaricom again; nothing is kept when no name was found, so a typo is never remembered.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PhoneOwnerService {

    private static final Duration WINDOW = Duration.ofHours(1);
    private static final int KEEP_LIMIT = 5_000;

    private record Kept(PhoneOwnerResponse answer, Instant until) {
    }

    private final MpesaService mpesaService;
    private final MpesaConfig config;
    private final Map<String, Deque<Instant>> recent = new ConcurrentHashMap<>();
    private final Map<String, Kept> kept = new ConcurrentHashMap<>();

    /** Thrown when a person has used all their checks for the hour. */
    public static class TooManyChecksException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public TooManyChecksException(String message) {
            super(message);
        }
    }

    public PhoneOwnerResponse check(String userId, PhoneOwnerRequest request) {
        takeTurn(userId);
        String msisdn = mpesaService.normalizePhone(request.getPhoneNumber());

        PhoneOwnerResponse answer;
        boolean fromStore = false;
        Kept stored = kept.get(msisdn);
        if (stored != null && stored.until().isAfter(Instant.now())) {
            answer = stored.answer();
            fromStore = true;
        } else {
            answer = mpesaService.lookupPhoneOwner(request.getPhoneNumber());
            remember(msisdn, answer);
        }

        String match = null;
        String expected = request.getExpectedName();
        if (answer.isFound() && expected != null && !expected.isBlank()) {
            match = MaskedNameMatcher.fits(expected, answer.getFirstName(), answer.getMiddleName(), answer.getLastName())
                    ? "MATCH" : "NO_MATCH";
        }
        log.info("B2C Hakikisha check by user={} found={} match={} fromStore={}", userId, answer.isFound(), match, fromStore);
        return answer.forCaller(match, fromStore);
    }

    private void remember(String msisdn, PhoneOwnerResponse answer) {
        int minutes = config.getB2cHakikisha().getKeepMinutes();
        if (!answer.isFound() || minutes <= 0) {
            return;
        }
        if (kept.size() > KEEP_LIMIT) {
            Instant now = Instant.now();
            kept.values().removeIf(k -> !k.until().isAfter(now));
        }
        kept.put(msisdn, new Kept(answer, Instant.now().plus(Duration.ofMinutes(minutes))));
    }

    private void takeTurn(String userId) {
        int limit = Math.max(1, config.getB2cHakikisha().getMaxChecksPerHour());
        Deque<Instant> mine = recent.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (mine) {
            Instant now = Instant.now();
            while (!mine.isEmpty() && mine.peekFirst().isBefore(now.minus(WINDOW))) {
                mine.pollFirst();
            }
            if (mine.size() >= limit) {
                long minutes = Math.max(1, Duration.between(now, mine.peekFirst().plus(WINDOW)).toMinutes());
                throw new TooManyChecksException("You have checked " + limit + " numbers in the last hour. Try again in about "
                        + minutes + (minutes == 1 ? " minute." : " minutes."));
            }
            mine.addLast(now);
        }
    }
}
