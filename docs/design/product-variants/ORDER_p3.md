Make the CUSTOMER CATALOGUE show ONE CARD PER PRODUCT LINE (like Hasaki) instead of one card per SKU. Standalone products look and behave exactly as before.

1. Grouping. In StoreProductServiceImpl getChainCatalog, getStoreCatalog and getRandomSellable must return one CatalogItemResponse per line. Put the logic in a new class service/variant/ProductCatalogReader (injected). Grouping happens BEFORE paging so page size, page count and "Tìm thấy N sản phẩm" count cards. Suggested: one light projection query of all visible SKUs in scope (id, sku, name, group id, group name, variant label, price, in-stock flag) with category/brand filter, group and filter in memory (keyword search already works in memory with service/search/TextSearch), cut the page, then load only the page's products, images and store availability with a constant number of queries.
 - Scope: chain = visible SKUs (rule of ProductRepository.searchVisible); store = SKUs on sale at that store (rule of StoreProductRepository.searchSellableInStore). Give the store catalogue the same accent-insensitive word search as the chain one.
 - Keyword: a SKU matches when every word is in sku + name + group name + variant label. A line is listed when at least one variant matches.
 - Representative SKU of a card (CatalogItemResponse.product): among the matching variants, in stock first, then lowest price, then lowest id.
 - CatalogItemResponse.variants (VariantSummaryResponse) is set when the line has >= 2 visible variants in scope (count, min/max price, labels over ALL visible variants in scope, in option order); null otherwise.
 - CatalogItemResponse.stores for a line = union of availability over its visible variants, one entry per store, in stock if any variant is; atSelectedStore = in stock if any variant is in stock at that store (keep storeProductId of the representative).
 - Card title rule: line name when variants != null, except when the keyword matched exactly one variant: then that variant's own product name. Expose it as a method/field on CatalogItemResponse (e.g. title()) so templates do not decide; keep the existing 3-argument constructor working because tests use it.
 - Order: by title then id, stable.
 - getRandomSellable: a line appears at most once in the pick; still deterministic for a seed.
 - ProductRepository.countVisibleByBrand counts cards (a line counts once), so the home brand tiles agree with the list.
 - /products/suggest: keep SKUs, add line names once, no duplicates; keys stay "sku" and "name".
2. templates/product/list.html and templates/home/index.html (+ ProductCardResponse; keep existing constructors/fields usable): for a card with variants show title, price as "Từ 370.000 ₫" when variants.priceVaries(), a small line such as "2 phân loại: 177ml, 340g" (at most 3 labels then "+n"), and instead of the add-to-cart form a link button "Chọn phân loại" to /products/{representative id}. No discount flag unless the representative's own price is displayed. Reuse the existing card styles, works on 360px width. Cards without variants keep identical markup.
3. Tests: DB integration tests using ProductGroupFixtures (paging totals with a line, filters, keyword on one shade vs. whole line, accent-insensitive search, representative prefers stock, hidden/inactive variants, store scope, store union, random pick without duplicates, brand counts, constant query count if there is an existing helper) and MockMvc/template tests for list and home. Existing catalogue tests must still pass.

Scope files: service/impl/StoreProductServiceImpl (the three methods and constructor only), service/variant/ProductCatalogReader, repository/ProductRepository, repository/StoreProductRepository (add queries only), dto/response/CatalogItemResponse, VariantSummaryResponse, ProductCardResponse, controller/client/ProductController (suggest only), controller/client/HomeController, templates/product/list.html, templates/home/index.html, their CSS, tests. NOT product/detail.html, reviews, cart, admin, ProductServiceImpl.

=== SHARED CONTEXT (read first) ===
Project: OneShop, Java 21 / Spring Boot MVC / Thymeleaf / JPA / MySQL 8 cosmetics shop (all UI text is Vietnamese; keep it so, code comments English). We are giving products Hasaki-style variants (volume / colour / type).
Decided model (already on your branch; DO NOT change schema, entities or migrations):
- `products` stays ONE SELLABLE SKU. Stock, lots, cart_items, order_items, returns, reviews keep pointing at it. Product.name is the full name of that SKU incl. the variant ("... Matte Ink 15 Lover 5ml").
- `product_groups` (entity ProductGroup, "Dòng sản phẩm") owns name, category, brand, description. `product_options` (ProductOption: "Dung tích", "Màu sắc", "Loại"; VariantDisplayType TEXT/COLOR/IMAGE), `product_option_values` (label, colorHex, sortOrder), `product_variant_values` (one value per option per SKU).
- Product.group/variantKey/variantLabel are set only through Product.joinGroup(group, key, label) / leaveGroup(). variantKey = value ids ordered by option id joined with "-"; variantLabel = labels in option display order (sortOrder, id) joined with " / ". Product with group == null is a standalone product and must behave EXACTLY as before.
- Every variant keeps its own page /products/{id}, price, stock, image.
Read: database/schema/01_schema.sql (product tables), entity/Product.java, service/variant/ProductVariantReader.java, dto/response/{VariantOptionResponse,VariantSummaryResponse,CatalogItemResponse,ProductDetailResponse,ProductResponse}.java, src/test/java/com/oneshop/ProductGroupFixtures.java and ProductVariantDatabaseIntegrationTest.java (pattern for DB tests).
open-in-view=false: map lazy associations inside the service transaction. No N+1 queries.

Tests: an isolated MySQL test database named oneshop_p3_test is ready for you. From your worktree root run (Git Bash):
  bash D:/One_Shop/.ai/onni/tmp/9d6b850e-fbd6-4e65-8e96-cac4143aac3f/mvnt.sh oneshop_p3_test test -Dtest='SomeTest,Other*'
(it takes DB credentials from the local .env without printing them; never print or commit credentials; use only this database). Full suite = the same without -Dtest (~8 minutes; use a long timeout). -q is on: no output and exit 0 means success; reports are in target/surefire-reports.
Rules: stay inside your scope, others are editing the rest in parallel right now. No new dependencies. Do not weaken, skip or delete existing tests; if one asserts behaviour this order changes on purpose, adapt it and say so in the report. Preserve file line endings. Commit your work on your branch; do not push or merge. Report exact test commands with exit codes.

=== ADDITIONS AFTER INVESTIGATION (binding) ===
- The projection behind the no-keyword catalogue must stay light: scalar columns only (no entities, no description) for all SKUs in scope; load entities only for the cards of the requested page. getRandomSellable keeps its bound on candidates (200), applied to cards.
- The suite's fixture has no product line, so CatalogDatabaseIntegrationTest, CatalogHttpDatabaseIntegrationTest and HomePageWebIntegrationTest must pass UNCHANGED (order by name, totals, seed behaviour for standalone SKUs).
