package com.oneshop.repository;

import com.oneshop.entity.OrderCancelRequest;
import com.oneshop.entity.OrderCancelRequestStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OrderCancelRequestRepository extends JpaRepository<OrderCancelRequest, Long> {

    Optional<OrderCancelRequest> findFirstByOrderIdAndStatusOrderByIdDesc(Long orderId, OrderCancelRequestStatus status);

    Optional<OrderCancelRequest> findFirstByOrderIdOrderByIdDesc(Long orderId);

    List<OrderCancelRequest> findByOrderIdOrderByIdDesc(Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from OrderCancelRequest r where r.id = :id")
    Optional<OrderCancelRequest> findByIdForUpdate(@Param("id") Long id);

    /** The Order id of a request without loading it (so the Order lock can be taken first). */
    @Query("select r.order.id from OrderCancelRequest r where r.id = :id")
    Optional<Long> findOrderIdById(@Param("id") Long id);

    @EntityGraph(attributePaths = {"order", "requestedBy", "decidedBy"})
    @Query("select r from OrderCancelRequest r where (:status is null or r.status = :status)"
            + " order by r.requestedAt desc, r.id desc")
    Page<OrderCancelRequest> search(@Param("status") OrderCancelRequestStatus status, Pageable pageable);

    long countByStatus(OrderCancelRequestStatus status);

    // After approval there are no live parts; only show history wholly within the assigned warehouses.
    String WAREHOUSE_SCOPE = """
            exists (select 1 from OrderFulfillment f where f.order = r.order
                and (r.status = 'APPROVED' or f.status <> 'CANCELLED') and f.store.id in :stores)
            and not exists (select 1 from OrderFulfillment f where f.order = r.order
                and (r.status = 'APPROVED' or f.status <> 'CANCELLED') and f.store.id not in :stores)
            """;

    @EntityGraph(attributePaths = {"order", "requestedBy", "decidedBy"})
    @Query("select r from OrderCancelRequest r where (:status is null or r.status = :status) and "
            + WAREHOUSE_SCOPE + " order by r.requestedAt desc, r.id desc")
    Page<OrderCancelRequest> searchScoped(@Param("status") OrderCancelRequestStatus status,
                                          @Param("stores") List<Long> stores, Pageable pageable);

    @Query("select count(r) from OrderCancelRequest r where r.status = :status and " + WAREHOUSE_SCOPE)
    long countScoped(@Param("status") OrderCancelRequestStatus status, @Param("stores") List<Long> stores);
}
