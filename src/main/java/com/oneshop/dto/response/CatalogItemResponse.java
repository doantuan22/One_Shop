package com.oneshop.dto.response;

import java.math.BigDecimal;
import java.util.List;

/**
 * One product card of the Client catalog. There is never an exact quantity in it (BR-15).
 *
 * @param atSelectedStore price and availability at the selected Store; {@code null} when browsing the whole chain
 * @param variants       the product line when it has several visible variants (then {@code product} is the one the card
 *                       opens); {@code null} for a SKU sold on its own
 * @param stores          chain-wide view: every Store currently selling the SKU; empty in the context of one Store
 * @param title           display title of the card (line name when grouped, or the SKU name when standalone or when a
 *                        keyword matched a single variant)
 */
public record CatalogItemResponse(ProductResponse product, StoreAvailabilityResponse atSelectedStore,
                                  List<StoreAvailabilityResponse> stores, VariantSummaryResponse variants,
                                  String title) {

    public CatalogItemResponse {
        if (title == null) {
            title = variants != null ? variants.groupName() : (product == null ? null : product.name());
        }
    }

    public CatalogItemResponse(ProductResponse product, StoreAvailabilityResponse atSelectedStore,
                               List<StoreAvailabilityResponse> stores) {
        this(product, atSelectedStore, stores, null, product == null ? null : product.name());
    }

    public CatalogItemResponse(ProductResponse product, StoreAvailabilityResponse atSelectedStore,
                               List<StoreAvailabilityResponse> stores, VariantSummaryResponse variants) {
        this(product, atSelectedStore, stores, variants,
                variants != null ? variants.groupName() : (product == null ? null : product.name()));
    }

    /**
     * True when the card stands for the whole line and its variants cost differently ("Từ ..."). A card titled with one
     * variant (the only one matching the keyword) shows that variant's own price.
     */
    public boolean showsPriceRange() {
        return variants != null && variants.priceVaries() && java.util.Objects.equals(title, variants.groupName());
    }

    /** Single online price of the SKU in V3. Never substitute a StoreProduct's legacy price. */
    public BigDecimal lowestPrice() {
        return product == null ? null : product.price();
    }

    public boolean samePriceEverywhere() {
        return true;
    }
}
