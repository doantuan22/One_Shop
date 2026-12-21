package com.oneshop.dto.request;

import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.VariantDisplayType;

import java.math.BigDecimal;
import java.util.List;

public record ProductGroupRequest(String name, Long categoryId, Long brandId, String description) {
    public record Option(String name, VariantDisplayType displayType, Integer sortOrder, String initialValue) {}

    public record Value(String label, String colorHex, Integer sortOrder) {}

    public record Variant(String name, List<Long> valueIds, String sku, BigDecimal price,
                          BigDecimal originalPrice, ProductStatus status) {}
}
