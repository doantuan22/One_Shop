package com.oneshop.service.shipping;

import com.oneshop.entity.ShipmentStatus;
import com.oneshop.entity.ShippingCarrier;

import java.time.LocalDateTime;

/** Journal identity is (carrier, externalEventId), including on webhook redelivery. */
public record VerifiedShipmentEvent(ShippingCarrier carrier, String externalEventId, String trackingCode,
                                    String carrierStatus, ShipmentStatus mappedStatus, LocalDateTime occurredAt) {}
