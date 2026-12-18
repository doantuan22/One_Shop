package com.oneshop.service.shipping;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.Shipment;
import com.oneshop.entity.ShipmentEvent;
import com.oneshop.entity.ShipmentStatus;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.ShipmentEventRepository;
import com.oneshop.repository.ShipmentRepository;
import com.oneshop.service.fulfillment.DeliveryTransitionService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Objects;

import static com.oneshop.entity.ShipmentStatus.*;

@Service
public class ShipmentWebhookService {
    private final OrderRepository orders;
    private final OrderFulfillmentRepository fulfillments;
    private final ShipmentRepository shipments;
    private final ShipmentEventRepository events;
    private final DeliveryTransitionService transitions;
    private final TransactionTemplate transaction;

    public ShipmentWebhookService(OrderRepository orders, OrderFulfillmentRepository fulfillments,
                                  ShipmentRepository shipments, ShipmentEventRepository events,
                                  DeliveryTransitionService transitions, PlatformTransactionManager manager) {
        this.orders = orders;
        this.fulfillments = fulfillments;
        this.shipments = shipments;
        this.events = events;
        this.transitions = transitions;
        transaction = new TransactionTemplate(manager);
        // A waiter must see the winner's journal and payment writes after acquiring the order lock.
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** False means registration has not arrived yet; leave the event ID available for retry. */
    public boolean accept(VerifiedShipmentEvent event) {
        try {
            return Boolean.TRUE.equals(transaction.execute(status -> record(event)));
        } catch (DataIntegrityViolationException ex) {
            // Same carrier event ID racing on different orders: check only after the loser rolled back.
            if (recorded(event)) {
                return true;
            }
            throw ex;
        }
    }

    private boolean recorded(VerifiedShipmentEvent event) {
        return events.findByCarrierAndExternalEventId(event.carrier(), event.externalEventId()).isPresent();
    }

    private boolean record(VerifiedShipmentEvent event) {
        var key = shipments.findKey(event.carrier(), event.trackingCode()).orElse(null);
        if (key == null) {
            return recorded(event);
        }
        Order order = orders.findByIdForUpdate(key.getOrderId()).orElseThrow();
        OrderFulfillment part = fulfillments.findByIdForUpdate(key.getFulfillmentId()).orElseThrow();
        Shipment shipment = shipments.findByIdForUpdate(key.getId()).orElseThrow();
        if (recorded(event)) {
            return true;
        }
        // MySQL's case-insensitive lookup alone is not an exact waybill match.
        if (shipment.getCarrier() != event.carrier() || !shipment.getTrackingCode().equals(event.trackingCode())
                || !shipment.getOrder().getId().equals(order.getId())
                || !shipment.getFulfillment().getId().equals(part.getId())
                || !part.getOrder().getId().equals(order.getId())) {
            return false;
        }

        ShipmentEvent row = new ShipmentEvent();
        row.setShipment(shipment);
        row.setCarrier(event.carrier());
        row.setExternalEventId(event.externalEventId());
        row.setTrackingCode(event.trackingCode());
        row.setCarrierStatus(event.carrierStatus());
        row.setMappedStatus(event.mappedStatus());
        row.setOccurredAt(event.occurredAt());
        events.saveAndFlush(row);

        ShipmentStatus next = event.mappedStatus();
        if (!event.trackingCode().equals(part.getTrackingCode())
                || !Objects.equals(part.getShippedAt(), shipment.getShippedAt())
                || !forward(shipment.getStatus(), next, part.getStatus())) {
            return true;
        }
        LocalDateTime now = row.getReceivedAt();
        LocalDateTime occurred = event.occurredAt() == null ? now : event.occurredAt();
        if (next == DELIVERED) {
            transitions.applyLocked(order, part, FulfillmentAction.COMPLETE_DELIVERY, null, null);
            shipment.setDeliveredAt(occurred);
        } else if (next == FAILED) {
            transitions.applyLocked(order, part, FulfillmentAction.FAIL_DELIVERY,
                    event.carrier() + ": " + event.carrierStatus(), null);
        } else if (next == CANCELLED) {
            shipment.setCancelledAt(occurred);
        }
        shipment.setStatus(next);
        shipment.setLastSyncedAt(now);
        return true;
    }

    private static boolean forward(ShipmentStatus from, ShipmentStatus to, OrderFulfillmentStatus part) {
        // Carrier return scans never substitute for warehouse inspection.
        if (part == OrderFulfillmentStatus.RETURNING || part == OrderFulfillmentStatus.FAILED) {
            return switch (from) {
                case IN_TRANSIT, OUT_FOR_DELIVERY, FAILED -> to == RETURNING || to == RETURNED;
                case RETURNING -> to == RETURNED;
                default -> false;
            };
        }
        if (part != OrderFulfillmentStatus.SHIPPING) {
            return false;
        }
        return switch (from) {
            case CREATED -> to == PICKING || to == IN_TRANSIT || to == CANCELLED;
            case PICKING -> to == IN_TRANSIT || to == CANCELLED;
            case IN_TRANSIT -> to == OUT_FOR_DELIVERY || to == DELIVERED || to == FAILED;
            case OUT_FOR_DELIVERY -> to == DELIVERED || to == FAILED;
            default -> false;
        };
    }
}
