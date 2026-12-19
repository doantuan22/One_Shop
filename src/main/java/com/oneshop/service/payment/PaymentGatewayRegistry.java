package com.oneshop.service.payment;

import com.oneshop.config.PaymentProperties;
import com.oneshop.entity.Order;
import com.oneshop.entity.Payment;
import com.oneshop.entity.PaymentProvider;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.PaymentConflictException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.List;

import static com.oneshop.entity.PaymentProvider.*;

/** A persisted attempt pins the order to its provider, including retries and late evidence. */
@Component
public class PaymentGatewayRegistry {
    private final EnumMap<PaymentProvider, PaymentGateway> gateways = new EnumMap<>(PaymentProvider.class);

    public PaymentGatewayRegistry(List<PaymentGateway> beans, PaymentProperties properties) {
        for (PaymentGateway gateway : beans) {
            if (gateways.put(gateway.provider(), gateway) != null) {
                throw new IllegalStateException("Duplicate payment provider " + gateway.provider());
            }
        }
        gateways.put(MOMO_MOCK, new MockPaymentGateway(properties, MOMO_MOCK));
        gateways.put(VNPAY_MOCK, new MockPaymentGateway(properties, VNPAY_MOCK));
    }

    public boolean available(PaymentProvider provider) {
        PaymentGateway gateway = gateways.get(provider);
        return gateway != null && gateway.onlineAvailable();
    }

    public boolean onlineAvailable() {
        return gateways.values().stream().anyMatch(PaymentGateway::onlineAvailable);
    }

    /**
     * Ensures at least one available online gateway accepts {@code amount} (0đ orders do not use a gateway).
     *
     * @throws BadRequestException when every available online gateway refuses the amount
     */
    public void validateOnlineAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            return;
        }
        List<PaymentGateway> available = gateways.values().stream()
                .filter(PaymentGateway::onlineAvailable)
                .toList();
        if (available.isEmpty()) {
            return;
        }
        BadRequestException firstFailure = null;
        for (PaymentGateway gateway : available) {
            try {
                gateway.validateAmount(amount);
                return;
            } catch (BadRequestException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                }
            }
        }
        throw new BadRequestException("paymentMethod", firstFailure.getMessage());
    }

    public boolean simulationAvailable(List<Payment> attempts) {
        if (attempts.isEmpty()) {
            return gateways.values().stream().anyMatch(PaymentGateway::enabled);
        }
        return !attempts.getFirst().isRealMoneyGateway() && forAttempt(attempts.getFirst()).enabled();
    }

    public boolean hasProviderChoice() {
        return gateways.containsKey(PAYOS) || available(MOMO_MOCK) || available(VNPAY_MOCK);
    }

    public PaymentGateway forAttempt(Payment payment) {
        // Historical ONLINE rows predate the provider column.
        PaymentGateway gateway = gateways.get(payment.getProvider() == null ? MOCK : payment.getProvider());
        if (gateway == null) {
            throw new PaymentConflictException(PaymentConflictException.GATEWAY_DISABLED,
                    "Cổng thanh toán không khả dụng.");
        }
        return gateway;
    }

    public GatewayVerification verify(Order order, List<Payment> attempts) {
        if (attempts.isEmpty()) {
            return new GatewayVerification(GatewayVerification.Result.NOT_PAID, null, null);
        }
        PaymentGateway gateway = forAttempt(attempts.getFirst());
        if (attempts.stream().anyMatch(p -> forAttempt(p) != gateway)) {
            return GatewayVerification.unknown(null);
        }
        return gateway.verify(order, attempts);
    }
}
