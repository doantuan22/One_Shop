package com.oneshop.repository;

import java.math.BigDecimal;

/**
 * Light scalar projection of a visible SKU in a catalog scope (chain or one Store) for grouping and filtering before
 * paging, without loading entities or description LOBs.
 */
public record CatalogSkuRow(
        Long id,
        String sku,
        String name,
        Long groupId,
        String groupName,
        String variantLabel,
        BigDecimal price,
        boolean inStock
) {
}
