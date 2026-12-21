package com.oneshop.dto.response;

import java.math.BigDecimal;

/**
 * Chain-wide view of a SKU. In V3, price is unified online selling price on Product (BR-01).
 *
 * @param groupId      product line of the SKU, null when it is sold on its own
 * @param variantLabel e.g. "Rosy Lips / 4.8g", null when it is sold on its own
 */
public record ProductResponse(Long id, String sku, String name, String description, String categoryName,
                              String brandName, String imageUrl, BigDecimal price, BigDecimal originalPrice,
                              Long groupId, String variantLabel) {

    public ProductResponse(Long id, String sku, String name, String description, String categoryName,
                           String brandName, String imageUrl, BigDecimal price, BigDecimal originalPrice) {
        this(id, sku, name, description, categoryName, brandName, imageUrl, price, originalPrice, null, null);
    }

    public ProductResponse(Long id, String sku, String name, String description, String categoryName,
                           String brandName, String imageUrl) {
        this(id, sku, name, description, categoryName, brandName, imageUrl, null, null);
    }
}
