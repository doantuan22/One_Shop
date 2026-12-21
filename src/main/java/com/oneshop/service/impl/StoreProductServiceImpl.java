package com.oneshop.service.impl;

import com.oneshop.dto.request.ProductSearchCriteria;
import com.oneshop.dto.request.StoreProductRequest;
import com.oneshop.dto.response.CatalogItemResponse;
import com.oneshop.dto.response.ProductDetailResponse;
import com.oneshop.dto.response.ProductResponse;
import com.oneshop.dto.response.StoreAvailabilityResponse;
import com.oneshop.dto.response.StoreProductStockResponse;
import com.oneshop.entity.Product;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreProduct;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.mapper.ProductMapper;
import com.oneshop.mapper.StoreProductMapper;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.ProductService;
import com.oneshop.service.StaffOperationsService;
import com.oneshop.service.StoreProductService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class StoreProductServiceImpl implements StoreProductService {

    private static final String OPENING_STOCK_NOTE = "Tồn kho ban đầu khi mở bán tại chi nhánh";
    private static final String ADMIN_ADJUST_NOTE = "Quản trị viên điều chỉnh tồn kho";
    private static final int RANDOM_CANDIDATES = 200;
    private static final String DUPLICATE_MESSAGE = "Sản phẩm này đã được gắn với chi nhánh đã chọn";

    private final StoreProductRepository storeProductRepository;
    private final StoreRepository storeRepository;
    private final ProductRepository productRepository;
    private final ProductService productService;
    private final InventoryService inventoryService;
    private final StoreProductMapper storeProductMapper;
    private final ProductMapper productMapper;
    private final com.oneshop.service.variant.ProductVariantReader variantReader;

    public StoreProductServiceImpl(StoreProductRepository storeProductRepository, StoreRepository storeRepository,
                                   ProductRepository productRepository, ProductService productService,
                                   InventoryService inventoryService, StoreProductMapper storeProductMapper,
                                   ProductMapper productMapper,
                                   com.oneshop.service.variant.ProductVariantReader variantReader) {
        this.storeProductRepository = storeProductRepository;
        this.storeRepository = storeRepository;
        this.productRepository = productRepository;
        this.productService = productService;
        this.inventoryService = inventoryService;
        this.storeProductMapper = storeProductMapper;
        this.productMapper = productMapper;
        this.variantReader = variantReader;
    }

    // ------------------------------------------------------------------ Client

    @Override
    public Page<CatalogItemResponse> getChainCatalog(ProductSearchCriteria criteria, Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        Page<ProductResponse> products = productService.searchProducts(criteria, pageable);
        List<Long> productIds = products.getContent().stream().map(ProductResponse::id).toList();

        // one query for the availability of the whole page
        Map<Long, List<StoreAvailabilityResponse>> storesByProduct = productIds.isEmpty()
                ? Map.of()
                : storeProductRepository.findSellableByProductIds(productIds).stream()
                        .collect(Collectors.groupingBy(sp -> sp.getProduct().getId(),
                                Collectors.mapping(storeProductMapper::toAvailability, Collectors.toList())));

        return products.map(product ->
                new CatalogItemResponse(product, null, storesByProduct.getOrDefault(product.id(), List.of())));
    }

    @Override
    public List<CatalogItemResponse> getRandomSellable(Long selectedStoreId, int limit, long seed) {
        if (limit < 1) {
            return List.of();
        }
        Pageable candidates = PageRequest.of(0, RANDOM_CANDIDATES);
        if (selectedStoreId != null) {
            List<Long> ids = pick(storeProductRepository.findInStockIdsInStore(selectedStoreId, candidates), limit, seed);
            if (ids.isEmpty()) {
                return List.of();
            }
            Map<Long, StoreProduct> rows = storeProductRepository.findWithProductByIdIn(ids).stream()
                    .collect(Collectors.toMap(StoreProduct::getId, sp -> sp));
            Map<Long, String> images = productService.getPrimaryImageUrls(
                    rows.values().stream().map(sp -> sp.getProduct().getId()).toList());
            return ids.stream().map(rows::get).filter(Objects::nonNull)
                    .map(sp -> new CatalogItemResponse(
                            productMapper.toResponse(sp.getProduct(), images.get(sp.getProduct().getId())),
                            storeProductMapper.toAvailability(sp), List.of()))
                    .toList();
        }
        List<Long> ids = pick(productRepository.findSellableInStockIds(candidates), limit, seed);
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, Product> products = productRepository.findVisibleByIdIn(ids).stream()
                .collect(Collectors.toMap(Product::getId, p -> p));
        // two more queries for the whole list: primary images and the Stores selling these SKUs
        Map<Long, String> images = productService.getPrimaryImageUrls(ids);
        Map<Long, List<StoreAvailabilityResponse>> storesByProduct = storeProductRepository
                .findSellableByProductIds(ids).stream()
                .collect(Collectors.groupingBy(sp -> sp.getProduct().getId(),
                        Collectors.mapping(storeProductMapper::toAvailability, Collectors.toList())));
        return ids.stream().map(products::get).filter(Objects::nonNull)
                .map(product -> new CatalogItemResponse(productMapper.toResponse(product, images.get(product.getId())),
                        null, storesByProduct.getOrDefault(product.getId(), List.of())))
                .toList();
    }

    /** Shuffles a copy of the candidates with the seed and keeps the first {@code limit}: no id twice. */
    private static List<Long> pick(List<Long> candidates, int limit, long seed) {
        List<Long> shuffled = new ArrayList<>(new LinkedHashSet<>(candidates));
        Collections.shuffle(shuffled, new Random(seed));
        return shuffled.size() <= limit ? shuffled : List.copyOf(shuffled.subList(0, limit));
    }

    @Override
    public Page<CatalogItemResponse> getStoreCatalog(Long storeId, ProductSearchCriteria criteria, Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        Page<StoreProduct> page = storeProductRepository.searchSellableInStore(storeId, criteria.likePattern(),
                criteria.categoryId(), criteria.brandId(), pageable);
        Map<Long, String> primaryImages = productService.getPrimaryImageUrls(
                page.getContent().stream().map(sp -> sp.getProduct().getId()).toList());

        return page.map(sp -> {
            Product product = sp.getProduct();
            return new CatalogItemResponse(productMapper.toResponse(product, primaryImages.get(product.getId())),
                    storeProductMapper.toAvailability(sp), List.of());
        });
    }

    @Override
    public ProductDetailResponse getProductDetail(Long productId, Long selectedStoreId) {
        ProductResponse product = productService.getProduct(productId);
        if (!StringUtils.hasText(product.description()) && product.groupId() != null) {
            // a variant without a description of its own shows the description of its Product line
            String groupDescription = productRepository.findById(productId)
                    .map(Product::getGroup)
                    .map(com.oneshop.entity.ProductGroup::getDescription)
                    .orElse(null);
            if (StringUtils.hasText(groupDescription)) {
                product = new ProductResponse(product.id(), product.sku(), product.name(), groupDescription,
                        product.categoryName(), product.brandName(), product.imageUrl(), product.price(),
                        product.originalPrice(), product.groupId(), product.variantLabel());
            }
        }
        List<StoreAvailabilityResponse> sellable = storeProductRepository.findSellableByProductIds(List.of(productId))
                .stream().map(storeProductMapper::toAvailability).toList();

        StoreAvailabilityResponse atSelectedStore = sellable.stream()
                .filter(availability -> availability.storeId().equals(selectedStoreId))
                .findFirst().orElse(null);
        List<StoreAvailabilityResponse> otherStores = sellable.stream()
                .filter(availability -> !availability.storeId().equals(selectedStoreId))
                .toList();
        return new ProductDetailResponse(product, productService.getProductImages(productId), atSelectedStore,
                otherStores, variantReader.optionsFor(productId, product.groupId()));
    }

    // ------------------------------------------------------------------ Admin

    @Override
    public Page<StoreProductStockResponse> searchStoreProducts(Long storeId, Long productId,
                                                               com.oneshop.entity.ActiveStatus status,
                                                               Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        return storeProductRepository.searchForAdmin(storeId, productId, status, pageable)
                .map(storeProductMapper::toStockView);
    }

    @Override
    public Page<StoreProductStockResponse> searchStoreProducts(Long storeId, Long productId,
                                                               com.oneshop.entity.ActiveStatus status, String q,
                                                               Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        List<String> words = com.oneshop.service.search.TextSearch.words(q);
        if (words.isEmpty()) {
            return searchStoreProducts(storeId, productId, status, pageable);
        }
        List<StoreProductStockResponse> matched = storeProductRepository
                .searchForAdmin(storeId, productId, status, Pageable.unpaged())
                .map(storeProductMapper::toStockView).getContent().stream()
                .filter(row -> com.oneshop.service.search.TextSearch.matchesAll(words, row.sku(), row.productName()))
                .toList();
        return com.oneshop.service.search.TextSearch.slice(matched, pageable);
    }

    private static final List<String> INVENTORY_LEVELS = List.of("all", "out", "low", "ok");
    private static final List<String> INVENTORY_SORTS = List.of("name", "qty_desc", "qty_asc");

    @Override
    public Page<StoreProductStockResponse> searchInventory(Long storeId, String q, String stockLevel, String sort,
                                                            Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        var words = com.oneshop.service.search.TextSearch.words(q);
        var like = "";
        var level = stockLevel != null && INVENTORY_LEVELS.contains(stockLevel) ? stockLevel : "all";
        var order = sort != null && INVENTORY_SORTS.contains(sort) ? sort : "name";
        if (!words.isEmpty()) {
            var all = storeProductRepository
                    .searchInventory(storeId, like, level, StaffOperationsService.LOW_STOCK_THRESHOLD, order,
                            Pageable.unpaged(pageable.getSort()))
                    .map(storeProductMapper::toStockView).getContent().stream()
                    .filter(row -> com.oneshop.service.search.TextSearch.matchesAll(words, row.sku(), row.productName(), row.storeName()))
                    .toList();
            return com.oneshop.service.search.TextSearch.slice(all, pageable);
        }
        return storeProductRepository
                .searchInventory(storeId, like, level, StaffOperationsService.LOW_STOCK_THRESHOLD, order, pageable)
                .map(storeProductMapper::toStockView);
    }

    @Override
    public com.oneshop.dto.response.InventorySummaryResponse inventorySummary(Long storeId) {
        var threshold = StaffOperationsService.LOW_STOCK_THRESHOLD;
        // "all" rows count every status (StoreProduct is the source of truth even when taken off sale)
        var total = storeId == null ? storeProductRepository.count() : storeProductRepository.countByStoreId(storeId);
        var low = storeProductRepository.countLowByStoreId(storeId, threshold);
        var out = storeProductRepository.countOutByStoreId(storeId);
        return new com.oneshop.dto.response.InventorySummaryResponse(total, low, out, threshold);
    }

    /** lower-case contains pattern with ! as the escape character (same rule as the catalog search). */
    private static String containsLike(String q) {
        var text = q == null ? "" : q.trim().toLowerCase();
        if (text.isEmpty()) {
            return "";
        }
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    @Override
    public StoreProductStockResponse getStoreProduct(Long id) {
        return storeProductMapper.toStockView(storeProduct(id));
    }

    @Override
    @Transactional
    public StoreProductStockResponse createStoreProduct(StoreProductRequest request, String adminEmail) {
        Store store = storeRepository.findById(request.getStoreId())
                .orElseThrow(() -> new BadRequestException("storeId", "Chi nhánh không tồn tại"));
        Product product = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new BadRequestException("productId", "Sản phẩm không tồn tại"));
        if (storeProductRepository.existsByStoreIdAndProductId(store.getId(), product.getId())) {
            throw new BadRequestException("productId", DUPLICATE_MESSAGE);
        }

        StoreProduct storeProduct = new StoreProduct();
        storeProduct.setStore(store);
        storeProduct.setProduct(product);
        // no Store price: the online price is Product.price (the legacy column stays NULL)
        storeProduct.setStatus(request.getStatus());
        // starts empty: the opening quantity is booked below as an InventoryMovement, like every later change
        storeProduct.setQuantity(0);
        try {
            storeProductRepository.saveAndFlush(storeProduct);
        } catch (DataIntegrityViolationException ex) {
            // UQ_store_products_store_product: another request created the same pair in the meantime
            throw new BadRequestException("productId", DUPLICATE_MESSAGE);
        }
        inventoryService.adjustStock(storeProduct.getId(), request.getQuantity(), adminEmail,
                noteOr(request.getNote(), OPENING_STOCK_NOTE));
        return storeProductMapper.toStockView(storeProduct);
    }

    @Override
    @Transactional
    public StoreProductStockResponse updateStoreProduct(Long id, StoreProductRequest request, String adminEmail) {
        // Lock before the first entity load: a later lock cannot refresh an already cached JPA quantity.
        StoreProduct storeProduct = storeProductRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm tại chi nhánh #" + id));
        inventoryService.adjustStock(id, request.getQuantity(), adminEmail,
                noteOr(request.getNote(), ADMIN_ADJUST_NOTE));
        storeProduct.setStatus(request.getStatus());
        return storeProductMapper.toStockView(storeProduct);
    }

    private StoreProduct storeProduct(Long id) {
        return storeProductRepository.findWithStoreAndProductById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm tại chi nhánh #" + id));
    }

    private static String noteOr(String note, String fallback) {
        return StringUtils.hasText(note) ? note : fallback;
    }
}
