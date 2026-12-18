package com.oneshop.service.allocation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * Outcome of a single-source allocation. On success {@code stores} has exactly one element covering the whole demand
 * and {@code failure} is null; on failure {@code stores} is empty, {@code unfulfilledProductIds} names the missing
 * SKUs, and {@code shortages} reports requested vs available quantities at the closest candidate source.
 */
public record AllocationResult(List<StoreAllocation> stores, AllocationFailure failure,
                               List<Long> unfulfilledProductIds, List<AllocationShortage> shortages) {

    public AllocationResult(List<StoreAllocation> stores, AllocationFailure failure,
                            List<Long> unfulfilledProductIds) {
        this(stores, failure, unfulfilledProductIds, List.of());
    }

    public static AllocationResult success(List<StoreAllocation> stores) {
        return new AllocationResult(List.copyOf(stores), null, List.of(), List.of());
    }

    public static AllocationResult failure(AllocationFailure failure, List<Long> unfulfilledProductIds) {
        return new AllocationResult(List.of(), failure, List.copyOf(unfulfilledProductIds), List.of());
    }

    public static AllocationResult failure(AllocationFailure failure, List<Long> unfulfilledProductIds,
                                           List<AllocationShortage> shortages) {
        return new AllocationResult(List.of(), failure, List.copyOf(unfulfilledProductIds), List.copyOf(shortages));
    }

    public boolean success() {
        return failure == null;
    }

    /** Number of Fulfillments the allocation will create (always 1 when successful). */
    public int fulfillmentCount() {
        return stores.size();
    }

    public boolean singleStore() {
        return success() && stores.size() == 1;
    }

    /** Deterministic fingerprint of which source supplies which SKU in which quantity. */
    public String signature() {
        StringBuilder plain = new StringBuilder();
        for (StoreAllocation store : stores) {
            plain.append('S').append(store.storeId()).append(':');
            for (AllocatedLine line : store.lines()) {
                plain.append(line.productId()).append('x').append(line.quantity()).append('@')
                        .append(line.storeProductId()).append(';');
            }
            plain.append('|');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(plain.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
