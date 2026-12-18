package com.oneshop.service.impl;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreType;
import com.oneshop.entity.VisibilityStatus;
import com.oneshop.repository.CheckoutOfferRow;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.service.StoreAllocationService;
import com.oneshop.service.allocation.AddressCatalogue;
import com.oneshop.service.allocation.AllocationDemand;
import com.oneshop.service.allocation.AllocationEngine;
import com.oneshop.service.allocation.AllocationFailure;
import com.oneshop.service.allocation.AllocationResult;
import com.oneshop.service.allocation.DeliveryServiceAreaPolicy;
import com.oneshop.service.allocation.LockedAllocation;
import com.oneshop.service.allocation.StockOffer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

@Service
public class StoreAllocationServiceImpl implements StoreAllocationService {

    private final StoreProductRepository storeProductRepository;
    private final DeliveryServiceAreaPolicy areaPolicy;
    private final AddressCatalogue addressCatalogue;

    public StoreAllocationServiceImpl(StoreProductRepository storeProductRepository,
                                      DeliveryServiceAreaPolicy areaPolicy, AddressCatalogue addressCatalogue) {
        this.storeProductRepository = storeProductRepository;
        this.areaPolicy = areaPolicy;
        this.addressCatalogue = addressCatalogue;
    }

    @Override
    @Transactional(readOnly = true)
    public AllocationResult preview(Collection<AllocationDemand> demands, FulfillmentType type, Long pickupStoreId,
                                    String shippingAddress) {
        return preview(demands, type, pickupStoreId, shippingAddress, null);
    }

    @Override
    @Transactional(readOnly = true)
    public AllocationResult preview(Collection<AllocationDemand> demands, FulfillmentType type, Long pickupStoreId,
                                    String shippingAddress, String provinceCode) {
        List<Long> productIds = productIds(demands);
        if (productIds.isEmpty()) {
            return AllocationResult.failure(AllocationFailure.NO_DEMAND, List.of());
        }
        List<StoreProduct> candidates = storeProductRepository.findCheckoutCandidatesByProductIds(productIds);
        return allocateFromEntities(demands, candidates, type, pickupStoreId, shippingAddress,
                destinationRegion(type, shippingAddress, provinceCode));
    }

    private String destinationRegion(FulfillmentType type, String address, String provinceCode) {
        if (type == FulfillmentType.STORE_PICKUP) return null;
        return provinceCode == null ? addressCatalogue.regionFromAddress(address) : addressCatalogue.region(provinceCode);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Store> pickupStoresCovering(Collection<AllocationDemand> demands) {
        List<Long> productIds = productIds(demands);
        if (productIds.isEmpty()) {
            return List.of();
        }
        List<StoreProduct> candidates = storeProductRepository.findCheckoutCandidatesByProductIds(productIds);
        Map<Long, Store> stores = new LinkedHashMap<>();
        candidates.forEach(sp -> stores.putIfAbsent(sp.getStore().getId(), sp.getStore()));
        return stores.values().stream()
                .filter(store -> store.isRetailStore() && store.isPickupEnabled())
                .sorted(Comparator.comparing(Store::getName).thenComparing(Store::getId))
                .filter(store -> allocateFromEntities(
                        demands, candidates, FulfillmentType.STORE_PICKUP, store.getId(), null, null).success())
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public AllocationResult previewExpress(Collection<AllocationDemand> demands, String provinceCode) {
        List<Long> ids = productIds(demands);
        if (ids.isEmpty()) return AllocationResult.failure(AllocationFailure.NO_DEMAND, List.of());
        var offers = storeProductRepository.findCheckoutOfferRowsByProductIds(ids).stream()
                .filter(row -> servesExpress(row.storeType(), row.deliveryEnabled(), row.expressDeliveryEnabled(),
                        row.provinceCity(), provinceCode))
                .map(row -> new StockOffer(row.storeProductId(), row.storeId(), row.productId(), row.availableQuantity()))
                .toList();
        return AllocationEngine.allocate(demands, offers);
    }

    private boolean servesExpress(StoreType type, boolean delivery, boolean express, String city, String provinceCode) {
        return areaPolicy.isDecided() && type == StoreType.RETAIL_STORE && delivery && express
                && addressCatalogue.matches(provinceCode, city);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedAllocation allocateExpressForUpdate(Collection<AllocationDemand> demands, String provinceCode) {
        AllocationResult initial = previewExpress(demands, provinceCode);
        return lockAndRecheck(initial, productIds(demands), sellable -> {
            var offers = sellable.stream().filter(sp -> {
                Store store = sp.getStore();
                return servesExpress(store.getStoreType(), store.isDeliveryEnabled(), store.isExpressDeliveryEnabled(),
                        store.getProvinceCity(), provinceCode);
            }).map(sp -> new StockOffer(sp.getId(), sp.getStore().getId(), sp.getProduct().getId(),
                    sp.getAvailableQuantity())).toList();
            return AllocationEngine.allocate(demands, offers);
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedAllocation allocateForUpdate(Collection<AllocationDemand> demands, FulfillmentType type,
                                              Long pickupStoreId, String shippingAddress) {
        return allocateForUpdate(demands, type, pickupStoreId, shippingAddress, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedAllocation allocateForUpdate(Collection<AllocationDemand> demands, FulfillmentType type,
                                              Long pickupStoreId, String shippingAddress, String provinceCode) {
        List<Long> productIds = productIds(demands);
        if (productIds.isEmpty()) {
            return new LockedAllocation(AllocationResult.failure(AllocationFailure.NO_DEMAND, List.of()), Map.of());
        }
        // Step 1: pick ONE source using scalar projection only (no entities cached before lock).
        List<CheckoutOfferRow> rows = storeProductRepository.findCheckoutOfferRowsByProductIds(productIds);
        String destinationRegion = destinationRegion(type, shippingAddress, provinceCode);
        AllocationResult initial = allocateFromRows(demands, rows, type, pickupStoreId, shippingAddress,
                destinationRegion);
        return lockAndRecheck(initial, productIds, sellable ->
                allocateFromEntities(demands, sellable, type, pickupStoreId, shippingAddress, destinationRegion));
    }

    private LockedAllocation lockAndRecheck(AllocationResult initial, List<Long> productIds,
                                             Function<List<StoreProduct>, AllocationResult> recheck) {
        if (!initial.success()) {
            return new LockedAllocation(initial, Map.of());
        }
        // Step 2: lock ONLY the chosen store's store_products in ascending id order, then re-verify under lock.
        Long chosenStoreId = initial.stores().getFirst().storeId();
        Map<Long, StoreProduct> locked = new LinkedHashMap<>();
        for (StoreProduct storeProduct : storeProductRepository.findByStoreIdAndProductIdInForUpdate(chosenStoreId, productIds)) {
            locked.put(storeProduct.getId(), storeProduct);
        }
        List<StoreProduct> stillSellable = locked.values().stream()
                .filter(sp -> sp.isActive()
                        && sp.getStore().isActive()
                        && sp.getProduct().getStatus() == ProductStatus.ACTIVE
                        && sp.getProduct().getCategory().getStatus() == VisibilityStatus.ACTIVE
                        && sp.getProduct().getBrand().getStatus() == VisibilityStatus.ACTIVE)
                .toList();
        return new LockedAllocation(recheck.apply(stillSellable), locked);
    }

    private AllocationResult allocateFromRows(Collection<AllocationDemand> demands, List<CheckoutOfferRow> rows,
                                              FulfillmentType type, Long pickupStoreId, String shippingAddress,
                                              String destinationRegion) {
        List<StockOffer> offers = rows.stream()
                .filter(row -> servesFulfillment(row.storeType(), row.deliveryEnabled(), row.pickupEnabled(),
                        true, type, shippingAddress))
                .map(row -> new StockOffer(row.storeProductId(), row.storeId(), row.productId(),
                        row.availableQuantity(), regionRank(row.shippingRegion(), destinationRegion, type)))
                .toList();
        return runAllocation(demands, offers, type, pickupStoreId);
    }

    private AllocationResult allocateFromEntities(Collection<AllocationDemand> demands, List<StoreProduct> candidates,
                                                  FulfillmentType type, Long pickupStoreId, String shippingAddress,
                                                  String destinationRegion) {
        List<StockOffer> offers = candidates.stream()
                .filter(sp -> servesFulfillment(sp.getStore().getStoreType(), sp.getStore().isDeliveryEnabled(),
                        sp.getStore().isPickupEnabled(), sp.getStore().isActive(), type, shippingAddress))
                .map(sp -> new StockOffer(sp.getId(), sp.getStore().getId(), sp.getProduct().getId(),
                        sp.getAvailableQuantity(),
                        regionRank(sp.getStore().getShippingRegion(), destinationRegion, type)))
                .toList();
        return runAllocation(demands, offers, type, pickupStoreId);
    }

    /**
     * DELIVERY prefers the warehouse in the destination region, then walks SOUTH &lt;-&gt; CENTRAL &lt;-&gt; NORTH.
     * Pickup has no region preference; a warehouse without a known region is the last resort.
     */
    private static int regionRank(String storeRegion, String destinationRegion, FulfillmentType type) {
        if (type == FulfillmentType.STORE_PICKUP) return 0;
        List<String> order = List.of("SOUTH", "CENTRAL", "NORTH");
        if (storeRegion == null || destinationRegion == null) return order.size();
        int destination = order.indexOf(destinationRegion);
        int source = order.indexOf(storeRegion);
        if (destination < 0) return 0;
        return source < 0 ? order.size() : Math.abs(source - destination);
    }

    private static AllocationResult runAllocation(Collection<AllocationDemand> demands, List<StockOffer> offers,
                                                  FulfillmentType type, Long pickupStoreId) {
        if (type == FulfillmentType.STORE_PICKUP) {
            if (pickupStoreId == null) {
                return AllocationResult.failure(AllocationFailure.NO_ELIGIBLE_STORE, List.of());
            }
            return AllocationEngine.allocateAtStore(pickupStoreId, demands, offers);
        }
        return AllocationEngine.allocate(demands, offers);
    }

    private boolean servesFulfillment(StoreType storeType, boolean deliveryEnabled, boolean pickupEnabled,
                                      boolean active, FulfillmentType type, String shippingAddress) {
        if (type == FulfillmentType.STORE_PICKUP) {
            return active && storeType == StoreType.RETAIL_STORE && pickupEnabled;
        }
        return areaPolicy.canServe(active, storeType, deliveryEnabled, shippingAddress);
    }

    private static List<Long> productIds(Collection<AllocationDemand> demands) {
        return demands.stream().filter(Objects::nonNull).map(AllocationDemand::productId).filter(Objects::nonNull)
                .distinct().sorted().toList();
    }
}
