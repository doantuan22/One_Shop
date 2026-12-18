package com.oneshop.dto.response;

import java.math.BigDecimal;
import java.util.List;

public record StoreReconciliationStaffRow(Long userId, String fullName, String email, int paymentCount,
                                          BigDecimal totalAmount, List<StoreReconciliationPaymentLine> payments) {
}
