package com.oneshop.service.fulfillment;

import com.oneshop.entity.DeliveryMode;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;

import java.time.LocalDate;

/**
 * Optional filters of the Staff queue. {@code storeId} narrows the assigned Stores, it never widens them: a Store
 * outside the assignments is refused, not ignored. All fields are optional.
 *
 * @param openOnly  only open work (CONFIRMED, PREPARING, PACKED, SHIPPING, READY_FOR_PICKUP, FAILED, RETURNING)
 * @param storeArea when {@code true}, restricts results to store-handled fulfillments ({@code STORE_PICKUP} or
 *                  {@code DELIVERY} with {@code deliveryMode = EXPRESS_2H})
 */
public record FulfillmentQueueFilter(Long storeId, OrderFulfillmentStatus status, FulfillmentType type,
                                     Long orderId, LocalDate from, LocalDate to, boolean openOnly,
                                     DeliveryMode deliveryMode, boolean storeArea) {

    public FulfillmentQueueFilter(Long storeId, OrderFulfillmentStatus status, FulfillmentType type,
                                  Long orderId, LocalDate from, LocalDate to, boolean openOnly) {
        this(storeId, status, type, orderId, from, to, openOnly, null, false);
    }

    public static FulfillmentQueueFilter none() {
        return new FulfillmentQueueFilter(null, null, null, null, null, null, false, null, false);
    }

    public static FulfillmentQueueFilter openWork() {
        return new FulfillmentQueueFilter(null, null, null, null, null, null, true, null, false);
    }
}
