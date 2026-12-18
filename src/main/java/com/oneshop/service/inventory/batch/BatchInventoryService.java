package com.oneshop.service.inventory.batch;

import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.StoreProductBatch;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/**
 * FEFO inventory batches (D2).
 *
 * <p>Invariant for a batch-managed StoreProduct (any StoreProduct with at least one batch row):
 * {@code store_products.quantity} equals the sum of its SEALED batches whose expiry date is at or after
 * {@link #minimumSellableExpiryDate()}. StoreProducts with zero batches are legacy and keep the plain quantity
 * behaviour.
 */
public interface BatchInventoryService {

    /** Receives a lot of {@code quantity} units; increments the existing lot row or creates a new one. */
    StoreProductBatch addBatch(Long storeProductId, String lotNo, LocalDate expiryDate, int quantity,
                               BatchCondition condition);

    @Transactional
    default StoreProductBatch addBatch(Long storeProductId, String lotNo, LocalDate expiryDate, int quantity) {
        return addBatch(storeProductId, lotNo, expiryDate, quantity, BatchCondition.SEALED);
    }

    /**
     * Allocates {@code quantity} units from sellable SEALED batches nearest-expiry-first under row locks and
     * decrements their quantities. Throws {@code BadRequestException} when the sellable total is insufficient
     * (nothing is decremented).
     */
    List<BatchAllocation> pickFefo(Long storeProductId, int quantity);

    /**
     * Adds {@code quantity} units to the nearest-expiry sellable SEALED batch of the product, under row locks.
     * Used by positive stock writers so the quantity invariant keeps holding.
     */
    StoreProductBatch addToSellableBatch(Long storeProductId, int quantity);

    /** Sum of SEALED batch quantities whose expiry is at or after {@link #minimumSellableExpiryDate()}. */
    long sellableTotal(Long storeProductId);

    /** True when the StoreProduct has any batch row; false keeps the legacy non-batch behaviour. */
    boolean isBatchManaged(Long storeProductId);

    /** Earliest expiry date still sellable: today plus the configured minimum shelf-life days. */
    LocalDate minimumSellableExpiryDate();

    /** StoreProduct ids of batch-managed products whose quantity differs from their sellable batch total. */
    List<Long> findQuantityMismatches();
}
