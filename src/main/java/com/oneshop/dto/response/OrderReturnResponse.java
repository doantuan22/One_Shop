package com.oneshop.dto.response;

import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.ReturnDisposition;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * A return request as the screens show it. The Customer view carries no Administrator or Staff names
 * ({@code reviewerName}, {@code handlerName} are {@code null}); the Admin view carries both.
 *
 * @param refundAmount sum of line net amounts including any shipping refund
 */
public record OrderReturnResponse(Long returnId, Long orderId, String customerName, String customerEmail,
                                  OrderReturnStatus status, String reason, LocalDateTime receivedAt,
                                  LocalDateTime requestedAt, BigDecimal refundAmount, String reviewerName,
                                  LocalDateTime reviewedAt, String reviewNote, LocalDateTime completedAt,
                                  List<Item> items, List<String> imageUrls, OrderReturnReason reasonCode,
                                  String refundBankName, String refundAccountNumber, String refundAccountHolder) {

    /** The account number shown in admin lists: only the last four characters are visible. */
    public String maskedAccountNumber() {
        if (refundAccountNumber == null || refundAccountNumber.isBlank()) {
            return null;
        }
        String digits = refundAccountNumber.trim();
        return digits.length() <= 4 ? "****" : "****" + digits.substring(digits.length() - 4);
    }

    /** @param handlerName Staff who chose the disposition ({@code null} for the Customer and while PENDING) */
    public record Item(Long returnItemId, String productName, int quantity, BigDecimal unitPrice, BigDecimal subtotal,
                       String storeName, ReturnDisposition disposition, String handlerName, LocalDateTime handledAt,
                       String handleNote, BigDecimal discountAmount, BigDecimal shippingRefund,
                       BigDecimal netRefundAmount, OrderReturnCondition condition) {
    }

    public long pendingItems() {
        return items.stream().filter(i -> i.disposition() == ReturnDisposition.PENDING).count();
    }
}
