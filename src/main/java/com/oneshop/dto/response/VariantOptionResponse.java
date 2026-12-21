package com.oneshop.dto.response;

import com.oneshop.entity.VariantDisplayType;

import java.util.List;

/**
 * One option row of the variant picker on Product Detail, e.g. "Dung tích: 50ml | 100ml".
 *
 * @param selectedLabel value of the SKU being viewed
 */
public record VariantOptionResponse(Long optionId, String name, VariantDisplayType displayType, String selectedLabel,
                                    List<Choice> choices) {

    /**
     * One value to choose. Every choice leads to the Product Detail of another SKU, never to a missing combination.
     *
     * @param imageUrl  primary image of the target SKU (may be null)
     * @param productId SKU to open when this value is chosen
     * @param selected  value of the SKU being viewed
     * @param exact     the target keeps every other option of the SKU being viewed; false when that combination is not
     *                  sold and the target is the closest one
     * @param inStock   the target can be bought now (never an exact quantity, BR-15)
     */
    public record Choice(Long valueId, String label, String colorHex, String imageUrl, Long productId,
                         boolean selected, boolean exact, boolean inStock) {

        /** True only for a well-formed {@code #RRGGBB} value: anything else is never put into a style attribute. */
        public boolean hasValidColorHex() {
            return colorHex != null && colorHex.matches("#[0-9A-Fa-f]{6}");
        }
    }
}
