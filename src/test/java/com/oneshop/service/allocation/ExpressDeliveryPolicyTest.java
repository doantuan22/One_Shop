package com.oneshop.service.allocation;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ExpressDeliveryPolicyTest {
    @Test
    void cutoffIsExclusiveInVietnamTime() {
        assertThat(at("2026-12-01T10:59:59Z").beforeCutoff()).isTrue();
        assertThat(at("2026-12-01T11:00:00Z").beforeCutoff()).isFalse();
        assertThat(at("2026-12-01T12:00:00Z").beforeCutoff()).isFalse();
        assertThat(at("2026-12-01T10:59:59Z").quote().fee()).isEqualByComparingTo("51000");
    }

    private ExpressDeliveryPolicy at(String instant) {
        return new ExpressDeliveryPolicy(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC),
                18, new BigDecimal("51000"));
    }
}
