package com.oneshop;

import com.oneshop.config.SlaProperties;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.SlaDashboardResponse;
import com.oneshop.dto.response.SlaDashboardResponse.BreachItem;
import com.oneshop.dto.response.SlaDashboardResponse.StageMetric;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.payment.PaymentReconciliationService;
import com.oneshop.service.sla.SlaDashboardService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDateTime;
import java.util.List;

import static com.oneshop.FulfillmentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SlaDashboardServiceDatabaseIntegrationTest extends ReviewV3TestSupport {

    @Autowired
    private SlaDashboardService slaService;

    @Autowired
    private SlaProperties slaProperties;

    @Test
    void propertiesHavePositiveDefaultsAndValidateBounds() {
        assertThat(slaProperties.getPrepareHours()).isEqualTo(4);
        assertThat(slaProperties.getPackHours()).isEqualTo(4);
        assertThat(slaProperties.getShipHours()).isEqualTo(12);
        assertThat(slaProperties.getDeliverHours()).isEqualTo(48);

        SlaProperties custom = new SlaProperties();
        assertThatThrownBy(() -> custom.setPrepareHours(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> custom.setPackHours(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> custom.setShipHours(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> custom.setDeliverHours(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void accessControlAndWarehouseStoreScopingAreEnforced() {
        long whOrderId = data.codDelivery(WH_HCM, SERUM, 1);
        long whFulfillmentId = data.onlyFulfillment(whOrderId);
        LocalDateTime tenHoursAgo = LocalDateTime.now().withNano(0).minusHours(10);
        jdbc.update("update order_fulfillments set assigned_at = ? where fulfillment_id = ?", tenHoursAgo, whFulfillmentId);

        long thuducOrderId = data.payAtStorePickup("OS-THUDUC", SHAMPOO, 1);
        long thuducFulfillmentId = data.onlyFulfillment(thuducOrderId);
        jdbc.update("update order_fulfillments set assigned_at = ? where fulfillment_id = ?", tenHoursAgo, thuducFulfillmentId);

        SlaDashboardResponse warehouse = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        long whStoreId = data.storeId(WH_HCM);
        assertThat(warehouse.storeScoped()).isTrue();
        assertThat(warehouse.storeIds()).containsExactly(whStoreId);
        assertThat(warehouse.totalActiveCount()).isEqualTo(1L);
        assertThat(warehouse.breaches()).extracting(BreachItem::fulfillmentId).containsExactly(whFulfillmentId);
        assertThat(warehouse.breaches()).noneMatch(b -> b.fulfillmentId().equals(thuducFulfillmentId));

        SlaDashboardResponse chain = data.asRole(ADMIN, "ROLE_ADMIN", () -> slaService.getChainDashboard());
        assertThat(chain.storeScoped()).isFalse();
        assertThat(chain.storeIds()).isEmpty();
        assertThat(chain.breaches()).extracting(BreachItem::fulfillmentId)
                .contains(whFulfillmentId, thuducFulfillmentId);

        SlaDashboardResponse adminWhOnly = data.asRole(ADMIN, "ROLE_ADMIN", () -> slaService.getChainDashboard(whStoreId));
        assertThat(adminWhOnly.storeScoped()).isTrue();
        assertThat(adminWhOnly.storeIds()).containsExactly(whStoreId);
        assertThat(adminWhOnly.breaches()).extracting(BreachItem::fulfillmentId).containsExactly(whFulfillmentId);

        // Retail branch staff, customer, and admin cannot call the warehouse endpoint; non-admin cannot call chain endpoint.
        assertThatThrownBy(() -> data.asStaff(STAFF_THUDUC, () -> slaService.getWarehouseDashboard()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> data.asRole(ALICE, "ROLE_CUSTOMER", () -> slaService.getWarehouseDashboard()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> data.asStaff(STAFF_WH, () -> slaService.getChainDashboard()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> data.asRole(ALICE, "ROLE_CUSTOMER", () -> slaService.getChainDashboard()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void onlineOrdersExcludeUnpaidAndStartPrepareSlaAtConfirmedOrPaidTime() {
        long onlineOrderId = placeOnlineDelivery(SERUM);
        long fulfillmentId = data.onlyFulfillment(onlineOrderId);

        // Checkout created the fulfillment 10h ago, while payment has NOT been settled yet.
        LocalDateTime tenHoursAgo = LocalDateTime.now().withNano(0).minusHours(10);
        jdbc.update("update order_fulfillments set assigned_at = ? where fulfillment_id = ?", tenHoursAgo, fulfillmentId);

        SlaDashboardResponse beforePay = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        assertThat(beforePay.totalActiveCount()).isZero();
        assertThat(beforePay.totalBreachCount()).isZero();
        assertThat(beforePay.stage(OrderFulfillmentStatus.CONFIRMED).orElseThrow().activeCount()).isZero();

        // Payment succeeds now: assigned_at is 10h ago, but confirmed/paid time is ~0m ago (< 4h prepare threshold).
        customer(ALICE, () -> payment.simulate(ALICE, onlineOrderId, data.attemptId(onlineOrderId),
                PaymentReconciliationService.SimulatedResult.SUCCESS));

        SlaDashboardResponse rightAfterPay = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric confirmedNow = rightAfterPay.stage(OrderFulfillmentStatus.CONFIRMED).orElseThrow();
        assertThat(confirmedNow.activeCount()).isEqualTo(1L);
        assertThat(confirmedNow.breachedCount()).isZero();
        assertThat(confirmedNow.oldestAgeMinutes()).isBetween(0L, 2L);
        assertThat(rightAfterPay.breaches()).isEmpty();

        // Backdate order confirmation & payment to 5h ago (> 4h prepare threshold): now it breaches PREPARE by ~1h.
        LocalDateTime fiveHoursAgo = LocalDateTime.now().withNano(0).minusHours(5);
        jdbc.update("update order_status_history set changed_at = ? where order_id = ? and new_status = 'CONFIRMED'",
                fiveHoursAgo, onlineOrderId);
        jdbc.update("update payments set paid_at = ? where order_id = ? and status = 'SUCCESS'",
                fiveHoursAgo, onlineOrderId);

        SlaDashboardResponse breached = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric confirmedBreached = breached.stage(OrderFulfillmentStatus.CONFIRMED).orElseThrow();
        assertThat(confirmedBreached.breachedCount()).isEqualTo(1L);
        assertThat(confirmedBreached.oldestAgeMinutes()).isBetween(299L, 301L);
        assertThat(breached.breaches()).hasSize(1);
        BreachItem item = breached.breaches().getFirst();
        assertThat(item.fulfillmentId()).isEqualTo(fulfillmentId);
        assertThat(item.stageKey()).isEqualTo("PREPARE");
        assertThat(item.thresholdHours()).isEqualTo(4);
        assertThat(item.overdueMinutes()).isBetween(59L, 61L);

        // Move to PREPARING at 3h ago -> PREPARE completed duration should be ~2h (120 min), not 7h (from assigned_at).
        LocalDateTime threeHoursAgo = fiveHoursAgo.plusHours(2);
        data.asStaff(STAFF_WH, () -> staff.perform(fulfillmentId, FulfillmentAction.PREPARE, null));
        jdbc.update("update order_fulfillments set prepared_at = ? where fulfillment_id = ?", threeHoursAgo, fulfillmentId);

        SlaDashboardResponse afterPrepare = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric prepareStats = afterPrepare.stage(OrderFulfillmentStatus.CONFIRMED).orElseThrow();
        assertThat(prepareStats.activeCount()).isZero();
        assertThat(prepareStats.completedSampleCount()).isEqualTo(1L);
        assertThat(prepareStats.averageDurationMinutes()).isEqualTo(120.0);
    }

    @Test
    void redeliveryUsesHistoryEntryTimeAndPreservesShipDurationWhenShippedAtIsCleared() {
        long orderId = data.codDelivery(WH_HCM, SERUM, 1);
        long fulfillmentId = data.onlyFulfillment(orderId);

        data.asStaff(STAFF_WH, () -> {
            staff.perform(fulfillmentId, FulfillmentAction.PREPARE, null);
            staff.perform(fulfillmentId, FulfillmentAction.PACK, null);
            staff.perform(fulfillmentId, FulfillmentAction.SHIP, "TRK-SLA-01");
            staff.perform(fulfillmentId, FulfillmentAction.FAIL_DELIVERY, "Khách không nghe máy lần 1");
            staff.perform(fulfillmentId, FulfillmentAction.REDELIVER, "Hẹn giao lại");
        });

        // Verify redelivery cleared shipped_at on order_fulfillments.
        assertThat(jdbc.queryForObject("select shipped_at from order_fulfillments where fulfillment_id = ?",
                Object.class, fulfillmentId)).isNull();

        LocalDateTime base = LocalDateTime.now().withNano(0);
        LocalDateTime tAssigned = base.minusHours(36);
        LocalDateTime tPrepared = base.minusHours(34);
        LocalDateTime tPacked1 = base.minusHours(30);
        LocalDateTime tShipped1 = base.minusHours(26);   // PACKED -> SHIPPING attempt 1 = 4h (240 min)
        LocalDateTime tFailed1 = base.minusHours(20);
        LocalDateTime tRedeliver = base.minusHours(2);   // REDELIVER -> PACKED 2h ago (under 12h ship threshold)

        jdbc.update("update order_fulfillments set assigned_at = ?, prepared_at = ?, packed_at = ? where fulfillment_id = ?",
                tAssigned, tPrepared, tPacked1, fulfillmentId);
        setHistoryTime(fulfillmentId, "CONFIRMED", tAssigned);
        setHistoryTime(fulfillmentId, "PREPARING", tPrepared);
        setHistoryTime(fulfillmentId, "PACKED", "PREPARING", tPacked1);
        setHistoryTime(fulfillmentId, "SHIPPING", tShipped1);
        setHistoryTime(fulfillmentId, "FAILED", tFailed1);
        setHistoryTime(fulfillmentId, "PACKED", "FAILED", tRedeliver);

        SlaDashboardResponse whileRedelivering = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric packedDuringRedelivery = whileRedelivering.stage(OrderFulfillmentStatus.PACKED).orElseThrow();
        // Active age must be ~120 min (since REDELIVER), NOT ~1800 min (since original packed_at), so no breach!
        assertThat(packedDuringRedelivery.activeCount()).isEqualTo(1L);
        assertThat(packedDuringRedelivery.breachedCount()).isZero();
        assertThat(packedDuringRedelivery.oldestAgeMinutes()).isBetween(119L, 121L);
        assertThat(whileRedelivering.breaches()).isEmpty();
        // Completed attempt-1 SHIP leg (240 min) is preserved even though shipped_at is currently NULL.
        assertThat(packedDuringRedelivery.completedSampleCount()).isEqualTo(1L);
        assertThat(packedDuringRedelivery.averageDurationMinutes()).isEqualTo(240.0);

        // Ship attempt 2 (1h after redeliver = 60 min) and complete delivery 1h later (60 min).
        LocalDateTime tShipped2 = base.minusHours(1);
        LocalDateTime tCompleted = base;
        data.asStaff(STAFF_WH, () -> {
            staff.perform(fulfillmentId, FulfillmentAction.SHIP, "TRK-SLA-02");
            staff.perform(fulfillmentId, FulfillmentAction.COMPLETE_DELIVERY, null);
        });
        // Update the 2nd SHIPPING history row and fulfillment timestamps.
        jdbc.update("update order_fulfillments set shipped_at = ?, completed_at = ? where fulfillment_id = ?",
                tShipped2, tCompleted, fulfillmentId);
        jdbc.update("update order_fulfillment_status_history set changed_at = ? "
                        + "where fulfillment_id = ? and new_status = 'SHIPPING' and history_id = "
                        + "(select max_id from (select max(history_id) as max_id from order_fulfillment_status_history "
                        + "where fulfillment_id = ? and new_status = 'SHIPPING') t)",
                tShipped2, fulfillmentId, fulfillmentId);
        setHistoryTime(fulfillmentId, "COMPLETED", tCompleted);

        SlaDashboardResponse afterCompleted = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric shipFinal = afterCompleted.stage(OrderFulfillmentStatus.PACKED).orElseThrow();
        StageMetric deliverFinal = afterCompleted.stage(OrderFulfillmentStatus.SHIPPING).orElseThrow();
        assertThat(shipFinal.completedSampleCount()).isEqualTo(2L);
        assertThat(shipFinal.averageDurationMinutes()).isEqualTo(150.0); // (240 + 60) / 2
        assertThat(deliverFinal.completedSampleCount()).isEqualTo(1L);
        assertThat(deliverFinal.averageDurationMinutes()).isEqualTo(60.0);
    }

    @Test
    void failedAndReturningAgesAndDurationsComeFromStatusHistoryAndBreachesSortMostOverdueFirst() {
        // Order 1: COD stuck in SHIPPING for 52h (deliver threshold 48h -> 4h overdue)
        long orderShippingBreach = data.codDelivery(WH_HCM, SERUM, 1);
        long fShipping = data.onlyFulfillment(orderShippingBreach);
        data.asStaff(STAFF_WH, () -> {
            staff.perform(fShipping, FulfillmentAction.PREPARE, null);
            staff.perform(fShipping, FulfillmentAction.PACK, null);
            staff.perform(fShipping, FulfillmentAction.SHIP, "TRK-SLA-52H");
        });
        LocalDateTime base = LocalDateTime.now().withNano(0);
        jdbc.update("update order_fulfillments set assigned_at = ?, prepared_at = ?, packed_at = ?, shipped_at = ? "
                        + "where fulfillment_id = ?",
                base.minusHours(55), base.minusHours(54), base.minusHours(53), base.minusHours(52), fShipping);

        // Order 2: COD stuck in PACKED for 18h (ship threshold 12h -> 6h overdue -> appears BEFORE fShipping!)
        long orderPackedBreach = data.codDelivery(WH_HCM, SHAMPOO, 1);
        long fPacked = data.onlyFulfillment(orderPackedBreach);
        data.asStaff(STAFF_WH, () -> {
            staff.perform(fPacked, FulfillmentAction.PREPARE, null);
            staff.perform(fPacked, FulfillmentAction.PACK, null);
        });
        jdbc.update("update order_fulfillments set assigned_at = ?, prepared_at = ?, packed_at = ? where fulfillment_id = ?",
                base.minusHours(20), base.minusHours(19), base.minusHours(18), fPacked);

        // Order 3: COD in FAILED (history-only) for 10h
        long orderFailed = data.codDelivery(WH_HCM, CHEEK, 1);
        long fFailed = data.onlyFulfillment(orderFailed);
        data.asStaff(STAFF_WH, () -> {
            staff.perform(fFailed, FulfillmentAction.PREPARE, null);
            staff.perform(fFailed, FulfillmentAction.PACK, null);
            staff.perform(fFailed, FulfillmentAction.SHIP, "TRK-SLA-FAIL");
            staff.perform(fFailed, FulfillmentAction.FAIL_DELIVERY, "Khách từ chối nhận");
        });
        LocalDateTime tFailed = base.minusHours(10);
        jdbc.update("update order_fulfillments set assigned_at = ?, prepared_at = ?, packed_at = ?, shipped_at = ? "
                        + "where fulfillment_id = ?",
                base.minusHours(15), base.minusHours(14), base.minusHours(13), base.minusHours(12), fFailed);
        setHistoryTime(fFailed, "FAILED", tFailed);

        SlaDashboardResponse withFailed = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        assertThat(withFailed.breaches()).extracting(BreachItem::fulfillmentId)
                .containsExactly(fPacked, fShipping);
        assertThat(withFailed.breaches().get(0).overdueMinutes()).isBetween(359L, 361L);
        assertThat(withFailed.breaches().get(1).overdueMinutes()).isBetween(239L, 241L);

        StageMetric failedMetric = withFailed.stage(OrderFulfillmentStatus.FAILED).orElseThrow();
        assertThat(failedMetric.activeCount()).isEqualTo(1L);
        assertThat(failedMetric.oldestAgeMinutes()).isBetween(599L, 601L);

        // Transition FAILED -> RETURNING 3h ago (FAILED lasted 7h = 420 min).
        data.asStaff(STAFF_WH, () -> staff.perform(fFailed, FulfillmentAction.START_RTS, "Chuyển hoàn kho"));
        setHistoryTime(fFailed, "RETURNING", base.minusHours(3));

        SlaDashboardResponse withReturning = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric failedAfterRts = withReturning.stage(OrderFulfillmentStatus.FAILED).orElseThrow();
        StageMetric returningMetric = withReturning.stage(OrderFulfillmentStatus.RETURNING).orElseThrow();
        assertThat(failedAfterRts.activeCount()).isZero();
        assertThat(failedAfterRts.completedSampleCount()).isEqualTo(1L);
        assertThat(failedAfterRts.averageDurationMinutes()).isEqualTo(420.0);
        assertThat(returningMetric.activeCount()).isEqualTo(1L);
        assertThat(returningMetric.oldestAgeMinutes()).isBetween(179L, 181L);

        // Complete RTS -> CANCELLED now (RETURNING lasted 3h = 180 min).
        data.asStaff(STAFF_WH, () -> staff.perform(fFailed, FulfillmentAction.COMPLETE_RTS, "SEALED: Nguyên seal"));
        setHistoryTime(fFailed, "CANCELLED", base);

        SlaDashboardResponse afterRtsComplete = data.asStaff(STAFF_WH, () -> slaService.getWarehouseDashboard());
        StageMetric returningDone = afterRtsComplete.stage(OrderFulfillmentStatus.RETURNING).orElseThrow();
        assertThat(returningDone.activeCount()).isZero();
        assertThat(returningDone.completedSampleCount()).isEqualTo(1L);
        assertThat(returningDone.averageDurationMinutes()).isEqualTo(180.0);
    }

    private long placeOnlineDelivery(String sku) {
        data.isolate(sku, WH_HCM, 20);
        long lineId = data.addToCart(ALICE, sku, 1);
        return checkout.placeOrder(ALICE, new PlaceOrderRequest(
                List.of(lineId),
                FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE,
                "Người Nhận",
                "0912345678",
                ADDRESS,
                null,
                null,
                null)).orders().getFirst().orderId();
    }

    private void setHistoryTime(long fulfillmentId, String newStatus, LocalDateTime time) {
        jdbc.update("update order_fulfillment_status_history set changed_at = ? "
                        + "where fulfillment_id = ? and new_status = ?",
                time, fulfillmentId, newStatus);
    }

    private void setHistoryTime(long fulfillmentId, String newStatus, String oldStatus, LocalDateTime time) {
        jdbc.update("update order_fulfillment_status_history set changed_at = ? "
                        + "where fulfillment_id = ? and new_status = ? and old_status = ?",
                time, fulfillmentId, newStatus, oldStatus);
    }
}
