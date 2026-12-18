package com.oneshop.repository;

import com.oneshop.entity.ShipmentEvent;
import com.oneshop.entity.ShippingCarrier;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ShipmentEventRepository extends JpaRepository<ShipmentEvent, Long> {

    Optional<ShipmentEvent> findByCarrierAndExternalEventId(ShippingCarrier carrier, String externalEventId);

    List<ShipmentEvent> findByShipmentIdOrderByReceivedAtDescIdDesc(Long shipmentId);
}
