package com.oneshop.repository;

import com.oneshop.entity.StockTransfer;
import com.oneshop.entity.StockTransferStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.Optional;

public interface StockTransferRepository extends JpaRepository<StockTransfer, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from StockTransfer t where t.id = :id")
    Optional<StockTransfer> findByIdForUpdate(@Param("id") Long id);

    @EntityGraph(attributePaths = {"fromStore", "toStore", "createdBy", "approvedBy", "receivedBy", "cancelledBy", "items.product"})
    Optional<StockTransfer> findWithDetailsById(Long id);

    @EntityGraph(attributePaths = {"fromStore", "toStore", "createdBy", "approvedBy", "receivedBy"})
    @Query(value = """
            select t from StockTransfer t
            where (t.fromStore.id in :storeIds or t.toStore.id in :storeIds)
              and (:status is null or t.status = :status)
            order by t.createdAt desc, t.id desc""",
            countQuery = """
            select count(t) from StockTransfer t
            where (t.fromStore.id in :storeIds or t.toStore.id in :storeIds)
              and (:status is null or t.status = :status)""")
    Page<StockTransfer> findForStores(@Param("storeIds") Collection<Long> storeIds,
                                      @Param("status") StockTransferStatus status,
                                      Pageable pageable);
}
