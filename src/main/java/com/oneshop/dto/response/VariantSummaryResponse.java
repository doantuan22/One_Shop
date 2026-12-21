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
}
