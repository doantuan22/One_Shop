package com.oneshop.dto.response;

import com.oneshop.entity.StoreType;

public record LowStockAlertResponse(
        Long storeProductId,
        Long storeId,
        String storeName,
        StoreType storeType,
        Long productId,
        String sku,
        String productName,
        int quantity,
        int reservedQuantity,
        int availableQuantity,
        int minStock,
        Integer maxStock,
        int suggestedReplenishQty) {
}
