package com.oneshop.service.allocation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;

@Component
public class ExpressDeliveryPolicy {
    private final Clock clock;
    private final int cutoffHour;
    private final ShippingFeeCalculator.Quote quote;

    public ExpressDeliveryPolicy(Clock clock, @Value("${oneshop.express.cutoff-hour:18}") int cutoffHour,
                                 @Value("${oneshop.express.fee:45000}") BigDecimal fee) {
        if (cutoffHour < 0 || cutoffHour > 24 || fee.signum() < 0) {
            throw new IllegalArgumentException("Express cutoff must be 0..24 and fee must be non-negative");
        }
        this.clock = clock.withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
        this.cutoffHour = cutoffHour;
        this.quote = new ShippingFeeCalculator.Quote(fee.setScale(2), null, null, fee.signum() == 0);
    }

    public boolean beforeCutoff() {
        return LocalTime.now(clock).getHour() < cutoffHour;
    }

    public ShippingFeeCalculator.Quote quote() {
        return quote;
    }
}
