package com.oneshop.service.allocation;

/** Shortfall of one SKU at the evaluated single fulfillment source. */
public record AllocationShortage(Long productId, int requested, int available) {
}
