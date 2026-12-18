package com.oneshop.repository;

import com.oneshop.entity.Shipment;
import com.oneshop.entity.ShippingCarrier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ShipmentRepository extends JpaRepository<Shipment, Long> {

    Optional<Shipment> findByCarrierAndTrackingCode(ShippingCarrier carrier, String trackingCode);

    List<Shipment> findByOrderIdOrderByIdDesc(Long orderId);

    List<Shipment> findByFulfillmentIdOrderByIdDesc(Long fulfillmentId);
}
