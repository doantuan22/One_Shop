package com.oneshop.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** End-of-day offline collection reconciliation for a branch: totals per collecting staff member. */
public record StoreReconciliationResponse(LocalDate date, List<String> storeNames,
                                          List<StoreReconciliationStaffRow> staff, int paymentCount,
                                          BigDecimal totalAmount) {
}
