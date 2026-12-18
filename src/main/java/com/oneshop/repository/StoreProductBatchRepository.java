package com.oneshop.repository;

import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.StoreProductBatch;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface StoreProductBatchRepository extends JpaRepository<StoreProductBatch, Long> {

    List<StoreProductBatch> findByStoreProductIdOrderByExpiryDateAscIdAsc(Long storeProductId);

    List<StoreProductBatch> findByStoreProductIdAndConditionAndQtyGreaterThanAndExpiryDateGreaterThanEqualOrderByExpiryDateAscIdAsc(
            Long storeProductId, BatchCondition condition, int minQty, LocalDate minExpiryDate);

    Optional<StoreProductBatch> findByStoreProductIdAndLotNoAndCondition(
            Long storeProductId, String lotNo, BatchCondition condition);

    List<StoreProductBatch> findByStoreProductIdAndLotNoOrderByConditionAscIdAsc(Long storeProductId, String lotNo);

    boolean existsByStoreProductId(Long storeProductId);

    /** Locked FEFO read: SEALED batches at or above the shelf-life threshold, nearest expiry first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from StoreProductBatch b
            where b.storeProduct.id = :storeProductId
              and b.condition = com.oneshop.entity.BatchCondition.SEALED
              and b.expiryDate >= :minExpiryDate
            order by b.expiryDate asc, b.id asc""")
    List<StoreProductBatch> findSellableForUpdate(@Param("storeProductId") Long storeProductId,
                                                  @Param("minExpiryDate") LocalDate minExpiryDate);

    /** Locked lookup of one lot (unique key store_product + lot_no + condition), e.g. when receiving a lot. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from StoreProductBatch b
            where b.storeProduct.id = :storeProductId
              and b.lotNo = :lotNo
              and b.condition = :condition""")
    Optional<StoreProductBatch> findForUpdateByStoreProductIdAndLotNoAndCondition(
            @Param("storeProductId") Long storeProductId, @Param("lotNo") String lotNo,
            @Param("condition") BatchCondition condition);

    /** Sum of sellable SEALED batch quantities (at or above the shelf-life threshold). */
    @Query("""
            select coalesce(sum(b.qty), 0) from StoreProductBatch b
            where b.storeProduct.id = :storeProductId
              and b.condition = com.oneshop.entity.BatchCondition.SEALED
              and b.expiryDate >= :minExpiryDate""")
    long sumSellable(@Param("storeProductId") Long storeProductId, @Param("minExpiryDate") LocalDate minExpiryDate);

    /**
     * Reconcile query: batch-managed StoreProducts whose quantity does not equal the sum of their sellable SEALED
     * batches. No scheduler calls it yet.
     */
    @Query(value = """
            select s.store_product_id from store_products s
            where exists (select 1 from store_product_batches b where b.store_product_id = s.store_product_id)
              and s.quantity <> (
                select coalesce(sum(b.qty), 0) from store_product_batches b
                where b.store_product_id = s.store_product_id
                  and b.batch_condition = 'SEALED'
                  and b.expiry_date >= :minExpiryDate)
            order by s.store_product_id""", nativeQuery = true)
    List<Long> findInconsistentQuantityStoreProductIds(@Param("minExpiryDate") LocalDate minExpiryDate);
}
