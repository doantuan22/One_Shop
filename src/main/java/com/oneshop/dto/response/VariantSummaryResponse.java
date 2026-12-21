package com.oneshop.dto.response;

import java.math.BigDecimal;
import java.util.List;

/**
 * What a catalog card says about a product line with at least two visible variants.
 *
 * @param groupName name shared by the variants
 * @param count     visible variants (in the scope of the list: chain or one Store)
 * @param labels    their variant labels, e.g. "177ml", "340g"
 */
public record VariantSummaryResponse(Long groupId, String groupName, int count, BigDecimal minPrice,
                                     BigDecimal maxPrice, List<String> labels) {

    public boolean priceVaries() {
        return minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) != 0;
    }

    /** Short summary of the visible variants in scope, e.g. "2 phân loại: 177ml, 340g" or "5 phân loại: A, B, C +2". */
    public String summaryLine() {
        if (labels == null || labels.isEmpty()) {
            return count + " phân loại";
        }
        int shown = Math.min(3, labels.size());
        String joined = String.join(", ", labels.subList(0, shown));
        int rest = Math.max(count, labels.size()) - shown;
        return rest > 0
                ? count + " phân loại: " + joined + " +" + rest
                : count + " phân loại: " + joined;
    }
}
