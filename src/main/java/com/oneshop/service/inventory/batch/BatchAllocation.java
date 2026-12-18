package com.oneshop.service.inventory.batch;

import com.oneshop.entity.StoreProductBatch;

import java.time.LocalDate;

/** One batch quantity taken by a FEFO pick. */
public record BatchAllocation(StoreProductBatch batch, int quantity) {

    public Long batchId() {
        return batch.getId();
    }

    public String lotNo() {
        return batch.getLotNo();
    }

    public LocalDate expiryDate() {
        return batch.getExpiryDate();
    }
}
