package com.oneshop.entity;

/** Normalized 3PL shipment lifecycle statuses (P2 / D4). */
public enum ShipmentStatus {
    CREATED,
    PICKING,
    IN_TRANSIT,
    OUT_FOR_DELIVERY,
    DELIVERED,
    FAILED,
    RETURNING,
    RETURNED,
    CANCELLED
}
