package com.oneshop.service.allocation;

import com.oneshop.config.CheckoutProperties;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.repository.ShippingRegionRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Optional;

/** One destination rate, applied to the goods subtotal before promotions. */
@Component
public class ShippingFeeCalculator {

    private final CheckoutProperties properties;

    private final ShippingRegionRepository regions;

    public ShippingFeeCalculator(CheckoutProperties properties, ShippingRegionRepository regions) {
        this.properties = properties;
        this.regions = regions;
    }

    public record Quote(BigDecimal fee, BigDecimal threshold, BigDecimal remaining, boolean alwaysFree) {}

    public Optional<Quote> quote(FulfillmentType type, String region, BigDecimal goods) {
        if (type == FulfillmentType.STORE_PICKUP) {
            return Optional.of(new Quote(BigDecimal.ZERO.setScale(2), null, null, true));
        }
        if (properties.getShippingFeePolicy() == CheckoutProperties.ShippingFeePolicy.UNDECIDED) return Optional.empty();
        return regions.rate(region).map(rate -> {
            BigDecimal remaining = rate.getThreshold().subtract(goods).max(BigDecimal.ZERO);
            BigDecimal fee = remaining.signum() == 0 ? BigDecimal.ZERO.setScale(2) : rate.getFee();
            return new Quote(fee, rate.getThreshold(), fee.signum() == 0 ? BigDecimal.ZERO : remaining,
                    rate.getFee().signum() == 0);
        });
    }
}
