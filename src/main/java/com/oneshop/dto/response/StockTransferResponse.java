package com.oneshop.dto.response;

import com.oneshop.entity.StockTransferStatus;
import com.oneshop.entity.StoreType;

import java.time.LocalDateTime;
import java.util.List;

public record StockTransferResponse(
        Long id,
        Long fromStoreId,
        String fromStoreCode,
        String fromStoreName,
        StoreType fromStoreType,
        Long toStoreId,
        String toStoreCode,
        String toStoreName,
        StoreType toStoreType,
        StockTransferStatus status,
        boolean approved,
        String note,
        Long createdById,
        String createdByName,
        String createdByEmail,
        Long approvedById,
        String approvedByName,
        String approvedByEmail,
        Long receivedById,
        String receivedByName,
        Long cancelledById,
        String cancelledByName,
        LocalDateTime createdAt,
        LocalDateTime approvedAt,
        LocalDateTime shippedAt,
        LocalDateTime receivedAt,
        LocalDateTime cancelledAt,
        List<StockTransferItemResponse> items) {
}
