package com.oneshop.repository;

import com.oneshop.entity.Payment;
import com.oneshop.entity.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    List<Payment> findByOrderIdOrderByCreatedAtAsc(Long orderId);

    // Explicit FK predicate avoids the derived query's unnecessary orders join during locked reconciliation.
    @Query("select p from Payment p where p.order.id = :orderId order by p.id")
    List<Payment> findByOrderIdOrderByIdAsc(@Param("orderId") Long orderId);

    /**
     * Caller holds this Order's write lock. No legitimate concurrent writer can own one of its Payment rows.
     * Skip locked rows without waiting for unrelated transactions.
     * Ordinary views must use the regular committed query above.
     */
    @Query(value = "select p.* from payments p "
            + "where p.order_id = :orderId order by p.payment_id for update skip locked", nativeQuery = true)
    List<Payment> findForLockedOrder(@Param("orderId") Long orderId);

    Optional<Payment> findByIdAndOrderId(Long paymentId, Long orderId);

    Optional<Payment> findByProviderOrderCode(Long providerOrderCode);

    boolean existsByProviderOrderCode(Long providerOrderCode);

    @Query("select p.order.id from Payment p where p.providerOrderCode = :orderCode")
    Optional<Long> findOrderIdByProviderOrderCode(@Param("orderCode") Long orderCode);

    /** The Order id of a Payment without loading the row (so the Order lock can be taken before the row is read). */
    @Query("select p.order.id from Payment p where p.id = :paymentId")
    Optional<Long> findOrderIdById(@Param("paymentId") Long paymentId);

    Optional<Payment> findFirstByOrderIdAndStatusOrderByIdAsc(Long orderId, PaymentStatus status);
}
