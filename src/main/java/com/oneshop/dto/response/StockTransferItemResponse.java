package com.oneshop.dto.response;

public record StockTransferItemResponse(
        Long id,
        Long productId,
        String sku,
        String productName,
        Long storeProductId,
        int quantity) {
}
