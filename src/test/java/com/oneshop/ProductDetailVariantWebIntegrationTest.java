package com.oneshop;

import com.oneshop.dto.response.ProductDetailResponse;
import com.oneshop.dto.response.ProductResponse;
import com.oneshop.dto.response.VariantOptionResponse;
import com.oneshop.entity.VariantDisplayType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Product Detail variant picker without a database (StoreProductService is mocked): what the customer sees for a
 * variant SKU and that a standalone SKU still renders exactly as before.
 */
class ProductDetailVariantWebIntegrationTest extends AbstractIntegrationTest {

    private static ProductResponse lip(String description) {
        return new ProductResponse(24L, "VASELINE-LIP-ROSY-48", "Son dưỡng môi Vaseline Lip Therapy Rosy Lips 4.8g",
                description, "Chăm sóc môi", "Vaseline", null, new BigDecimal("71000"), null, 9L, "Rosy Lips / 4.8g");
    }

    private static ProductDetailResponse detail(List<VariantOptionResponse> options) {
        return new ProductDetailResponse(lip("Mô tả"), List.of(), null, List.of(), options);
    }

    private static VariantOptionResponse.Choice choice(long productId, String label, String colorHex,
                                                       boolean selected, boolean exact, boolean inStock) {
        return new VariantOptionResponse.Choice(productId, label, colorHex, null, productId, selected, exact, inStock);
    }

    private String anchorOf(String html, long productId) {
        Matcher tag = Pattern.compile("<a\\b[^>]*href=\"/products/" + productId + "\"[^>]*>").matcher(html);
        assertThat(tag.find()).as("a chip links to /products/" + productId).isTrue();
        return tag.group();
    }

    @Test
    void pickerRendersSelectedClosestAndOutOfStockChoices() throws Exception {
        when(storeProductService.getProductDetail(eq(24L), any())).thenReturn(detail(List.of(
                new VariantOptionResponse(1L, "Màu sắc", VariantDisplayType.COLOR, "Rosy Lips", List.of(
                        choice(21L, "Original", "#B5A26A", false, true, true),
                        choice(24L, "Rosy Lips", "#B5545C", true, true, true),
                        choice(22L, "Aloe Vera", "#7FAE6A", false, false, false))))));

        String html = get("/products/24").body();

        assertThat(html).contains("data-variant-picker", "Màu sắc:", "Rosy Lips");

        String selected = anchorOf(html, 24L);
        assertThat(selected).contains("pdp-chip--selected", "aria-current=\"true\"");
        assertThat(anchorOf(html, 21L)).doesNotContain("pdp-chip--selected");

        String closestAndOut = anchorOf(html, 22L);
        assertThat(closestAndOut).contains("pdp-chip--closest", "pdp-chip--out",
                "Chuyển sang phân loại gần nhất");
        assertThat(html).contains("Tạm hết hàng");
        // out-of-stock is still a working link
        assertThat(closestAndOut).contains("href=\"/products/22\"");
    }

    @Test
    void colourSwatchUsesOnlyAWellFormedHexAndLabelsAreEscaped() throws Exception {
        when(storeProductService.getProductDetail(eq(24L), any())).thenReturn(detail(List.of(
                new VariantOptionResponse(1L, "Màu sắc", VariantDisplayType.COLOR, "Rosy Lips", List.of(
                        choice(24L, "<script>alert(1)</script>", "#B5545C", true, true, true),
                        choice(22L, "red", "red", false, true, true),
                        choice(23L, "<b>cocoa</b>", "url(javascript:alert(1))", false, true, true))))));

        String html = get("/products/24").body();

        assertThat(html).contains("pdp-chip__swatch", "background-color:#B5545C");
        assertThat(html).doesNotContain("background-color:red")
                .doesNotContain("javascript:")
                .doesNotContain("<script>alert(1)</script>")
                .doesNotContain("<b>cocoa</b>");
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;", "&lt;b&gt;cocoa&lt;/b&gt;");
    }

    @Test
    void imageOptionShowsThumbnailsAndTextOptionOnlyText() throws Exception {
        when(storeProductService.getProductDetail(eq(24L), any())).thenReturn(detail(List.of(
                new VariantOptionResponse(1L, "Loại", VariantDisplayType.IMAGE, "Rosy Lips", List.of(
                        new VariantOptionResponse.Choice(1L, "Rosy Lips", null, "https://img.test/rosy.jpg", 24L, true, true, true),
                        choice(21L, "Original", null, false, true, true))),
                new VariantOptionResponse(2L, "Dung tích", VariantDisplayType.TEXT, "4.8g", List.of(
                        new VariantOptionResponse.Choice(3L, "4.8g", "#B5545C", "https://img.test/size.jpg", 24L, true, true, true),
                        choice(20L, "7g", null, false, true, true))))));

        String html = get("/products/24").body();

        assertThat(html).contains("https://img.test/rosy.jpg", "Original", "7g")
                .doesNotContain("https://img.test/size.jpg", "background-color:#B5545C");
    }

    @Test
    void standaloneProductRendersNoPicker() throws Exception {
        when(storeProductService.getProductDetail(eq(24L), any())).thenReturn(detail(List.of()));

        String html = get("/products/24").body();

        assertThat(html).doesNotContain("data-variant-picker");
    }
}
