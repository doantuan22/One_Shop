package com.oneshop.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory per-client-address throttle for the forgot-password OTP verification endpoint. Wrong codes already have
 * a per-code attempt limit; this limits how many guesses one address can send across codes/accounts.
 */
@Component
public class OtpVerifyRateLimiter {

    static final int MAX_ATTEMPTS = 20;
    static final Duration WINDOW = Duration.ofMinutes(5);
    private static final int MAX_TRACKED_KEYS = 20_000;

    private static final class Entry {
        int count;
        Instant windowStart;
    }

    private final Clock clock;
    private final ConcurrentHashMap<String, Entry> addresses = new ConcurrentHashMap<>();

    public OtpVerifyRateLimiter(Clock clock) {
        this.clock = clock;
    }

    /**
     * Counts one verification attempt for the client address.
     *
     * @return {@code 0} when the attempt may proceed, otherwise the seconds to wait
     */
    public long tryAcquire(String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return 0;
        }
        Instant now = clock.instant();
        Entry entry = addresses.get(clientIp);
        if (entry == null) {
            if (addresses.size() >= MAX_TRACKED_KEYS) {
                addresses.entrySet().removeIf(e -> isExpired(e.getValue(), now));
                if (addresses.size() >= MAX_TRACKED_KEYS) {
                    return 0;
                }
            }
            entry = addresses.computeIfAbsent(clientIp, k -> new Entry());
        }
        synchronized (entry) {
            if (isExpired(entry, now)) {
                entry.count = 0;
                entry.windowStart = now;
            }
            if (entry.count >= MAX_ATTEMPTS) {
                return Math.max(1, Duration.between(now, entry.windowStart.plus(WINDOW)).toSeconds());
            }
            entry.count++;
            return 0;
        }
    }

    private static boolean isExpired(Entry entry, Instant now) {
        return entry.windowStart == null || !entry.windowStart.plus(WINDOW).isAfter(now);
    }
}
