package com.oneshop.repository;

import com.oneshop.entity.StoreType;

/**
 * Scalar projection of an active sellable offer for read-only / pre-lock single-source selection
 * (never attaches Store or StoreProduct entities into the JPA persistence context before PESSIMISTIC_WRITE).
 */
public record CheckoutOfferRow(Long storeProductId, Long storeId, StoreType storeType,
                               boolean deliveryEnabled, boolean pickupEnabled, String shippingRegion,
                               boolean expressDeliveryEnabled, String provinceCity,
                               Long productId, int availableQuantity) {
}
