package com.oneshop.repository;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * Read-only projection queries over {@code order_fulfillments}, {@code order_fulfillment_status_history},
 * {@code order_status_history}, and {@code payments} for SLA metrics calculation.
 */
public interface SlaMetricsRepository extends Repository<OrderFulfillment, Long> {

    String TIMING_SELECT = """
            select f.id as fulfillmentId,
                   o.id as orderId,
                   s.id as storeId,
                   s.code as storeCode,
                   s.name as storeName,
                   f.fulfillmentType as fulfillmentType,
                   o.paymentMethod as paymentMethod,
                   o.paymentStatus as paymentStatus,
                   o.orderStatus as orderStatus,
                   f.status as status,
                   f.assignedAt as assignedAt,
                   f.preparedAt as preparedAt,
                   f.packedAt as packedAt,
                   f.readyAt as readyAt,
                   f.pickedUpAt as pickedUpAt,
                   f.shippedAt as shippedAt,
                   f.completedAt as completedAt,
                   f.updatedAt as updatedAt,
                   f.deliveryAttempts as deliveryAttempts,
                   f.trackingCode as trackingCode,
                   (select max(osh.changedAt) from OrderStatusHistory osh
                    where osh.order.id = o.id and osh.newStatus = com.oneshop.entity.OrderStatus.CONFIRMED) as orderConfirmedAt,
                   (select max(p.paidAt) from Payment p
                    where p.order.id = o.id and p.status = com.oneshop.entity.PaymentStatus.SUCCESS) as orderPaidAt
            from OrderFulfillment f
            join f.order o
            join f.store s
            where (f.status <> com.oneshop.entity.OrderFulfillmentStatus.CANCELLED
                   or f.preparedAt is not null
                   or exists (select 1 from OrderFulfillmentStatusHistory h
                              where h.fulfillment.id = f.id
                                and h.newStatus <> com.oneshop.entity.OrderFulfillmentStatus.CONFIRMED
                                and h.newStatus <> com.oneshop.entity.OrderFulfillmentStatus.CANCELLED))
            """;

    String HISTORY_SELECT = """
            select h.fulfillment.id as fulfillmentId,
                   h.oldStatus as oldStatus,
                   h.newStatus as newStatus,
                   h.changedAt as changedAt
            from OrderFulfillmentStatusHistory h
            """;

    @Query(TIMING_SELECT + " order by f.id asc")
    List<FulfillmentTimingRow> findTimingRows();

    @Query(TIMING_SELECT + " and s.id in :storeIds order by f.id asc")
    List<FulfillmentTimingRow> findTimingRowsByStoreIds(@Param("storeIds") Collection<Long> storeIds);

    @Query(HISTORY_SELECT + " order by h.fulfillment.id asc, h.changedAt asc, h.id asc")
    List<FulfillmentHistoryRow> findHistoryRows();

    @Query(HISTORY_SELECT + " where h.fulfillment.store.id in :storeIds order by h.fulfillment.id asc, h.changedAt asc, h.id asc")
    List<FulfillmentHistoryRow> findHistoryRowsByStoreIds(@Param("storeIds") Collection<Long> storeIds);

    interface FulfillmentTimingRow {
        Long getFulfillmentId();

        Long getOrderId();

        Long getStoreId();

        String getStoreCode();

        String getStoreName();

        FulfillmentType getFulfillmentType();

        PaymentMethod getPaymentMethod();

        OrderPaymentStatus getPaymentStatus();

        OrderStatus getOrderStatus();

        OrderFulfillmentStatus getStatus();

        LocalDateTime getAssignedAt();

        LocalDateTime getPreparedAt();

        LocalDateTime getPackedAt();

        LocalDateTime getReadyAt();

        LocalDateTime getPickedUpAt();

        LocalDateTime getShippedAt();

        LocalDateTime getCompletedAt();

        LocalDateTime getUpdatedAt();

        int getDeliveryAttempts();

        String getTrackingCode();

        LocalDateTime getOrderConfirmedAt();

        LocalDateTime getOrderPaidAt();
    }

    interface FulfillmentHistoryRow {
        Long getFulfillmentId();

        OrderFulfillmentStatus getOldStatus();

        OrderFulfillmentStatus getNewStatus();

        LocalDateTime getChangedAt();
    }
}
