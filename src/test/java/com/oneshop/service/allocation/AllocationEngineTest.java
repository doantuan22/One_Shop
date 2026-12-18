package com.oneshop.service.allocation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure unit tests of the single-source allocation rules (GĐ 2): one order must come from ONE source only
 * (one central warehouse for DELIVERY, or the chosen branch for STORE_PICKUP). No cross-store split,
 * deterministic tie-break (largest available stock across demanded SKUs, then smallest storeId).
 */
class AllocationEngineTest {

    private static final long A = 10L;
    private static final long B = 20L;
    private static final long C = 30L;

    private static long spId = 1000;

    private static StockOffer offer(long store, long product, int available) {
        return new StockOffer(spId++, store, product, available);
    }

    private static StockOffer rankedOffer(long store, long product, int available, int rank) {
        return new StockOffer(spId++, store, product, available, rank);
    }

    private static AllocationDemand want(long product, int quantity) {
        return new AllocationDemand(product, quantity);
    }

    private static Map<Long, Map<Long, Integer>> byStore(AllocationResult result) {
        return result.stores().stream().collect(Collectors.toMap(StoreAllocation::storeId,
                s -> s.lines().stream().collect(Collectors.toMap(AllocatedLine::productId, AllocatedLine::quantity))));
    }

    @Test
    @DisplayName("One Store/Warehouse with the whole cart is chosen: one Fulfillment")
    void oneSourceSuppliesTheWholeCart() {
        AllocationResult result = AllocationEngine.allocate(List.of(want(A, 2), want(B, 1), want(C, 3)), List.of(
                offer(1, A, 10), offer(1, B, 5), offer(1, C, 6),
                offer(2, A, 8), offer(2, B, 0), offer(2, C, 10)));

        assertThat(result.success()).isTrue();
        assertThat(result.singleStore()).isTrue();
        assertThat(result.fulfillmentCount()).isEqualTo(1);
        assertThat(byStore(result)).containsOnlyKeys(1L);
        assertThat(byStore(result).get(1L)).containsEntry(A, 2).containsEntry(B, 1).containsEntry(C, 3);
        assertThat(result.shortages()).isEmpty();
    }

    @Test
    @DisplayName("Equal candidates: more total available stock wins, then lower storeId, regardless of offer order")
    void tieBreakIsDeterministic() {
        List<AllocationDemand> demand = List.of(want(A, 1), want(B, 1));
        AllocationResult moreStock = AllocationEngine.allocate(demand, List.of(
                offer(2, A, 5), offer(2, B, 2),
                offer(1, A, 9), offer(1, B, 1)));
        assertThat(byStore(moreStock)).containsOnlyKeys(1L); // total 10 > 7

        List<StockOffer> offers = new ArrayList<>(List.of(
                offer(3, A, 7), offer(3, B, 3),
                offer(2, A, 7), offer(2, B, 3),
                offer(4, A, 7), offer(4, B, 3)));
        AllocationResult forward = AllocationEngine.allocate(demand, offers);
        Collections.reverse(offers);
        AllocationResult reversed = AllocationEngine.allocate(demand, offers);
        assertThat(byStore(forward)).containsOnlyKeys(2L);
        assertThat(reversed.signature()).isEqualTo(forward.signature());
    }

    @Test
    @DisplayName("Region rank beats stock size; equal-rank sources keep the largest-stock tie-break")
    void regionRankDecidesBeforeStock() {
        List<AllocationDemand> demand = List.of(want(A, 1));
        AllocationResult result = AllocationEngine.allocate(demand, List.of(
                rankedOffer(1, A, 100, 2), rankedOffer(2, A, 5, 0), rankedOffer(3, A, 80, 1)));

        assertThat(byStore(result)).containsOnlyKeys(2L);
        assertThat(result.singleStore()).isTrue();
    }

    @Test
    @DisplayName("Two Stores holding different SKUs are NOT split: whole cart fails OUT_OF_STOCK with shortages")
    void splitAcrossStoresByDifferentSkusIsRejected() {
        AllocationResult result = AllocationEngine.allocate(List.of(want(A, 2), want(B, 1), want(C, 3)), List.of(
                offer(1, A, 2), offer(1, B, 1),
                offer(2, C, 3)));

        assertThat(result.success()).isFalse();
        assertThat(result.failure()).isEqualTo(AllocationFailure.OUT_OF_STOCK);
        assertThat(result.stores()).isEmpty();
        // Store 1 covers 2 full lines (3 units) vs Store 2 covers 1 line -> shortages reported against Store 1 (missing C)
        assertThat(result.unfulfilledProductIds()).containsExactly(C);
        assertThat(result.shortages()).containsExactly(new AllocationShortage(C, 3, 0));
    }

    @Test
    @DisplayName("Same SKU split across sources is NOT allowed even when combined stock suffices")
    void sameSkuCannotSplitAcrossSources() {
        AllocationResult result = AllocationEngine.allocate(List.of(want(A, 5)),
                List.of(offer(1, A, 3), offer(2, A, 2)));

        assertThat(result.success()).isFalse();
        assertThat(result.failure()).isEqualTo(AllocationFailure.OUT_OF_STOCK);
        assertThat(result.stores()).isEmpty();
        assertThat(result.unfulfilledProductIds()).containsExactly(A);
        // Store 1 has 3 vs 5 requested (closest candidate)
        assertThat(result.shortages()).containsExactly(new AllocationShortage(A, 5, 3));
    }

    @Test
    @DisplayName("Multiple missing SKUs report accurate requested vs available shortages against best candidate")
    void multipleShortagesReportedClearly() {
        AllocationResult result = AllocationEngine.allocate(List.of(want(A, 5), want(B, 4), want(C, 2)),
                List.of(offer(1, A, 5), offer(1, B, 1), offer(2, A, 2)));

        assertThat(result.success()).isFalse();
        assertThat(result.failure()).isEqualTo(AllocationFailure.OUT_OF_STOCK);
        assertThat(result.unfulfilledProductIds()).containsExactly(B, C);
        assertThat(result.shortages()).containsExactly(
                new AllocationShortage(B, 4, 1),
                new AllocationShortage(C, 2, 0));
    }

    @Test
    @DisplayName("Reserved stock is excluded: available below requested fails with shortage")
    void onlyAvailableQuantityCounts() {
        AllocationResult result = AllocationEngine.allocate(List.of(want(A, 2)), List.of(offer(1, A, 1)));
        assertThat(result.success()).isFalse();
        assertThat(result.failure()).isEqualTo(AllocationFailure.OUT_OF_STOCK);
        assertThat(result.unfulfilledProductIds()).containsExactly(A);
        assertThat(result.shortages()).containsExactly(new AllocationShortage(A, 2, 1));
    }

    @Test
    @DisplayName("Invariants hold for 300 generated carts: single source only, success iff one source covers all")
    void invariantsOnGeneratedData() {
        Random random = new Random(20261013L);
        for (int round = 0; round < 300; round++) {
            List<StockOffer> offers = new ArrayList<>();
            for (long store = 1; store <= 5; store++) {
                for (long product = 1; product <= 4; product++) {
                    if (random.nextInt(3) > 0) {
                        offers.add(offer(store, product, random.nextInt(6)));
                    }
                }
            }
            List<AllocationDemand> demand = new ArrayList<>();
            for (long product = 1; product <= 4; product++) {
                if (random.nextBoolean()) {
                    demand.add(want(product, 1 + random.nextInt(6)));
                }
            }
            if (demand.isEmpty()) {
                continue;
            }
            AllocationResult result = AllocationEngine.allocate(demand, offers);
            boolean feasibleSingleSource = false;
            for (long store = 1; store <= 5; store++) {
                long sId = store;
                boolean covers = demand.stream().allMatch(d -> offers.stream()
                        .filter(o -> o.storeId() == sId && o.productId().equals(d.productId()))
                        .mapToInt(StockOffer::available).sum() >= d.quantity());
                if (covers) {
                    feasibleSingleSource = true;
                    break;
                }
            }
            assertThat(result.success()).as("round %d single-source feasible=%s", round, feasibleSingleSource)
                    .isEqualTo(feasibleSingleSource);
            if (!result.success()) {
                assertThat(result.stores()).isEmpty();
                continue;
            }
            assertThat(result.singleStore()).isTrue();
            StoreAllocation chosen = result.stores().getFirst();
            Map<Long, StockOffer> byId = offers.stream().collect(Collectors.toMap(StockOffer::storeProductId, o -> o));
            for (AllocationDemand d : demand) {
                int qty = chosen.lines().stream().filter(l -> l.productId().equals(d.productId()))
                        .mapToInt(AllocatedLine::quantity).sum();
                assertThat(qty).isEqualTo(d.quantity());
            }
            for (AllocatedLine line : chosen.lines()) {
                StockOffer source = byId.get(line.storeProductId());
                assertThat(source.storeId()).isEqualTo(chosen.storeId());
                assertThat(line.quantity()).isBetween(1, source.available());
            }
            List<StockOffer> reversed = new ArrayList<>(offers);
            Collections.reverse(reversed);
            assertThat(AllocationEngine.allocate(demand, reversed).signature()).isEqualTo(result.signature());
        }
    }

    @Test
    @DisplayName("Pickup: the chosen Store alone must hold the whole cart")
    void pickupNeedsTheChosenStoreToHoldEverything() {
        List<StockOffer> offers = List.of(offer(1, A, 5), offer(1, B, 5), offer(2, A, 5), offer(2, B, 0), offer(3, B, 9));

        AllocationResult ok = AllocationEngine.allocateAtStore(1L, List.of(want(A, 1), want(B, 1)), offers);
        assertThat(ok.success()).isTrue();
        assertThat(ok.singleStore()).isTrue();

        AllocationResult shortAtStore = AllocationEngine.allocateAtStore(2L, List.of(want(A, 1), want(B, 1)), offers);
        assertThat(shortAtStore.success()).isFalse();
        assertThat(shortAtStore.failure()).isEqualTo(AllocationFailure.INSUFFICIENT_AT_PICKUP_STORE);
        assertThat(shortAtStore.unfulfilledProductIds()).containsExactly(B);
        assertThat(shortAtStore.shortages()).containsExactly(new AllocationShortage(B, 1, 0));
    }

    @Test
    @DisplayName("No demand and no eligible Store are distinct failures")
    void emptyInputs() {
        assertThat(AllocationEngine.allocate(List.of(), List.of(offer(1, A, 1))).failure())
                .isEqualTo(AllocationFailure.NO_DEMAND);
        assertThat(AllocationEngine.allocate(List.of(want(A, 1)), List.of()).failure())
                .isEqualTo(AllocationFailure.NO_ELIGIBLE_STORE);
        assertThat(AllocationEngine.allocateAtStore(99L, List.of(want(A, 1)), List.of(offer(1, A, 5))).failure())
                .isEqualTo(AllocationFailure.NO_ELIGIBLE_STORE);
    }
}
