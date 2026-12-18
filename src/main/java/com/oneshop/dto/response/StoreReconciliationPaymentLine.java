package com.oneshop.dto.response;

import com.oneshop.entity.PaymentMethod;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record StoreReconciliationPaymentLine(Long paymentId, Long orderId, BigDecimal amount, PaymentMethod method,
                                             LocalDateTime paidAt, String transactionCode) {
}
