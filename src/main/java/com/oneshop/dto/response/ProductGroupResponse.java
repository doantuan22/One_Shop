package com.oneshop.dto.response;

import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.VariantDisplayType;

import java.math.BigDecimal;
import java.util.List;

public record ProductGroupResponse(Long id, String name, Long categoryId, Long brandId, String description,
                                   List<Option> options, List<Variant> variants, List<Candidate> candidates) {
    public record Summary(Long id, String name, String category, String brand, int count) {}
    public record Membership(Long id, String name, String label) {}
    public record Option(Long id, String name, VariantDisplayType displayType, int sortOrder, List<Value> values) {}
    public record Value(Long id, String label, String colorHex, int sortOrder) {}
    public record Candidate(Long id, String sku, String name) {}
    public record Variant(Long id, String sku, String name, String label, List<Long> valueIds,
                          String image, BigDecimal price, ProductStatus status) {}
}
