package com.oneshop.service.variant;

import com.oneshop.dto.request.ProductSearchCriteria;
import com.oneshop.dto.response.CatalogItemResponse;
import com.oneshop.dto.response.ProductResponse;
import com.oneshop.dto.response.StoreAvailabilityResponse;
import com.oneshop.dto.response.VariantSummaryResponse;
import com.oneshop.entity.Product;
import com.oneshop.entity.ProductImage;
import com.oneshop.entity.ProductVariantValue;
import com.oneshop.entity.StoreProduct;
import com.oneshop.mapper.ProductMapper;
import com.oneshop.mapper.StoreProductMapper;
import com.oneshop.repository.CatalogSkuRow;
import com.oneshop.repository.ProductImageRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.ProductVariantValueRepository;
import com.oneshop.repository.RandomCardCandidate;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.service.query.Paging;
import com.oneshop.service.search.TextSearch;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Builds the customer-facing catalogue (chain-wide, per-Store, random home-page pick and search suggestions),
 * grouping variants of a product line into one card before paging.
 */
@Service
@Transactional(readOnly = true)
public class ProductCatalogReader {

    private static final int RANDOM_CANDIDATES = 200;

    private static final Comparator<CatalogSkuRow> REPRESENTATIVE_ORDER = Comparator
            .comparing(CatalogSkuRow::inStock).reversed()
            .thenComparing(CatalogSkuRow::price, Comparator.nullsLast(BigDecimal::compareTo))
            .thenComparingLong(CatalogSkuRow::id);

    private static final Comparator<CardPlan> CARD_ORDER = Comparator
            .comparing((CardPlan c) -> TextSearch.normalize(c.title()))
            .thenComparing(CardPlan::title)
            .thenComparingLong(CardPlan::representativeId);

    private final ProductRepository productRepository;
    private final StoreProductRepository storeProductRepository;
    private final ProductImageRepository productImageRepository;
    private final ProductVariantValueRepository variantValueRepository;
    private final ProductMapper productMapper;
    private final StoreProductMapper storeProductMapper;

    public ProductCatalogReader(ProductRepository productRepository,
                                StoreProductRepository storeProductRepository,
                                ProductImageRepository productImageRepository,
                                ProductVariantValueRepository variantValueRepository,
                                ProductMapper productMapper,
                                StoreProductMapper storeProductMapper) {
        this.productRepository = productRepository;
        this.storeProductRepository = storeProductRepository;
        this.productImageRepository = productImageRepository;
        this.variantValueRepository = variantValueRepository;
        this.productMapper = productMapper;
        this.storeProductMapper = storeProductMapper;
    }

    /** Chain-wide catalogue: one card per product line or standalone SKU, grouped before paging. */
    public Page<CatalogItemResponse> chainCatalog(ProductSearchCriteria criteria, Pageable pageable) {
        Paging.validate(pageable);
        ProductSearchCriteria filter = criteria == null ? ProductSearchCriteria.none() : criteria;
        List<CatalogSkuRow> rows = productRepository.findVisibleCatalogRows(filter.categoryId(), filter.brandId());
        List<String> words = TextSearch.words(filter.keyword());
        Page<CardPlan> cardPage = TextSearch.slice(groupAndFilter(rows, words), pageable);
        List<CatalogItemResponse> hydrated = hydrateCards(cardPage.getContent(), null);
        return new PageImpl<>(hydrated, pageable, cardPage.getTotalElements());
    }

    /** Per-Store catalogue: one card per product line or standalone SKU on sale at {@code storeId}. */
    public Page<CatalogItemResponse> storeCatalog(Long storeId, ProductSearchCriteria criteria, Pageable pageable) {
        Paging.validate(pageable);
        if (storeId == null) {
            return Page.empty(pageable);
        }
        ProductSearchCriteria filter = criteria == null ? ProductSearchCriteria.none() : criteria;
        List<CatalogSkuRow> rows = storeProductRepository.findSellableCatalogRowsInStore(
                storeId, filter.categoryId(), filter.brandId());
        List<String> words = TextSearch.words(filter.keyword());
        Page<CardPlan> cardPage = TextSearch.slice(groupAndFilter(rows, words), pageable);
        List<CatalogItemResponse> hydrated = hydrateCards(cardPage.getContent(), storeId);
        return new PageImpl<>(hydrated, pageable, cardPage.getTotalElements());
    }

    /**
     * Random in-stock cards for the home page: at most {@code limit} distinct cards (a product line appears at most
     * once), deterministic for {@code seed}, bounded to {@value #RANDOM_CANDIDATES} candidate cards.
     */
    public List<CatalogItemResponse> randomSellable(Long selectedStoreId, int limit, long seed) {
        if (limit < 1) {
            return List.of();
        }
        Pageable candidatesPage = PageRequest.of(0, RANDOM_CANDIDATES);
        List<RandomCardCandidate> candidates = selectedStoreId != null
                ? storeProductRepository.findInStockCardCandidatesInStore(selectedStoreId, candidatesPage)
                : productRepository.findSellableInStockCardCandidates(candidatesPage);
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<RandomCardCandidate> picked = pick(candidates, limit, seed);
        List<Long> groupIds = picked.stream()
                .map(RandomCardCandidate::groupId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();

        Map<Long, List<CatalogSkuRow>> rowsByGroup = groupIds.isEmpty()
                ? Map.of()
                : (selectedStoreId != null
                        ? storeProductRepository.findSellableCatalogRowsInStoreByGroupIds(selectedStoreId, groupIds)
                        : productRepository.findVisibleCatalogRowsByGroupIds(groupIds))
                        .stream()
                        .collect(Collectors.groupingBy(CatalogSkuRow::groupId));

        List<CardPlan> plans = new ArrayList<>(picked.size());
        for (RandomCardCandidate candidate : picked) {
            if (candidate.groupId() == null) {
                plans.add(new CardPlan(candidate.minProductId(), null, null, null,
                        List.of(), List.of(candidate.minProductId()), true));
            } else {
                List<CatalogSkuRow> allInScope = rowsByGroup.get(candidate.groupId());
                if (allInScope == null || allInScope.isEmpty()) {
                    continue;
                }
                plans.add(toCardPlan(allInScope, allInScope, false));
            }
        }
        return hydrateCards(plans, selectedStoreId);
    }

    /** Suggestions for the client search box: visible SKUs plus visible product line names (once, no duplicates). */
    public List<Map<String, String>> suggest() {
        List<CatalogSkuRow> rows = productRepository.findVisibleCatalogRows(null, null);
        Set<String> skuNames = new HashSet<>();
        Set<String> seenPairs = new HashSet<>();
        List<Map<String, String>> skuEntries = new ArrayList<>(rows.size());
        for (CatalogSkuRow row : rows) {
            skuNames.add(row.name());
            String pairKey = row.sku() + "\u0000" + row.name();
            if (seenPairs.add(pairKey)) {
                skuEntries.add(Map.of("sku", row.sku(), "name", row.name()));
            }
        }

        Set<String> lineNames = new LinkedHashSet<>();
        for (CatalogSkuRow row : rows) {
            if (row.groupId() != null && row.groupName() != null && !row.groupName().isBlank()) {
                if (!skuNames.contains(row.groupName())) {
                    lineNames.add(row.groupName());
                }
            }
        }

        List<Map<String, String>> result = new ArrayList<>(lineNames.size() + skuEntries.size());
        lineNames.stream()
                .sorted(Comparator.comparing(TextSearch::normalize).thenComparing(Comparator.naturalOrder()))
                .forEach(lineName -> result.add(Map.of("sku", "", "name", lineName)));
        result.addAll(skuEntries);
        return result;
    }

    private List<CardPlan> groupAndFilter(List<CatalogSkuRow> rows, List<String> words) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, List<CatalogSkuRow>> byCard = new LinkedHashMap<>();
        for (CatalogSkuRow row : rows) {
            long cardKey = row.groupId() != null ? -row.groupId() : row.id();
            byCard.computeIfAbsent(cardKey, k -> new ArrayList<>()).add(row);
        }

        boolean hasKeyword = !words.isEmpty();
        List<CardPlan> cards = new ArrayList<>(byCard.size());
        for (List<CatalogSkuRow> allInScope : byCard.values()) {
            List<CatalogSkuRow> matched = hasKeyword
                    ? allInScope.stream()
                            .filter(r -> TextSearch.matchesAll(words, r.sku(), r.name(), r.groupName(), r.variantLabel()))
                            .toList()
                    : allInScope;
            if (matched.isEmpty()) {
                continue;
            }
            cards.add(toCardPlan(allInScope, matched, hasKeyword));
        }
        cards.sort(CARD_ORDER);
        return cards;
    }

    private static CardPlan toCardPlan(List<CatalogSkuRow> allInScope, List<CatalogSkuRow> matched, boolean hasKeyword) {
        CatalogSkuRow representative = matched.stream().min(REPRESENTATIVE_ORDER).orElseThrow();
        boolean multiVariant = representative.groupId() != null && allInScope.size() >= 2;
        boolean singleKeywordMatch = hasKeyword && matched.size() == 1;
        String title = (multiVariant && !singleKeywordMatch)
                ? allInScope.get(0).groupName()
                : representative.name();
        // a card titled with one variant must not borrow the stock of its siblings
        List<CatalogSkuRow> offered = singleKeywordMatch ? matched : allInScope;
        boolean anyInStock = offered.stream().anyMatch(CatalogSkuRow::inStock);
        List<Long> allVariantIds = offered.stream().map(CatalogSkuRow::id).toList();
        return new CardPlan(
                representative.id(),
                representative.groupId(),
                multiVariant ? allInScope.get(0).groupName() : null,
                title,
                multiVariant ? allInScope : List.of(),
                allVariantIds,
                anyInStock
        );
    }

    private List<CatalogItemResponse> hydrateCards(List<CardPlan> plans, Long selectedStoreId) {
        if (plans.isEmpty()) {
            return List.of();
        }
        List<Long> repIds = plans.stream().map(CardPlan::representativeId).distinct().toList();
        Map<Long, Product> productsById = productRepository.findVisibleByIdIn(repIds).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));
        Map<Long, String> imageUrls = productImageRepository.findByProductIdInAndPrimaryTrue(repIds).stream()
                .collect(Collectors.toMap(img -> img.getProduct().getId(), ProductImage::getImageUrl, (a, b) -> a));

        List<Long> multiVariantIds = plans.stream()
                .filter(CardPlan::isMultiVariant)
                .flatMap(p -> p.allInScope().stream())
                .map(CatalogSkuRow::id)
                .distinct()
                .toList();
        Map<Long, List<ValueOrderKey>> optionOrders = multiVariantIds.isEmpty()
                ? Map.of()
                : loadOptionOrders(multiVariantIds);

        Map<Long, List<StoreProduct>> sellablesByProduct = Map.of();
        Map<Long, StoreProduct> storeProductsByRepId = Map.of();
        if (selectedStoreId == null) {
            List<Long> allVariantIds = plans.stream()
                    .flatMap(p -> p.allVariantIds().stream())
                    .distinct()
                    .toList();
            if (!allVariantIds.isEmpty()) {
                sellablesByProduct = storeProductRepository.findSellableByProductIds(allVariantIds).stream()
                        .collect(Collectors.groupingBy(sp -> sp.getProduct().getId()));
            }
        } else {
            storeProductsByRepId = storeProductRepository
                    .findSellableByStoreIdAndProductIdIn(selectedStoreId, repIds).stream()
                    .collect(Collectors.toMap(sp -> sp.getProduct().getId(), sp -> sp, (a, b) -> a));
        }

        List<CatalogItemResponse> result = new ArrayList<>(plans.size());
        for (CardPlan plan : plans) {
            Product rep = productsById.get(plan.representativeId());
            if (rep == null) {
                continue;
            }
            ProductResponse productResponse = productMapper.toResponse(rep, imageUrls.get(rep.getId()));
            VariantSummaryResponse variants = plan.isMultiVariant()
                    ? buildVariantSummary(plan, optionOrders)
                    : null;
            String title = plan.title() != null ? plan.title() : rep.getName();

            if (selectedStoreId == null) {
                List<StoreAvailabilityResponse> stores = buildChainStores(
                        plan.allVariantIds(), plan.representativeId(), sellablesByProduct);
                result.add(new CatalogItemResponse(productResponse, null, stores, variants, title));
            } else {
                StoreProduct repSp = storeProductsByRepId.get(plan.representativeId());
                if (repSp == null) {
                    continue;
                }
                StoreAvailabilityResponse base = storeProductMapper.toAvailability(repSp);
                StoreAvailabilityResponse atStore = new StoreAvailabilityResponse(
                        base.storeProductId(), base.storeId(), base.storeName(), base.price(), plan.anyInStock());
                result.add(new CatalogItemResponse(productResponse, atStore, List.of(), variants, title));
            }
        }
        return result;
    }

    private Map<Long, List<ValueOrderKey>> loadOptionOrders(List<Long> productIds) {
        Map<Long, List<ValueOrderKey>> result = new HashMap<>();
        for (ProductVariantValue pv : variantValueRepository.findByProductIds(productIds)) {
            result.computeIfAbsent(pv.getProduct().getId(), id -> new ArrayList<>())
                    .add(new ValueOrderKey(pv.getValue().getSortOrder(), pv.getValue().getId()));
        }
        return result;
    }

    private static VariantSummaryResponse buildVariantSummary(CardPlan plan,
                                                              Map<Long, List<ValueOrderKey>> optionOrders) {
        List<CatalogSkuRow> sorted = new ArrayList<>(plan.allInScope());
        sorted.sort((a, b) -> {
            List<ValueOrderKey> ka = optionOrders.getOrDefault(a.id(), List.of());
            List<ValueOrderKey> kb = optionOrders.getOrDefault(b.id(), List.of());
            int len = Math.min(ka.size(), kb.size());
            for (int i = 0; i < len; i++) {
                int cmp = ka.get(i).compareTo(kb.get(i));
                if (cmp != 0) {
                    return cmp;
                }
            }
            int lenCmp = Integer.compare(ka.size(), kb.size());
            return lenCmp != 0 ? lenCmp : Long.compare(a.id(), b.id());
        });

        BigDecimal minPrice = sorted.stream().map(CatalogSkuRow::price)
                .filter(Objects::nonNull).min(BigDecimal::compareTo).orElse(null);
        BigDecimal maxPrice = sorted.stream().map(CatalogSkuRow::price)
                .filter(Objects::nonNull).max(BigDecimal::compareTo).orElse(null);
        List<String> labels = sorted.stream()
                .map(r -> r.variantLabel() != null && !r.variantLabel().isBlank() ? r.variantLabel() : r.name())
                .toList();
        return new VariantSummaryResponse(plan.groupId(), plan.groupName(), sorted.size(), minPrice, maxPrice, labels);
    }

    private List<StoreAvailabilityResponse> buildChainStores(List<Long> allVariantIds,
                                                             Long representativeId,
                                                             Map<Long, List<StoreProduct>> sellablesByProduct) {
        List<StoreProduct> allRows = new ArrayList<>();
        for (Long variantId : allVariantIds) {
            List<StoreProduct> rows = sellablesByProduct.get(variantId);
            if (rows != null) {
                allRows.addAll(rows);
            }
        }
        if (allRows.isEmpty()) {
            return List.of();
        }
        allRows.sort(Comparator.comparing((StoreProduct sp) -> sp.getStore().getName())
                .thenComparingLong(sp -> sp.getStore().getId())
                .thenComparingLong(StoreProduct::getId));

        Map<Long, List<StoreProduct>> byStore = new LinkedHashMap<>();
        for (StoreProduct sp : allRows) {
            byStore.computeIfAbsent(sp.getStore().getId(), id -> new ArrayList<>()).add(sp);
        }

        List<StoreAvailabilityResponse> result = new ArrayList<>(byStore.size());
        for (List<StoreProduct> storeRows : byStore.values()) {
            boolean anyInStock = storeRows.stream().anyMatch(sp -> (sp.getQuantity() - sp.getReservedQuantity()) > 0);
            StoreProduct chosen = storeRows.stream()
                    .filter(sp -> sp.getProduct().getId().equals(representativeId))
                    .findFirst()
                    .orElseGet(() -> storeRows.stream()
                            .filter(sp -> (sp.getQuantity() - sp.getReservedQuantity()) > 0)
                            .findFirst()
                            .orElse(storeRows.get(0)));
            StoreAvailabilityResponse mapped = storeProductMapper.toAvailability(chosen);
            result.add(new StoreAvailabilityResponse(
                    mapped.storeProductId(), mapped.storeId(), mapped.storeName(), mapped.price(), anyInStock));
        }
        return result;
    }

    /** Shuffles a copy of the candidates with the seed and keeps the first {@code limit}: each card at most once. */
    private static List<RandomCardCandidate> pick(List<RandomCardCandidate> candidates, int limit, long seed) {
        List<RandomCardCandidate> shuffled = new ArrayList<>(new LinkedHashSet<>(candidates));
        Collections.shuffle(shuffled, new Random(seed));
        return shuffled.size() <= limit ? shuffled : List.copyOf(shuffled.subList(0, limit));
    }

    private record CardPlan(
            Long representativeId,
            Long groupId,
            String groupName,
            String title,
            List<CatalogSkuRow> allInScope,
            List<Long> allVariantIds,
            boolean anyInStock
    ) {
        boolean isMultiVariant() {
            return groupId != null && allInScope.size() >= 2;
        }
    }

    private record ValueOrderKey(int sortOrder, long valueId) implements Comparable<ValueOrderKey> {
        @Override
        public int compareTo(ValueOrderKey other) {
            int cmp = Integer.compare(this.sortOrder, other.sortOrder);
            return cmp != 0 ? cmp : Long.compare(this.valueId, other.valueId);
        }
    }
}
