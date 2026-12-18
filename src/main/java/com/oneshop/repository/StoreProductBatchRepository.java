package com.oneshop.repository;

import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.StoreProductBatch;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface StoreProductBatchRepository extends JpaRepository<StoreProductBatch, Long> {

    List<StoreProductBatch> findByStoreProductIdOrderByExpiryDateAscIdAsc(Long storeProductId);

    List<StoreProductBatch> findByStoreProductIdAndConditionAndQtyGreaterThanAndExpiryDateGreaterThanEqualOrderByExpiryDateAscIdAsc(
            Long storeProductId, BatchCondition condition, int minQty, LocalDate minExpiryDate);

    Optional<StoreProductBatch> findByStoreProductIdAndLotNoAndCondition(
            Long storeProductId, String lotNo, BatchCondition condition);
}
