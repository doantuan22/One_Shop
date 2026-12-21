package com.oneshop;

import com.oneshop.dto.response.BrandResponse;
import com.oneshop.dto.response.CatalogItemResponse;
import com.oneshop.dto.response.CategoryResponse;
import com.oneshop.dto.response.ProductResponse;
import com.oneshop.dto.response.StoreAvailabilityResponse;
import com.oneshop.dto.response.VariantSummaryResponse;
import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.entity.VisibilityStatus;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageImpl;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/** Template rendering tests for product-line cards on {@code /products} and {@code /}. */
class CatalogVariantWebIntegrationTest extends AbstractIntegrationTest {

    private static final ProductResponse STANDALONE = new ProductResponse(
            1L, "CERAVE-FOAM-88", "Sữa rửa mặt CeraVe 88ml", "Mô tả",
            "Sữa rửa mặt", "CeraVe", null, new BigDecimal("180000"), new BigDecimal("210000"));

    private static final ProductResponse VARYING_REP = new ProductResponse(
            10L, "CERAVE-CREAM-177", "Kem dưỡng ẩm CeraVe 177ml", "Mô tả",
            "Kem dưỡng da", "CeraVe", "https://res.cloudinary.com/demo/cerave.jpg",
            new BigDecimal("370000"), new BigDecimal("420000"), 5L, "177ml");

    private static final ProductResponse UNIFORM_REP = new ProductResponse(
            20L, "MAYB-MATTE-15", "Son Maybelline 15 Lover", "Mô tả",
            "Trang điểm", "Maybelline", null,
            new BigDecimal("220000"), new BigDecimal("260000"), 6L, "15 Lover");

    private static final ProductResponse SOLDOUT_REP = new ProductResponse(
            30L, "SOLDOUT-1", "Xịt khoáng Test 50ml", "Mô tả",
            "Xịt khoáng", "Avene", null,
            new BigDecimal("150000"), new BigDecimal("190000"), 7L, "50ml");

    private static final VariantSummaryResponse VARYING_SUMMARY = new VariantSummaryResponse(
            5L, "Kem dưỡng ẩm CeraVe", 2, new BigDecimal("370000"), new BigDecimal("520000"),
            List.of("177ml", "340g"));

    private static final VariantSummaryResponse MANY_LABELS_SUMMARY = new VariantSummaryResponse(
            6L, "Son kem lì Maybelline", 5, new BigDecimal("220000"), new BigDecimal("220000"),
            List.of("15 Lover", "20 Pioneer", "65 Seductress", "70 Amazonian", "80 Ruler"));

    private static final VariantSummaryResponse SOLDOUT_SUMMARY = new VariantSummaryResponse(
            7L, "Xịt khoáng Avene", 2, new BigDecimal("150000"), new BigDecimal("250000"),
            List.of("50ml", "150ml"));

    private static final StoreAvailabilityResponse IN_STOCK_STORE = new StoreAvailabilityResponse(
            1L, 1L, "OneShop Thủ Đức", new BigDecimal("370000"), true);
    private static final StoreAvailabilityResponse OUT_OF_STOCK_STORE = new StoreAvailabilityResponse(
            2L, 1L, "OneShop Thủ Đức", new BigDecimal("150000"), false);

    @Autowired
    private JwtService jwtService;

    @Autowired
    private CustomUserDetailsService userDetailsService;

    @BeforeEach
    void stubs() {
        when(productService.getActiveCategories()).thenReturn(List.of(
                new CategoryResponse(1L, "Kem dưỡng da", "", null, VisibilityStatus.ACTIVE)));
        when(productService.getActiveBrands()).thenReturn(List.of(
                new BrandResponse(1L, "CeraVe", "", null, VisibilityStatus.ACTIVE)));
        when(productService.countVisibleProductsByBrand()).thenReturn(Map.of(1L, 2L));
        when(storeService.getActiveStores()).thenReturn(List.of());
    }

    private String customerCookie() {
        String email = "variant-customer@oneshop.test";
        User user = new User();
        user.setEmail(email);
        user.setFullName("Khách");
        user.setPasswordHash("x");
        user.setRole(new Role(RoleName.CUSTOMER));
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        withId(user);
        return "ONESHOP_TOKEN=" + jwtService.generateToken(userDetailsService.loadUserByUsername(email));
    }

    @Test
    void catalogPageRendersVariantCardsAndKeepsStandaloneCardsIdentical() throws Exception {
        when(storeProductService.getChainCatalog(any(), any())).thenReturn(new PageImpl<>(List.of(
                new CatalogItemResponse(VARYING_REP, null, List.of(IN_STOCK_STORE), VARYING_SUMMARY),
                new CatalogItemResponse(UNIFORM_REP, null, List.of(IN_STOCK_STORE), MANY_LABELS_SUMMARY),
                new CatalogItemResponse(SOLDOUT_REP, null, List.of(OUT_OF_STOCK_STORE), SOLDOUT_SUMMARY),
                new CatalogItemResponse(STANDALONE, null, List.of(IN_STOCK_STORE))
        )));

        String html = get("/products", "Cookie", customerCookie()).body();

        // Varying-price variant card: line title, "Từ 370.000 ₫", "2 phân loại: 177ml, 340g", Chọn phân loại, no discount flag
        String varyingCard = cardFor(html, "/products/10");
        assertThat(varyingCard).contains("Kem dưỡng ẩm CeraVe", "2 phân loại: 177ml, 340g",
                "Chọn phân loại", "href=\"/products/10\"");
        assertThat(visibleText(varyingCard)).contains("Từ 370.000 ₫");
        assertThat(varyingCard).doesNotContain("pcard__flag", "pcard__old", "action=\"/cart/items\"", "Thêm vào giỏ");

        // Uniform-price variant card (>3 labels -> +2): representative price shown so discount flag is allowed
        String uniformCard = cardFor(html, "/products/20");
        assertThat(uniformCard).contains("Son kem lì Maybelline", "220.000 ₫",
                "5 phân loại: 15 Lover, 20 Pioneer, 65 Seductress +2", "Chọn phân loại", "pcard__flag");
        assertThat(uniformCard).doesNotContain("pcard__from", "action=\"/cart/items\"");

        // Out-of-stock variant card: Hết hàng disabled button, no Chọn phân loại
        String soldoutCard = cardFor(html, "/products/30");
        assertThat(soldoutCard).contains("Xịt khoáng Avene", "2 phân loại: 50ml, 150ml", "Hết hàng");
        assertThat(soldoutCard).doesNotContain("Chọn phân loại", "pcard__flag");

        // Standalone card: identical markup with discount flag, add-to-cart form, no variant summary
        String standaloneCard = cardFor(html, "/products/1");
        assertThat(standaloneCard).contains("Sữa rửa mặt CeraVe 88ml", "180.000 ₫", "pcard__flag",
                "action=\"/cart/items\"", "Thêm vào giỏ");
        assertThat(standaloneCard).doesNotContain("pcard__variants", "Chọn phân loại", "pcard__from");

        // Guest on /products gets "Chọn phân loại" on variant cards and "Đăng nhập để mua" on standalone cards
        String guestCatalog = get("/products").body();
        assertThat(cardFor(guestCatalog, "/products/10")).contains("Chọn phân loại").doesNotContain("Đăng nhập để mua");
        assertThat(cardFor(guestCatalog, "/products/1")).contains("Đăng nhập để mua").doesNotContain("Chọn phân loại");
    }

    @Test
    void homePageRendersVariantCardsAndKeepsStandaloneCardsIdentical() throws Exception {
        when(storeProductService.getRandomSellable(isNull(), eq(8), anyLong())).thenReturn(List.of(
                new CatalogItemResponse(VARYING_REP, null, List.of(IN_STOCK_STORE), VARYING_SUMMARY),
                new CatalogItemResponse(STANDALONE, null, List.of(IN_STOCK_STORE))
        ));

        String html = get("/", "Cookie", customerCookie()).body();

        String varyingCard = cardFor(html, "/products/10");
        assertThat(varyingCard).contains("Kem dưỡng ẩm CeraVe", "2 phân loại: 177ml, 340g",
                "Còn hàng toàn hệ thống", "Chọn phân loại", "width=\"400\"", "height=\"400\"");
        assertThat(visibleText(varyingCard)).contains("Từ 370.000 ₫");
        assertThat(varyingCard).doesNotContain("action=\"/cart/items\"", "Thêm vào giỏ");

        String standaloneCard = cardFor(html, "/products/1");
        assertThat(standaloneCard).contains("Sữa rửa mặt CeraVe 88ml", "180.000 ₫",
                "action=\"/cart/items\"", "Thêm vào giỏ");
        assertThat(standaloneCard).doesNotContain("pcard__variants", "Chọn phân loại", "pcard__from");

        // Guest also gets "Chọn phân loại" on variant cards and "Đăng nhập để mua" on standalone cards
        String guestHtml = get("/").body();
        assertThat(cardFor(guestHtml, "/products/10")).contains("Chọn phân loại").doesNotContain("Đăng nhập để mua");
        assertThat(cardFor(guestHtml, "/products/1")).contains("Đăng nhập để mua").doesNotContain("Chọn phân loại");
    }

    private static String visibleText(String html) {
        return html.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim();
    }

    private static String cardFor(String html, String productHref) {
        Matcher cards = Pattern.compile("<article\\b[^>]*class=\"pcard\"[^>]*>.*?</article>", Pattern.DOTALL)
                .matcher(html);
        while (cards.find()) {
            String card = cards.group();
            if (card.contains("href=\"" + productHref + "\"")) {
                return card;
            }
        }
        throw new AssertionError("No card found for " + productHref);
    }
}
