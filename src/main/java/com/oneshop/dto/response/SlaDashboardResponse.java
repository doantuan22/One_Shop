package com.oneshop.dto.response;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.PaymentMethod;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Operational SLA snapshot across fulfillment stages: active counts, oldest item age,
 * SLA breach list, and average completed stage durations.
 */
public record SlaDashboardResponse(
        LocalDateTime generatedAt,
        boolean storeScoped,
        List<Long> storeIds,
        Thresholds thresholds,
        long totalActiveCount,
        long totalBreachCount,
        List<StageMetric> stages,
        List<BreachItem> breaches
) {
    /** Looks up metrics for a specific fulfillment status, if present. */
    public Optional<StageMetric> stage(OrderFulfillmentStatus status) {
        if (status == null || stages == null) {
            return Optional.empty();
        }
        return stages.stream().filter(s -> s.status() == status).findFirst();
    }

    /** Configured SLA thresholds in hours for prepare, pack, ship, and deliver. */
    public record Thresholds(
            int prepareHours,
            int packHours,
            int shipHours,
            int deliverHours
    ) {}

    /**
     * Aggregated SLA metrics for one fulfillment stage.
     *
     * @param status                 fulfillment status represented by this stage
     * @param stageKey               canonical stage label (PREPARE, PACK, SHIP, DELIVER, READY_FOR_PICKUP, FAILED, RETURNING)
     * @param thresholdHours         SLA threshold in hours, or {@code null} when the stage has no SLA threshold
     * @param activeCount            workable fulfillments currently in this stage
     * @param breachedCount          active fulfillments exceeding {@code thresholdHours} (0 when no threshold)
     * @param oldestAgeMinutes       age in minutes of the oldest active fulfillment in this stage, or {@code null} when empty
     * @param averageDurationMinutes average completed duration in minutes for this stage, or {@code null} when no completed samples exist
     * @param completedSampleCount   number of completed stage transitions contributing to {@code averageDurationMinutes}
     */
    public record StageMetric(
            OrderFulfillmentStatus status,
            String stageKey,
            Integer thresholdHours,
            long activeCount,
            long breachedCount,
            Long oldestAgeMinutes,
            Double averageDurationMinutes,
            long completedSampleCount
    ) {}

    /** One active fulfillment currently exceeding its stage SLA threshold. */
    public record BreachItem(
            Long fulfillmentId,
            Long orderId,
            Long storeId,
            String storeCode,
            String storeName,
            FulfillmentType fulfillmentType,
            PaymentMethod paymentMethod,
            OrderFulfillmentStatus status,
            String stageKey,
            LocalDateTime stageEnteredAt,
            long ageMinutes,
            int thresholdHours,
            long overdueMinutes,
            int deliveryAttempts,
            String trackingCode
    ) {}
}
