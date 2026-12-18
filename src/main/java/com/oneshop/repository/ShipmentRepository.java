package com.oneshop.repository;

import com.oneshop.entity.Shipment;
import com.oneshop.entity.ShippingCarrier;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ShipmentRepository extends JpaRepository<Shipment, Long> {

    interface ShipmentKey {
        Long getId();
        Long getOrderId();
        Long getFulfillmentId();
    }

    // Do not load mutable shipment state into the persistence context before acquiring the locks.
    @Query("""
            select s.id as id, s.order.id as orderId, s.fulfillment.id as fulfillmentId
            from Shipment s where s.carrier = :carrier and s.trackingCode = :tracking
            """)
    Optional<ShipmentKey> findKey(@Param("carrier") ShippingCarrier carrier, @Param("tracking") String tracking);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Shipment s where s.id = :id")
    Optional<Shipment> findByIdForUpdate(@Param("id") Long id);

    Optional<Shipment> findByCarrierAndTrackingCode(ShippingCarrier carrier, String trackingCode);

    boolean existsByFulfillmentIdAndTrackingCode(Long fulfillmentId, String trackingCode);

    List<Shipment> findByOrderIdOrderByIdDesc(Long orderId);

    List<Shipment> findByFulfillmentIdOrderByIdDesc(Long fulfillmentId);
}
