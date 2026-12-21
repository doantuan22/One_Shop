package com.oneshop;

import com.oneshop.dto.request.ProductSearchCriteria;
import com.oneshop.dto.response.CatalogItemResponse;
import com.oneshop.dto.response.StoreAvailabilityResponse;
import com.oneshop.dto.response.VariantSummaryResponse;
import com.oneshop.service.ProductService;
import com.oneshop.service.StoreProductService;
import com.oneshop.service.variant.ProductCatalogReader;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Database integration tests for grouped product-line catalogue behaviour (chain, store, random pick, brand counts,
 * suggest and constant query count) against real MySQL via {@link ProductGroupFixtures}.
 */
@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("test")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class CatalogVariantDatabaseIntegrationTest {

    private static final long ROSY_7 = 20L, ORIGINAL = 21L, ALOE = 22L, ROSY = 24L;
    private static final long MATTE_15 = 16L, MATTE_20 = 17L, MATTE_65 = 18L;

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StoreProductService storeProductService;

    @Autowired
    private ProductService productService;

    @Autowired
    private ProductCatalogReader catalogReader;

    private long lipGroupId;
    private long lipBrandId;
    private long lipCategoryId;
    private long thuDucId;
    private long goVapId;
    private long quan7Id;

    @BeforeEach
    void setUpLine() {
        jdbc.update("update products set status = 'ACTIVE' where product_id in (?, ?, ?, ?)", ROSY_7, ORIGINAL, ALOE, ROSY);
        jdbc.update("update products set price = 65000 where product_id = ?", ROSY_7);
        jdbc.update("update products set price = 75000 where product_id = ?", ORIGINAL);
        jdbc.update("update products set price = 85000 where product_id = ?", ALOE);
        jdbc.update("update products set price = 95000 where product_id = ?", ROSY);
        jdbc.update("update store_products set status = 'ACTIVE', quantity = 10, reserved_quantity = 0 where product_id in (?, ?, ?, ?)",
                ROSY_7, ORIGINAL, ALOE, ROSY);

        Map<Long, List<String>> variants = new LinkedHashMap<>();
        variants.put(ORIGINAL, List.of("Original", "4.8g"));
        variants.put(ALOE, List.of("Aloe Vera", "4.8g"));
        variants.put(ROSY, List.of("Rosy Lips", "4.8g"));
        variants.put(ROSY_7, List.of("Rosy Lips", "7g"));
        lipGroupId = ProductGroupFixtures.group(jdbc, "Vaseline Hasaki Dòng Dưỡng", List.of("Loại", "Dung tích"), variants);

        lipBrandId = jdbc.queryForObject("select brand_id from products where product_id = ?", Long.class, ORIGINAL);
        lipCategoryId = jdbc.queryForObject("select category_id from products where product_id = ?", Long.class, ORIGINAL);
        thuDucId = jdbc.queryForObject("select store_id from stores where code = 'OS-THUDUC'", Long.class);
        goVapId = jdbc.queryForObject("select store_id from stores where code = 'OS-GOVAP'", Long.class);
        quan7Id = jdbc.queryForObject("select store_id from stores where code = 'OS-QUAN7'", Long.class);
    }

    @Test
    void groupingReducesPagingTotalsAndKeepsPageSize() {
        long standaloneVisibleCount = jdbc.queryForObject("""
                select count(*) from products p
                join categories c on c.category_id = p.category_id
                join brands b on b.brand_id = p.brand_id
                where p.status = 'ACTIVE' and c.status = 'ACTIVE' and b.status = 'ACTIVE'""", Long.class);

        // 4 SKUs merged into 1 card => total cards = total visible SKUs - 3
        Page<CatalogItemResponse> page0 = storeProductService.getChainCatalog(
                ProductSearchCriteria.none(), PageRequest.of(0, 4));
        Page<CatalogItemResponse> page1 = storeProductService.getChainCatalog(
                ProductSearchCriteria.none(), PageRequest.of(1, 4));

        assertThat(page0.getTotalElements()).isEqualTo(standaloneVisibleCount - 3);
        assertThat(page0.getContent()).hasSize(4);
        assertThat(page1.getContent()).hasSize(4);

        List<CatalogItemResponse> allCards = storeProductService.getChainCatalog(
                ProductSearchCriteria.none(), PageRequest.of(0, 100)).getContent();
        assertThat(allCards).filteredOn(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId))
                .hasSize(1)
                .first()
                .satisfies(card -> {
                    assertThat(card.title()).isEqualTo("Vaseline Hasaki Dòng Dưỡng");
                    assertThat(card.variants().count()).isEqualTo(4);
                    assertThat(card.variants().minPrice()).isEqualByComparingTo("65000");
                    assertThat(card.variants().maxPrice()).isEqualByComparingTo("95000");
                    assertThat(card.variants().priceVaries()).isTrue();
                    // option order puts Original -> Aloe Vera -> Rosy Lips 4.8g -> Rosy Lips 7g even though ROSY_7 has lowest id
                    assertThat(card.variants().labels()).containsExactly(
                            "Original / 4.8g", "Aloe Vera / 4.8g", "Rosy Lips / 4.8g", "Rosy Lips / 7g");
                    assertThat(card.variants().summaryLine()).isEqualTo(
                            "4 phân loại: Original / 4.8g, Aloe Vera / 4.8g, Rosy Lips / 4.8g +1");
                });
    }

    @Test
    void brandAndCategoryFiltersWorkWithGroupedLines() {
        Page<CatalogItemResponse> byBrand = storeProductService.getChainCatalog(
                new ProductSearchCriteria(null, null, lipBrandId), PageRequest.of(0, 20));
        assertThat(byBrand.getContent())
                .filteredOn(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId))
                .hasSize(1);

        Page<CatalogItemResponse> byCategoryAndBrand = storeProductService.getChainCatalog(
                new ProductSearchCriteria(null, lipCategoryId, lipBrandId), PageRequest.of(0, 20));
        assertThat(byCategoryAndBrand.getContent())
                .filteredOn(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId))
                .hasSize(1);

        Long otherBrandId = jdbc.queryForObject(
                "select brand_id from brands where status = 'ACTIVE' and brand_id <> ? limit 1", Long.class, lipBrandId);
        Page<CatalogItemResponse> wrongBrand = storeProductService.getChainCatalog(
                new ProductSearchCriteria(null, null, otherBrandId), PageRequest.of(0, 50));
        assertThat(wrongBrand.getContent())
                .noneMatch(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId));
    }

    @Test
    void keywordMatchesWholeLineOrSingleShadeAndIsAccentInsensitive() {
        // Whole line keyword (matches group name across all 4 variants) -> line title
        Page<CatalogItemResponse> wholeLine = storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("hasaki dong duong"), PageRequest.of(0, 20));
        assertThat(wholeLine.getContent()).hasSize(1);
        CatalogItemResponse lineCard = wholeLine.getContent().get(0);
        assertThat(lineCard.title()).isEqualTo("Vaseline Hasaki Dòng Dưỡng");
        assertThat(lineCard.variants()).isNotNull();
        assertThat(lineCard.variants().count()).isEqualTo(4);

        // Single shade keyword -> representative is ALOE, title is ALOE's own product name, variants summary still covers all 4
        Page<CatalogItemResponse> singleShade = storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("aloe vera"), PageRequest.of(0, 20));
        assertThat(singleShade.getContent()).hasSize(1);
        CatalogItemResponse shadeCard = singleShade.getContent().get(0);
        assertThat(shadeCard.product().id()).isEqualTo(ALOE);
        assertThat(shadeCard.title()).isEqualTo(shadeCard.product().name());
        assertThat(shadeCard.variants()).isNotNull();
        assertThat(shadeCard.variants().count()).isEqualTo(4);

        // the card of one shade shows its own price and stock, not those of its siblings
        assertThat(shadeCard.variants().priceVaries()).isTrue();
        assertThat(shadeCard.showsPriceRange()).isFalse();
        assertThat(lineCard.showsPriceRange()).isTrue();
        assertThat(com.oneshop.dto.response.ProductCardResponse.from(shadeCard).price()).isEqualByComparingTo("85000");
        jdbc.update("update store_products set quantity = 0, reserved_quantity = 0 where product_id = ?", ALOE);
        entityManager.clear();
        assertThat(storeProductService.getChainCatalog(ProductSearchCriteria.ofKeyword("aloe vera"), PageRequest.of(0, 20))
                .getContent().get(0).stores()).noneMatch(StoreAvailabilityResponse::inStock);

        // Accent-insensitive search (Vietnamese without diacritics: "son duong moi" + "dong duong")
        Page<CatalogItemResponse> unaccented = storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("son duong moi dong duong"), PageRequest.of(0, 20));
        assertThat(unaccented.getContent()).hasSize(1);
        assertThat(unaccented.getContent().get(0).title()).isEqualTo("Vaseline Hasaki Dòng Dưỡng");
    }

    @Test
    void representativePrefersInStockThenLowestPriceThenLowestId() {
        // Make cheapest (ROSY_7=65k, ORIGINAL=75k) out of stock; ALOE=85k and ROSY=95k stay in stock -> picks ALOE
        jdbc.update("update store_products set quantity = 0, reserved_quantity = 0 where product_id in (?, ?)",
                ROSY_7, ORIGINAL);
        CatalogItemResponse card = findLineCard(storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20)));
        assertThat(card.product().id()).isEqualTo(ALOE);

        // Make ALOE and ROSY equal price -> picks lower id (ALOE=22 < ROSY=24)
        jdbc.update("update products set price = 85000 where product_id = ?", ROSY);
        card = findLineCard(storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20)));
        assertThat(card.product().id()).isEqualTo(ALOE);

        // Make all out of stock -> picks lowest price (ROSY_7=65k)
        jdbc.update("update store_products set quantity = 0, reserved_quantity = 0 where product_id in (?, ?)",
                ALOE, ROSY);
        card = findLineCard(storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20)));
        assertThat(card.product().id()).isEqualTo(ROSY_7);
    }

    @Test
    void hiddenAndInactiveVariantsUpdateSummaryOrCollapseToStandalone() {
        // Hide ROSY_7 and ROSY -> 2 visible variants left (ORIGINAL=75k, ALOE=85k)
        jdbc.update("update products set status = 'HIDDEN' where product_id = ?", ROSY_7);
        jdbc.update("update products set status = 'INACTIVE' where product_id = ?", ROSY);

        CatalogItemResponse twoLeft = findLineCard(storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20)));
        assertThat(twoLeft.title()).isEqualTo("Vaseline Hasaki Dòng Dưỡng");
        assertThat(twoLeft.variants()).isNotNull();
        assertThat(twoLeft.variants().count()).isEqualTo(2);
        assertThat(twoLeft.variants().minPrice()).isEqualByComparingTo("75000");
        assertThat(twoLeft.variants().maxPrice()).isEqualByComparingTo("85000");
        assertThat(twoLeft.variants().labels()).containsExactly("Original / 4.8g", "Aloe Vera / 4.8g");

        // Hide ORIGINAL -> only 1 visible variant left (ALOE) => variants is null, title is ALOE's own product name
        jdbc.update("update products set status = 'HIDDEN' where product_id = ?", ORIGINAL);
        Page<CatalogItemResponse> oneLeftPage = storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20));
        assertThat(oneLeftPage.getContent()).hasSize(1);
        CatalogItemResponse oneLeft = oneLeftPage.getContent().get(0);
        assertThat(oneLeft.product().id()).isEqualTo(ALOE);
        assertThat(oneLeft.variants()).isNull();
        assertThat(oneLeft.title()).isEqualTo(oneLeft.product().name());

        // Hide ALOE -> line disappears completely
        jdbc.update("update products set status = 'HIDDEN' where product_id = ?", ALOE);
        assertThat(storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20))).isEmpty();
    }

    @Test
    void storeScopeGroupsOnlySellableVariantsAtStoreAndSupportsAccentInsensitiveSearch() {
        // Put ORIGINAL (out of stock) and ALOE (in stock) on sale at Thủ Đức; deactivate ROSY and ROSY_7 there
        jdbc.update("update store_products set status = 'INACTIVE', quantity = 0, reserved_quantity = 0 where store_id = ? and product_id in (?, ?, ?, ?)",
                thuDucId, ROSY_7, ORIGINAL, ALOE, ROSY);
        upsertStoreProduct(thuDucId, ORIGINAL, 0, "ACTIVE");
        upsertStoreProduct(thuDucId, ALOE, 5, "ACTIVE");

        Long originalSpId = jdbc.queryForObject(
                "select store_product_id from store_products where store_id = ? and product_id = ?",
                Long.class, thuDucId, ORIGINAL);
        Long aloeSpId = jdbc.queryForObject(
                "select store_product_id from store_products where store_id = ? and product_id = ?",
                Long.class, thuDucId, ALOE);

        // Whole line at Thủ Đức: 2 sellable variants, representative is ALOE (in stock)
        Page<CatalogItemResponse> storePage = storeProductService.getStoreCatalog(
                thuDucId, ProductSearchCriteria.ofKeyword("duong moi dong duong"), PageRequest.of(0, 20));
        assertThat(storePage.getContent()).hasSize(1);
        CatalogItemResponse card = storePage.getContent().get(0);
        assertThat(card.title()).isEqualTo("Vaseline Hasaki Dòng Dưỡng");
        assertThat(card.product().id()).isEqualTo(ALOE);
        assertThat(card.stores()).isEmpty();
        assertThat(card.variants()).isNotNull();
        assertThat(card.variants().count()).isEqualTo(2);
        assertThat(card.variants().labels()).containsExactly("Original / 4.8g", "Aloe Vera / 4.8g");
        assertThat(card.atSelectedStore().storeProductId()).isEqualTo(aloeSpId);
        assertThat(card.atSelectedStore().inStock()).isTrue();

        // Single-variant keyword matching only ORIGINAL (out of stock): keeps ORIGINAL's storeProductId,
        // and does not claim the stock of ALOE: the card is titled with ORIGINAL
        Page<CatalogItemResponse> singleMatch = storeProductService.getStoreCatalog(
                thuDucId, ProductSearchCriteria.ofKeyword("hasaki original"), PageRequest.of(0, 20));
        assertThat(singleMatch.getContent()).hasSize(1);
        CatalogItemResponse origCard = singleMatch.getContent().get(0);
        assertThat(origCard.product().id()).isEqualTo(ORIGINAL);
        assertThat(origCard.title()).isEqualTo(origCard.product().name());
        assertThat(origCard.atSelectedStore().storeProductId()).isEqualTo(originalSpId);
        assertThat(origCard.atSelectedStore().inStock()).isFalse();
    }

    @Test
    void chainStoresUnionAggregatesAvailabilityAcrossVisibleVariants() {
        jdbc.update("update store_products set status = 'INACTIVE', quantity = 0, reserved_quantity = 0 where product_id in (?, ?, ?, ?)",
                ROSY_7, ORIGINAL, ALOE, ROSY);
        // Thủ Đức: ORIGINAL out of stock, ALOE in stock => union inStock = true
        upsertStoreProduct(thuDucId, ORIGINAL, 0, "ACTIVE");
        upsertStoreProduct(thuDucId, ALOE, 3, "ACTIVE");
        // Gò Vấp: ROSY in stock only => union inStock = true
        upsertStoreProduct(goVapId, ROSY, 2, "ACTIVE");
        // Quận 7: ORIGINAL out of stock only => union inStock = false
        upsertStoreProduct(quan7Id, ORIGINAL, 0, "ACTIVE");

        CatalogItemResponse card = findLineCard(storeProductService.getChainCatalog(
                ProductSearchCriteria.ofKeyword("Vaseline Hasaki Dòng Dưỡng"), PageRequest.of(0, 20)));

        Map<Long, StoreAvailabilityResponse> byStore = card.stores().stream()
                .collect(Collectors.toMap(StoreAvailabilityResponse::storeId, s -> s));
        assertThat(byStore.keySet()).containsExactlyInAnyOrder(thuDucId, goVapId, quan7Id);
        assertThat(byStore.get(thuDucId).inStock()).isTrue();
        assertThat(byStore.get(goVapId).inStock()).isTrue();
        assertThat(byStore.get(quan7Id).inStock()).isFalse();
    }

    @Test
    void randomPickIncludesLineAtMostOnceAndIsDeterministicForSeed() {
        for (long seed = 1; seed <= 10; seed++) {
            List<CatalogItemResponse> chainPick = storeProductService.getRandomSellable(null, 20, seed);
            long lineHits = chainPick.stream()
                    .filter(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId))
                    .count();
            assertThat(lineHits).isLessThanOrEqualTo(1);
            assertThat(storeProductService.getRandomSellable(null, 20, seed))
                    .extracting(i -> i.product().id())
                    .containsExactlyElementsOf(chainPick.stream().map(i -> i.product().id()).toList());
        }

        // Ensure at least 2 variants are in stock at Thủ Đức for store-scoped random pick
        jdbc.update("update store_products set status = 'INACTIVE', quantity = 0, reserved_quantity = 0 where store_id = ? and product_id in (?, ?, ?, ?)",
                thuDucId, ROSY_7, ORIGINAL, ALOE, ROSY);
        upsertStoreProduct(thuDucId, ORIGINAL, 4, "ACTIVE");
        upsertStoreProduct(thuDucId, ALOE, 6, "ACTIVE");

        for (long seed = 1; seed <= 10; seed++) {
            List<CatalogItemResponse> storePick = storeProductService.getRandomSellable(thuDucId, 20, seed);
            long lineHits = storePick.stream()
                    .filter(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId))
                    .count();
            assertThat(lineHits).isLessThanOrEqualTo(1);
            assertThat(storeProductService.getRandomSellable(thuDucId, 20, seed))
                    .extracting(i -> i.product().id())
                    .containsExactlyElementsOf(storePick.stream().map(i -> i.product().id()).toList());
        }
    }

    @Test
    void brandCountsCountLinesOnceAndAgreeWithCatalog() {
        Map<Long, Long> counts = productService.countVisibleProductsByBrand();
        long catalogCardCountForBrand = storeProductService.getChainCatalog(
                new ProductSearchCriteria(null, null, lipBrandId), PageRequest.of(0, 100)).getTotalElements();
        assertThat(counts.get(lipBrandId)).isEqualTo(catalogCardCountForBrand);

        // Hiding 3 of 4 variants keeps brand count unchanged
        jdbc.update("update products set status = 'HIDDEN' where product_id in (?, ?, ?)", ROSY_7, ORIGINAL, ROSY);
        assertThat(productService.countVisibleProductsByBrand().get(lipBrandId)).isEqualTo(catalogCardCountForBrand);

        // Hiding the last variant decreases brand count by 1
        jdbc.update("update products set status = 'HIDDEN' where product_id = ?", ALOE);
        assertThat(productService.countVisibleProductsByBrand().getOrDefault(lipBrandId, 0L))
                .isEqualTo(catalogCardCountForBrand - 1);
    }

    @Test
    void catalogQueryCountStaysConstantWithAddedVariants() {
        Statistics stats = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        try {
            // Warm up once
            storeProductService.getChainCatalog(ProductSearchCriteria.none(), PageRequest.of(0, 12));

            stats.clear();
            storeProductService.getChainCatalog(ProductSearchCriteria.none(), PageRequest.of(0, 12));
            long beforeQueries = stats.getPrepareStatementCount();
            assertThat(beforeQueries).isLessThanOrEqualTo(6);

            // Add another 3-variant product line
            Map<Long, List<String>> matte = new LinkedHashMap<>();
            matte.put(MATTE_15, List.of("15 Lover"));
            matte.put(MATTE_20, List.of("20 Pioneer"));
            matte.put(MATTE_65, List.of("65 Seductress"));
            ProductGroupFixtures.group(jdbc, "Maybelline Matte Ink Line", List.of("Màu sắc"), matte);

            stats.clear();
            storeProductService.getChainCatalog(ProductSearchCriteria.none(), PageRequest.of(0, 12));
            long afterQueries = stats.getPrepareStatementCount();
            assertThat(afterQueries).isLessThanOrEqualTo(beforeQueries + 1);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    @Test
    void suggestKeepsSkusAndAddsLineNamesOnceWithoutDuplicates() {
        List<Map<String, String>> suggestions = catalogReader.suggest();
        assertThat(suggestions).isNotEmpty();
        assertThat(suggestions).allSatisfy(entry -> assertThat(entry).containsKeys("sku", "name"));

        List<Map<String, String>> lineEntries = suggestions.stream()
                .filter(e -> "Vaseline Hasaki Dòng Dưỡng".equals(e.get("name")))
                .toList();
        assertThat(lineEntries).hasSize(1);

        Set<String> skus = suggestions.stream()
                .map(e -> e.get("sku"))
                .filter(s -> s != null && !s.isEmpty())
                .collect(Collectors.toSet());
        assertThat(skus).contains("VASELINE-LIP-ORIG-48", "VASELINE-LIP-ALOE-48",
                "VASELINE-LIP-ROSY-48", "VASELINE-LIP-ROSY-7");
    }

    private void upsertStoreProduct(long storeId, long productId, int quantity, String status) {
        int updated = jdbc.update(
                "update store_products set quantity = ?, reserved_quantity = 0, status = ? where store_id = ? and product_id = ?",
                quantity, status, storeId, productId);
        if (updated == 0) {
            jdbc.update(
                    "insert into store_products (store_id, product_id, quantity, reserved_quantity, status) values (?, ?, ?, 0, ?)",
                    storeId, productId, quantity, status);
        }
    }

    private CatalogItemResponse findLineCard(Page<CatalogItemResponse> page) {
        return page.getContent().stream()
                .filter(i -> i.variants() != null && i.variants().groupId().equals(lipGroupId))
                .findFirst()
                .orElseThrow();
    }
}
