package com.oneshop.service.allocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure, deterministic single-source allocation (GĐ 2). One order is always fulfilled from ONE source
 * (one central warehouse for DELIVERY, or the customer-chosen retail branch for STORE_PICKUP); carts are
 * never split across stores or SKUs.
 *
 * <p>Sources may carry a region rank (0 = destination region, larger = farther). Among sources covering the whole
 * cart the lowest rank wins, then the largest total available stock across the demanded SKUs, then smallest storeId.
 */
public final class AllocationEngine {

    private AllocationEngine() {
    }

    /** Picks a single eligible source that holds all demanded SKUs in full, or fails with shortages. */
    public static AllocationResult allocate(Collection<AllocationDemand> demands, Collection<StockOffer> offers) {
        Map<Long, Integer> wanted = merge(demands);
        if (wanted.isEmpty()) {
            return AllocationResult.failure(AllocationFailure.NO_DEMAND, List.of());
        }
        Map<Long, Map<Long, StockOffer>> byStore = byStore(offers);
        if (byStore.isEmpty()) {
            return AllocationResult.failure(AllocationFailure.NO_ELIGIBLE_STORE, List.copyOf(wanted.keySet()));
        }

        Long best = null;
        int bestRank = Integer.MAX_VALUE;
        long bestTotal = -1;
        for (Map.Entry<Long, Map<Long, StockOffer>> store : byStore.entrySet()) {
            if (coversAll(store.getValue(), wanted)) {
                int rank = regionRank(store.getValue());
                long total = totalAvailable(store.getValue(), wanted.keySet());
                if (rank < bestRank || (rank == bestRank && total > bestTotal)) {
                    best = store.getKey();
                    bestRank = rank;
                    bestTotal = total;
                }
            }
        }
        if (best != null) {
            return AllocationResult.success(List.of(allocation(best, byStore.get(best), wanted)));
        }

        // No single source covers the full cart: pick the closest eligible candidate to explain shortages accurately.
        Map<Long, StockOffer> closest = bestPartialCandidate(byStore, wanted);
        List<Long> missing = new ArrayList<>();
        List<AllocationShortage> shortages = new ArrayList<>();
        for (Map.Entry<Long, Integer> line : wanted.entrySet()) {
            StockOffer offer = closest.get(line.getKey());
            int available = offer == null ? 0 : Math.max(0, offer.available());
            if (available < line.getValue()) {
                missing.add(line.getKey());
                shortages.add(new AllocationShortage(line.getKey(), line.getValue(), available));
            }
        }
        return AllocationResult.failure(AllocationFailure.OUT_OF_STOCK, missing, shortages);
    }

    /** Store Pickup: the chosen retail Store alone must supply the whole cart. */
    public static AllocationResult allocateAtStore(Long storeId, Collection<AllocationDemand> demands,
                                                   Collection<StockOffer> offers) {
        Map<Long, Integer> wanted = merge(demands);
        if (wanted.isEmpty()) {
            return AllocationResult.failure(AllocationFailure.NO_DEMAND, List.of());
        }
        Map<Long, StockOffer> offersOfStore = byStore(offers).get(storeId);
        if (offersOfStore == null) {
            return AllocationResult.failure(AllocationFailure.NO_ELIGIBLE_STORE, List.copyOf(wanted.keySet()));
        }
        List<Long> shortProducts = new ArrayList<>();
        List<AllocationShortage> shortages = new ArrayList<>();
        for (Map.Entry<Long, Integer> line : wanted.entrySet()) {
            StockOffer offer = offersOfStore.get(line.getKey());
            int available = offer == null ? 0 : Math.max(0, offer.available());
            if (available < line.getValue()) {
                shortProducts.add(line.getKey());
                shortages.add(new AllocationShortage(line.getKey(), line.getValue(), available));
            }
        }
        if (!shortProducts.isEmpty()) {
            return AllocationResult.failure(AllocationFailure.INSUFFICIENT_AT_PICKUP_STORE, shortProducts, shortages);
        }
        return AllocationResult.success(List.of(allocation(storeId, offersOfStore, wanted)));
    }

    // ------------------------------------------------------------------ helpers

    private static Map<Long, Integer> merge(Collection<AllocationDemand> demands) {
        Map<Long, Integer> wanted = new TreeMap<>();
        for (AllocationDemand demand : demands) {
            if (demand != null && demand.productId() != null && demand.quantity() > 0) {
                wanted.merge(demand.productId(), demand.quantity(), Integer::sum);
            }
        }
        return wanted;
    }

    /** Store id (ascending) -> product id -> offer (keeps 0-available rows of an eligible store for shortage reporting). */
    private static Map<Long, Map<Long, StockOffer>> byStore(Collection<StockOffer> offers) {
        Map<Long, Map<Long, StockOffer>> byStore = new TreeMap<>();
        for (StockOffer offer : offers) {
            if (offer != null && offer.available() >= 0) {
                byStore.computeIfAbsent(offer.storeId(), id -> new LinkedHashMap<>()).put(offer.productId(), offer);
            }
        }
        return byStore;
    }

    private static boolean coversAll(Map<Long, StockOffer> offersOfStore, Map<Long, Integer> wanted) {
        for (Map.Entry<Long, Integer> line : wanted.entrySet()) {
            StockOffer offer = offersOfStore.get(line.getKey());
            if (offer == null || offer.available() < line.getValue()) {
                return false;
            }
        }
        return true;
    }

    private static Map<Long, StockOffer> bestPartialCandidate(Map<Long, Map<Long, StockOffer>> byStore,
                                                              Map<Long, Integer> wanted) {
        Map<Long, StockOffer> best = Map.of();
        int bestRank = Integer.MAX_VALUE;
        int bestFull = -1;
        long bestCovered = -1;
        long bestTotal = -1;
        for (Map<Long, StockOffer> offersOfStore : byStore.values()) {
            int full = 0;
            long covered = 0;
            long total = 0;
            for (Map.Entry<Long, Integer> line : wanted.entrySet()) {
                StockOffer offer = offersOfStore.get(line.getKey());
                int available = offer == null ? 0 : Math.max(0, offer.available());
                total += available;
                if (available >= line.getValue()) {
                    full++;
                    covered += line.getValue();
                } else {
                    covered += available;
                }
            }
            int rank = regionRank(offersOfStore);
            if (rank < bestRank
                    || (rank == bestRank && full > bestFull)
                    || (rank == bestRank && full == bestFull && covered > bestCovered)
                    || (rank == bestRank && full == bestFull && covered == bestCovered && total > bestTotal)) {
                best = offersOfStore;
                bestRank = rank;
                bestFull = full;
                bestCovered = covered;
                bestTotal = total;
            }
        }
        return best;
    }

    /** All offers of one Store share its region rank; the minimum keeps the value well-defined if they do not. */
    private static int regionRank(Map<Long, StockOffer> offersOfStore) {
        return offersOfStore.values().stream().mapToInt(StockOffer::regionRank).min().orElse(Integer.MAX_VALUE);
    }

    private static long totalAvailable(Map<Long, StockOffer> offersOfStore, Collection<Long> productIds) {
        long total = 0;
        for (Long productId : productIds) {
            StockOffer offer = offersOfStore.get(productId);
            if (offer != null && offer.available() > 0) {
                total += offer.available();
            }
        }
        return total;
    }

    private static StoreAllocation allocation(Long storeId, Map<Long, StockOffer> offersOfStore,
                                              Map<Long, Integer> quantities) {
        List<AllocatedLine> lines = new ArrayList<>();
        for (Map.Entry<Long, Integer> line : new TreeMap<>(quantities).entrySet()) {
            lines.add(new AllocatedLine(line.getKey(), line.getValue(), offersOfStore.get(line.getKey()).storeProductId()));
        }
        return new StoreAllocation(storeId, lines);
    }
}
