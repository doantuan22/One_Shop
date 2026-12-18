package com.oneshop.service.sla;

import com.oneshop.config.SlaProperties;
import com.oneshop.dto.response.SlaDashboardResponse;
import com.oneshop.dto.response.SlaDashboardResponse.BreachItem;
import com.oneshop.dto.response.SlaDashboardResponse.StageMetric;
import com.oneshop.dto.response.SlaDashboardResponse.Thresholds;
import com.oneshop.dto.response.StoreResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.StoreType;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.SlaMetricsRepository;
import com.oneshop.repository.SlaMetricsRepository.FulfillmentHistoryRow;
import com.oneshop.repository.SlaMetricsRepository.FulfillmentTimingRow;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.StaffStoreScopeService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes fulfillment SLA dashboard metrics (stage counts, oldest active age, breach list,
 * and average completed stage durations).
 *
 * <p>Handles three domain subtleties:
 * <ul>
 *   <li>ONLINE fulfillments receive {@code assigned_at} at checkout before payment; their PREPARE clock
 *       starts at order confirmation / payment time rather than {@code assigned_at}, and unpaid
 *       {@code PENDING_PAYMENT} fulfillments are excluded from active SLA queues.</li>
 *   <li>Redelivery ({@code FAILED -> PACKED}) clears {@code shipped_at} without overwriting {@code packed_at};
 *       active {@code PACKED} age after redelivery and multi-attempt {@code PACKED -> SHIPPING} handovers
 *       are derived from {@code order_fulfillment_status_history}.</li>
 *   <li>{@code FAILED} and {@code RETURNING} have no dedicated timestamp columns on {@code order_fulfillments},
 *       so their entry and exit times are read from {@code order_fulfillment_status_history}.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class SlaDashboardService {

    private static final List<OrderFulfillmentStatus> TRACKED_STAGES = List.of(
            OrderFulfillmentStatus.CONFIRMED,
            OrderFulfillmentStatus.PREPARING,
            OrderFulfillmentStatus.PACKED,
            OrderFulfillmentStatus.SHIPPING,
            OrderFulfillmentStatus.READY_FOR_PICKUP,
            OrderFulfillmentStatus.FAILED,
            OrderFulfillmentStatus.RETURNING
    );

    private final SlaMetricsRepository metrics;
    private final SlaProperties properties;
    private final StaffStoreScopeService scope;
    private final StoreRepository stores;
    private final Clock clock;

    public SlaDashboardService(SlaMetricsRepository metrics,
                               SlaProperties properties,
                               StaffStoreScopeService scope,
                               StoreRepository stores,
                               Clock clock) {
        this.metrics = metrics;
        this.properties = properties;
        this.scope = scope;
        this.stores = stores;
        this.clock = clock;
    }

    /** Chain-wide SLA metrics across all stores for Admin. */
    @PreAuthorize("hasRole('ADMIN')")
    public SlaDashboardResponse getChainDashboard() {
        return getChainDashboard(null);
    }

    /** Chain-wide (when {@code storeId == null}) or single-store SLA metrics for Admin. */
    @PreAuthorize("hasRole('ADMIN')")
    public SlaDashboardResponse getChainDashboard(Long storeId) {
        if (storeId == null) {
            return buildDashboard(false, List.of(), metrics.findTimingRows(), metrics.findHistoryRows());
        }
        if (!stores.existsById(storeId)) {
            throw new ResourceNotFoundException("Không tìm thấy chi nhánh.");
        }
        List<Long> storeIds = List.of(storeId);
        return buildDashboard(true, storeIds,
                metrics.findTimingRowsByStoreIds(storeIds),
                metrics.findHistoryRowsByStoreIds(storeIds));
    }

    /** Store-scoped SLA metrics for authenticated Warehouse Manager / Staff via {@link StaffStoreScopeService}. */
    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF')")
    public SlaDashboardResponse getWarehouseDashboard() {
        List<StoreResponse> assigned = scope.getAssignedStores();
        boolean allWarehouse = assigned.stream().allMatch(s -> s.storeType() == StoreType.WAREHOUSE);
        if (!allWarehouse) {
            throw new AccessDeniedException("Chỉ nhân sự kho tổng được xem SLA kho.");
        }
        List<Long> storeIds = assigned.stream().map(StoreResponse::id).toList();
        return buildDashboard(true, storeIds,
                metrics.findTimingRowsByStoreIds(storeIds),
                metrics.findHistoryRowsByStoreIds(storeIds));
    }

    private SlaDashboardResponse buildDashboard(boolean storeScoped,
                                                List<Long> storeIds,
                                                List<FulfillmentTimingRow> rows,
                                                List<FulfillmentHistoryRow> historyRows) {
        LocalDateTime now = LocalDateTime.now(clock);
        Thresholds thresholds = new Thresholds(
                properties.getPrepareHours(),
                properties.getPackHours(),
                properties.getShipHours(),
                properties.getDeliverHours());

        Map<Long, List<FulfillmentHistoryRow>> historyByFulfillment = new HashMap<>();
        for (FulfillmentHistoryRow h : historyRows) {
            historyByFulfillment.computeIfAbsent(h.getFulfillmentId(), k -> new ArrayList<>()).add(h);
        }

        Map<OrderFulfillmentStatus, StageAccumulator> accumulators = new EnumMap<>(OrderFulfillmentStatus.class);
        for (OrderFulfillmentStatus stage : TRACKED_STAGES) {
            accumulators.put(stage, new StageAccumulator());
        }

        List<BreachItem> breaches = new ArrayList<>();
        long totalActiveCount = 0;

        for (FulfillmentTimingRow row : rows) {
            List<FulfillmentHistoryRow> history = historyByFulfillment.getOrDefault(row.getFulfillmentId(), List.of());
            recordCompletedDurations(row, history, accumulators);

            if (!isWorkableActive(row)) {
                continue;
            }
            OrderFulfillmentStatus status = row.getStatus();
            StageAccumulator acc = accumulators.get(status);
            if (acc == null) {
                continue;
            }
            LocalDateTime enteredAt = resolveActiveStageEnteredAt(row, history);
            if (enteredAt == null) {
                continue;
            }
            long ageMinutes = Math.max(0L, Duration.between(enteredAt, now).toMinutes());
            acc.recordActive(ageMinutes);
            totalActiveCount++;

            Integer thresholdHours = thresholdHoursFor(status);
            if (thresholdHours != null && now.isAfter(enteredAt.plusHours(thresholdHours))) {
                LocalDateTime deadline = enteredAt.plusHours(thresholdHours);
                long overdueMinutes = Math.max(1L, Duration.between(deadline, now).toMinutes());
                acc.recordBreach();
                breaches.add(new BreachItem(
                        row.getFulfillmentId(),
                        row.getOrderId(),
                        row.getStoreId(),
                        row.getStoreCode(),
                        row.getStoreName(),
                        row.getFulfillmentType(),
                        row.getPaymentMethod(),
                        status,
                        stageKeyFor(status),
                        enteredAt,
                        ageMinutes,
                        thresholdHours,
                        overdueMinutes,
                        row.getDeliveryAttempts(),
                        row.getTrackingCode()
                ));
            }
        }

        breaches.sort(Comparator.comparingLong(BreachItem::overdueMinutes).reversed()
                .thenComparing(Comparator.comparingLong(BreachItem::ageMinutes).reversed())
                .thenComparing(BreachItem::fulfillmentId));

        List<StageMetric> stageMetrics = TRACKED_STAGES.stream()
                .map(status -> {
                    StageAccumulator acc = accumulators.get(status);
                    return new StageMetric(
                            status,
                            stageKeyFor(status),
                            thresholdHoursFor(status),
                            acc.activeCount,
                            acc.breachedCount,
                            acc.activeCount == 0 ? null : acc.oldestAgeMinutes,
                            acc.averageDurationMinutes(),
                            acc.completedSampleCount
                    );
                })
                .toList();

        return new SlaDashboardResponse(
                now,
                storeScoped,
                List.copyOf(storeIds),
                thresholds,
                totalActiveCount,
                breaches.size(),
                stageMetrics,
                List.copyOf(breaches)
        );
    }

    private static boolean isWorkableActive(FulfillmentTimingRow row) {
        OrderFulfillmentStatus status = row.getStatus();
        if (status == null || status == OrderFulfillmentStatus.COMPLETED || status == OrderFulfillmentStatus.CANCELLED) {
            return false;
        }
        OrderStatus orderStatus = row.getOrderStatus();
        if (orderStatus == OrderStatus.PENDING_PAYMENT || orderStatus == OrderStatus.CANCELLED) {
            return false;
        }
        return row.getPaymentMethod() != PaymentMethod.ONLINE
                || row.getPaymentStatus() == OrderPaymentStatus.PAID;
    }

    private static LocalDateTime resolveActiveStageEnteredAt(FulfillmentTimingRow row,
                                                             List<FulfillmentHistoryRow> history) {
        return switch (row.getStatus()) {
            case CONFIRMED -> resolveConfirmedStart(row);
            case PREPARING -> firstNonNull(
                    row.getPreparedAt(),
                    latestHistoryTime(history, OrderFulfillmentStatus.PREPARING),
                    row.getAssignedAt());
            case PACKED -> {
                FulfillmentHistoryRow latestPacked = latestHistory(history, OrderFulfillmentStatus.PACKED);
                if (latestPacked != null && latestPacked.getOldStatus() == OrderFulfillmentStatus.FAILED) {
                    yield latestPacked.getChangedAt();
                }
                yield firstNonNull(
                        row.getPackedAt(),
                        latestPacked == null ? null : latestPacked.getChangedAt(),
                        row.getAssignedAt());
            }
            case SHIPPING -> firstNonNull(
                    row.getShippedAt(),
                    latestHistoryTime(history, OrderFulfillmentStatus.SHIPPING),
                    row.getAssignedAt());
            case READY_FOR_PICKUP -> {
                FulfillmentHistoryRow latestReady = latestHistory(history, OrderFulfillmentStatus.READY_FOR_PICKUP);
                if (latestReady != null && latestReady.getOldStatus() == OrderFulfillmentStatus.FAILED) {
                    yield latestReady.getChangedAt();
                }
                yield firstNonNull(
                        row.getReadyAt(),
                        latestReady == null ? null : latestReady.getChangedAt(),
                        row.getAssignedAt());
            }
            case FAILED -> firstNonNull(
                    latestHistoryTime(history, OrderFulfillmentStatus.FAILED),
                    row.getUpdatedAt(),
                    row.getAssignedAt());
            case RETURNING -> firstNonNull(
                    latestHistoryTime(history, OrderFulfillmentStatus.RETURNING),
                    row.getUpdatedAt(),
                    row.getAssignedAt());
            case COMPLETED, CANCELLED -> null;
        };
    }

    private static LocalDateTime resolveConfirmedStart(FulfillmentTimingRow row) {
        if (row.getPaymentMethod() == PaymentMethod.ONLINE) {
            return firstNonNull(row.getOrderConfirmedAt(), row.getOrderPaidAt(), row.getAssignedAt());
        }
        return row.getAssignedAt();
    }

    private static void recordCompletedDurations(FulfillmentTimingRow row,
                                                 List<FulfillmentHistoryRow> history,
                                                 Map<OrderFulfillmentStatus, StageAccumulator> accumulators) {
        // 1. CONFIRMED -> PREPARING (PREPARE)
        LocalDateTime prepareEnd = firstNonNull(
                row.getPreparedAt(),
                firstHistoryTime(history, OrderFulfillmentStatus.PREPARING));
        if (prepareEnd != null) {
            LocalDateTime prepareStart = resolveConfirmedStart(row);
            if (prepareStart != null) {
                accumulators.get(OrderFulfillmentStatus.CONFIRMED).recordDuration(prepareStart, prepareEnd);
            }
        }

        // 2. PREPARING -> PACKED | READY_FOR_PICKUP (PACK)
        LocalDateTime packStart = prepareEnd;
        LocalDateTime packEnd = firstNonNull(
                row.getPackedAt(),
                row.getReadyAt(),
                firstHistoryTime(history, OrderFulfillmentStatus.PACKED),
                firstHistoryTime(history, OrderFulfillmentStatus.READY_FOR_PICKUP));
        if (packStart != null && packEnd != null) {
            accumulators.get(OrderFulfillmentStatus.PREPARING).recordDuration(packStart, packEnd);
        }

        // 3. PACKED -> SHIPPING (SHIP), preserving history legs when redelivery cleared shipped_at
        recordShipDurations(row, history, accumulators.get(OrderFulfillmentStatus.PACKED));

        // 4. SHIPPING -> COMPLETED (DELIVER) for DELIVERY fulfillments
        if (row.getFulfillmentType() == FulfillmentType.DELIVERY) {
            LocalDateTime deliverEnd = firstNonNull(
                    row.getCompletedAt(),
                    latestHistoryTime(history, OrderFulfillmentStatus.COMPLETED));
            if (deliverEnd != null) {
                LocalDateTime deliverStart = firstNonNull(
                        row.getShippedAt(),
                        lastHistoryTimeBefore(history, OrderFulfillmentStatus.SHIPPING, OrderFulfillmentStatus.COMPLETED));
                if (deliverStart != null) {
                    accumulators.get(OrderFulfillmentStatus.SHIPPING).recordDuration(deliverStart, deliverEnd);
                }
            }
        }

        // 5. READY_FOR_PICKUP -> COMPLETED (STORE_PICKUP)
        if (row.getFulfillmentType() == FulfillmentType.STORE_PICKUP) {
            LocalDateTime pickupEnd = firstNonNull(
                    row.getPickedUpAt(),
                    row.getCompletedAt(),
                    latestHistoryTime(history, OrderFulfillmentStatus.COMPLETED));
            if (pickupEnd != null) {
                LocalDateTime pickupStart = firstNonNull(
                        row.getReadyAt(),
                        latestHistoryTime(history, OrderFulfillmentStatus.READY_FOR_PICKUP));
                if (pickupStart != null) {
                    accumulators.get(OrderFulfillmentStatus.READY_FOR_PICKUP).recordDuration(pickupStart, pickupEnd);
                }
            }
        }

        // 6 & 7. FAILED and RETURNING durations from status history
        recordHistoryStageExits(history, OrderFulfillmentStatus.FAILED, accumulators.get(OrderFulfillmentStatus.FAILED));
        recordHistoryStageExits(history, OrderFulfillmentStatus.RETURNING, accumulators.get(OrderFulfillmentStatus.RETURNING));
    }

    private static void recordShipDurations(FulfillmentTimingRow row,
                                            List<FulfillmentHistoryRow> history,
                                            StageAccumulator shipAcc) {
        if (row.getFulfillmentType() != FulfillmentType.DELIVERY) {
            return;
        }
        int packedCount = 0;
        int shippingCount = 0;
        boolean hasRedelivery = false;
        for (FulfillmentHistoryRow h : history) {
            if (h.getNewStatus() == OrderFulfillmentStatus.PACKED) {
                packedCount++;
                if (h.getOldStatus() == OrderFulfillmentStatus.FAILED) {
                    hasRedelivery = true;
                }
            } else if (h.getNewStatus() == OrderFulfillmentStatus.SHIPPING) {
                shippingCount++;
            }
        }
        if (!hasRedelivery && packedCount <= 1 && shippingCount <= 1 && row.getShippedAt() != null) {
            LocalDateTime start = firstNonNull(row.getPackedAt(), firstHistoryTime(history, OrderFulfillmentStatus.PACKED));
            if (start != null) {
                shipAcc.recordDuration(start, row.getShippedAt());
            }
            return;
        }
        LocalDateTime pendingPackedAt = null;
        for (FulfillmentHistoryRow h : history) {
            if (h.getNewStatus() == OrderFulfillmentStatus.PACKED) {
                pendingPackedAt = h.getChangedAt();
            } else if (h.getNewStatus() == OrderFulfillmentStatus.SHIPPING && pendingPackedAt != null) {
                shipAcc.recordDuration(pendingPackedAt, h.getChangedAt());
                pendingPackedAt = null;
            }
        }
    }

    private static void recordHistoryStageExits(List<FulfillmentHistoryRow> history,
                                                OrderFulfillmentStatus targetStage,
                                                StageAccumulator acc) {
        LocalDateTime enteredAt = null;
        for (FulfillmentHistoryRow h : history) {
            if (h.getNewStatus() == targetStage && h.getOldStatus() != targetStage) {
                enteredAt = h.getChangedAt();
            } else if (enteredAt != null && h.getOldStatus() == targetStage && h.getNewStatus() != targetStage) {
                acc.recordDuration(enteredAt, h.getChangedAt());
                enteredAt = null;
            }
        }
    }

    private Integer thresholdHoursFor(OrderFulfillmentStatus status) {
        return switch (status) {
            case CONFIRMED -> properties.getPrepareHours();
            case PREPARING -> properties.getPackHours();
            case PACKED -> properties.getShipHours();
            case SHIPPING -> properties.getDeliverHours();
            default -> null;
        };
    }

    private static String stageKeyFor(OrderFulfillmentStatus status) {
        return switch (status) {
            case CONFIRMED -> "PREPARE";
            case PREPARING -> "PACK";
            case PACKED -> "SHIP";
            case SHIPPING -> "DELIVER";
            case READY_FOR_PICKUP -> "READY_FOR_PICKUP";
            case FAILED -> "FAILED";
            case RETURNING -> "RETURNING";
            default -> status.name();
        };
    }

    private static LocalDateTime firstHistoryTime(List<FulfillmentHistoryRow> history, OrderFulfillmentStatus status) {
        for (FulfillmentHistoryRow h : history) {
            if (h.getNewStatus() == status) {
                return h.getChangedAt();
            }
        }
        return null;
    }

    private static FulfillmentHistoryRow latestHistory(List<FulfillmentHistoryRow> history, OrderFulfillmentStatus status) {
        for (int i = history.size() - 1; i >= 0; i--) {
            FulfillmentHistoryRow h = history.get(i);
            if (h.getNewStatus() == status) {
                return h;
            }
        }
        return null;
    }

    private static LocalDateTime latestHistoryTime(List<FulfillmentHistoryRow> history, OrderFulfillmentStatus status) {
        FulfillmentHistoryRow row = latestHistory(history, status);
        return row == null ? null : row.getChangedAt();
    }

    private static LocalDateTime lastHistoryTimeBefore(List<FulfillmentHistoryRow> history,
                                                       OrderFulfillmentStatus stage,
                                                       OrderFulfillmentStatus endStage) {
        LocalDateTime candidate = null;
        for (FulfillmentHistoryRow h : history) {
            if (h.getNewStatus() == stage) {
                candidate = h.getChangedAt();
            } else if (h.getNewStatus() == endStage && candidate != null) {
                return candidate;
            }
        }
        return candidate;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static final class StageAccumulator {
        private long activeCount;
        private long breachedCount;
        private long oldestAgeMinutes;
        private long completedSampleCount;
        private long totalCompletedSeconds;

        void recordActive(long ageMinutes) {
            if (activeCount == 0 || ageMinutes > oldestAgeMinutes) {
                oldestAgeMinutes = ageMinutes;
            }
            activeCount++;
        }

        void recordBreach() {
            breachedCount++;
        }

        void recordDuration(LocalDateTime start, LocalDateTime end) {
            long seconds = Math.max(0L, Duration.between(start, end).getSeconds());
            totalCompletedSeconds += seconds;
            completedSampleCount++;
        }

        Double averageDurationMinutes() {
            if (completedSampleCount == 0) {
                return null;
            }
            double avgMinutes = (totalCompletedSeconds / 60.0) / completedSampleCount;
            return Math.round(avgMinutes * 100.0) / 100.0;
        }
    }
}
