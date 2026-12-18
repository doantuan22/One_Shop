package com.oneshop.service.allocation;

/**
 * What one Store can sell of one SKU right now: {@code available = quantity - reserved_quantity} of an ACTIVE
 * StoreProduct at an eligible Store. Built by the caller; the engine never reads the database.
 *
 * <p>{@code regionRank} is 0 for a source in the destination region and grows with distance from it; callers that
 * do not rank sources leave it at 0, preserving the original largest-stock tie-break.
 */
public record StockOffer(Long storeProductId, Long storeId, Long productId, int available, int regionRank) {

    public StockOffer(Long storeProductId, Long storeId, Long productId, int available) {
        this(storeProductId, storeId, productId, available, 0);
    }
}
