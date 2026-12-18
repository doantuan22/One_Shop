package com.oneshop.dto.response;

import com.oneshop.entity.ActiveStatus;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.math.BigDecimal;

/** Staff/Admin view of a StoreProduct. Includes the exact quantity, so it must never reach a Client. */
public record StoreProductStockResponse(Long storeProductId, Long storeId, String storeName, Long productId,
                                        String sku, String productName, BigDecimal price, int quantity,
                                        ActiveStatus status, @JsonIgnore Integer reservedQuantity,
                                        @JsonIgnore Integer minStock, @JsonIgnore Integer maxStock) {
    public StoreProductStockResponse(Long storeProductId, Long storeId, String storeName, Long productId,
                                     String sku, String productName, BigDecimal price, int quantity, ActiveStatus status) {
        this(storeProductId, storeId, storeName, productId, sku, productName, price, quantity, status, null, null, null);
    }

    public StoreProductStockResponse withLevels(int reserved, int min, Integer max) {
        return new StoreProductStockResponse(storeProductId, storeId, storeName, productId, sku, productName,
                price, quantity, status, reserved, min, max);
    }
}
