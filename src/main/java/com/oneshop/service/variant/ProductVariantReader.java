package com.oneshop.service.variant;

import com.oneshop.dto.response.VariantOptionResponse;
import com.oneshop.entity.Product;
import com.oneshop.entity.ProductOption;
import com.oneshop.entity.ProductOptionValue;
import com.oneshop.entity.ProductVariantValue;
import com.oneshop.repository.ProductImageRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.ProductVariantValueRepository;
import com.oneshop.repository.StoreProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Builds the variant picker of Product Detail. Every variant stays a SKU with its own page, price and stock. */
@Service
@Transactional(readOnly = true)
public class ProductVariantReader {

    private final ProductRepository products;
    private final ProductVariantValueRepository variantValues;
    private final StoreProductRepository storeProducts;
    private final ProductImageRepository images;

    public ProductVariantReader(ProductRepository products, ProductVariantValueRepository variantValues,
                                StoreProductRepository storeProducts, ProductImageRepository images) {
        this.products = products;
        this.variantValues = variantValues;
        this.storeProducts = storeProducts;
        this.images = images;
    }

    /** Option rows for a visible SKU; empty when it has no product line or no other visible variant. */
    public List<VariantOptionResponse> optionsFor(Long productId, Long groupId) {
        if (groupId == null) {
            return List.of();
        }
        List<Product> variants = products.findVisibleByGroupId(groupId); // cheapest first
        if (variants.size() < 2 || variants.stream().noneMatch(p -> p.getId().equals(productId))) {
            return List.of();
        }
        List<Long> ids = variants.stream().map(Product::getId).toList();
        Set<Long> inStock = storeProducts.findSellableByProductIds(ids).stream()
                .filter(sp -> sp.getAvailableQuantity() > 0)
                .map(sp -> sp.getProduct().getId()).collect(Collectors.toSet());
        Map<Long, String> imageUrls = images.findByProductIdInAndPrimaryTrue(ids).stream()
                .collect(Collectors.toMap(i -> i.getProduct().getId(), i -> i.getImageUrl(), (a, b) -> a));

        // option -> value -> anything, both in display order; and product -> option id -> value id
        Map<ProductOption, Map<Long, ProductOptionValue>> rows = new LinkedHashMap<>();
        Map<Long, Map<Long, Long>> valuesOf = new HashMap<>();
        for (ProductVariantValue pv : variantValues.findByProductIds(ids)) {
            rows.computeIfAbsent(pv.getOption(), o -> new LinkedHashMap<>()).putIfAbsent(pv.getValue().getId(), pv.getValue());
            valuesOf.computeIfAbsent(pv.getProduct().getId(), id -> new HashMap<>())
                    .put(pv.getOption().getId(), pv.getValue().getId());
        }
        Map<Long, Long> current = valuesOf.getOrDefault(productId, Map.of());

        List<VariantOptionResponse> result = new ArrayList<>();
        rows.forEach((option, values) -> {
            List<VariantOptionResponse.Choice> choices = new ArrayList<>();
            String selectedLabel = null;
            for (ProductOptionValue value : values.values()) {
                boolean selected = value.getId().equals(current.get(option.getId()));
                Long target = selected ? productId : ids.stream()
                        .filter(id -> value.getId().equals(valuesOf.getOrDefault(id, Map.of()).get(option.getId())))
                        .max(Comparator.<Long>comparingLong(id -> shared(current, valuesOf.get(id)))
                                .thenComparing(inStock::contains)
                                .thenComparing(id -> -ids.indexOf(id)))
                        .orElseThrow();
                boolean exact = selected || shared(current, valuesOf.get(target)) == rows.size() - 1;
                if (selected) {
                    selectedLabel = value.getLabel();
                }
                choices.add(new VariantOptionResponse.Choice(value.getId(), value.getLabel(), value.getColorHex(),
                        imageUrls.get(target), target, selected, exact, inStock.contains(target)));
            }
            result.add(new VariantOptionResponse(option.getId(), option.getName(), option.getDisplayType(),
                    selectedLabel, List.copyOf(choices)));
        });
        return List.copyOf(result);
    }

    /** Number of options with the same value on both SKUs. */
    private static long shared(Map<Long, Long> a, Map<Long, Long> b) {
        return a.entrySet().stream().filter(e -> e.getValue().equals(b.get(e.getKey()))).count();
    }
}
