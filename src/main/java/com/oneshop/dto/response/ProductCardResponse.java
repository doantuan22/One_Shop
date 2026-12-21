package com.oneshop.dto.response;

import java.math.BigDecimal;

/**
 * A product card of the Client (home page, reusable by listings). Never carries an exact quantity (BR-15).
 *
 * @param storeProductId   null; adding to cart names the shared Product and never a StoreProduct
 * @param price            one shared online price from Product.price, or min variant price when price varies
 * @param fromPrice        true when the card represents a product line whose variants have differing prices
 * @param inStock          in stock at the selected Store, or at at least one Store of the chain
 * @param inStockStoreCount Stores of the chain that have the SKU in stock (whole chain only, otherwise 0)
 * @param variants         variant summary when the card represents a product line with at least two visible variants
 */
public record ProductCardResponse(Long productId, Long storeProductId, String name, String brandName,
                                  String categoryName, String imageUrl, BigDecimal price, boolean fromPrice,
                                  boolean inStock, int inStockStoreCount, VariantSummaryResponse variants) {

    public ProductCardResponse(Long productId, Long storeProductId, String name, String brandName,
                               String categoryName, String imageUrl, BigDecimal price, boolean fromPrice,
                               boolean inStock, int inStockStoreCount) {
        this(productId, storeProductId, name, brandName, categoryName, imageUrl, price, fromPrice, inStock,
                inStockStoreCount, null);
    }

    public static ProductCardResponse from(CatalogItemResponse item) {
        ProductResponse product = item.product();
        StoreAvailabilityResponse atStore = item.atSelectedStore();
        VariantSummaryResponse variants = item.variants();
        boolean fromPrice = variants != null && variants.priceVaries();
        BigDecimal price = fromPrice ? variants.minPrice() : product.price();
        int inStockStores = (int) item.stores().stream().filter(StoreAvailabilityResponse::inStock).count();
        boolean inStock = atStore != null ? atStore.inStock() : (inStockStores > 0);
        Long storeProductId = atStore != null ? atStore.storeProductId() : null;
        int storeCount = atStore != null ? 0 : inStockStores;

        return new ProductCardResponse(product.id(), storeProductId, item.title(), product.brandName(),
                product.categoryName(), product.imageUrl(), price, fromPrice, inStock, storeCount, variants);
    }
}
