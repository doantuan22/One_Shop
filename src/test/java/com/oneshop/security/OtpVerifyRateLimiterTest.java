package com.oneshop.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class OtpVerifyRateLimiterTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-19T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };

    @Test
    void oneAddressIsRefusedAfterTheWindowLimitAndAllowedAgainLater() {
        OtpVerifyRateLimiter limiter = new OtpVerifyRateLimiter(clock);
        for (int i = 0; i < OtpVerifyRateLimiter.MAX_ATTEMPTS; i++) {
            assertThat(limiter.tryAcquire("1.2.3.4")).isZero();
        }
        assertThat(limiter.tryAcquire("1.2.3.4")).isPositive();
        assertThat(limiter.tryAcquire("5.6.7.8")).isZero();

        now.set(now.get().plus(OtpVerifyRateLimiter.WINDOW).plusSeconds(1));
        assertThat(limiter.tryAcquire("1.2.3.4")).isZero();
    }
}
