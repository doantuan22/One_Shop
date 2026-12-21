package com.oneshop;

import com.oneshop.dto.response.VariantOptionResponse;
import com.oneshop.service.StoreProductService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Product lines on the real schema: picker of Product Detail and the constraints that keep a line consistent. */
@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("test")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class ProductVariantDatabaseIntegrationTest {

    private static final long ROSY_7 = 20, ORIGINAL = 21, ALOE = 22, ROSY = 24;

    @Autowired
    private StoreProductService storeProducts;
    @Autowired
    private JdbcTemplate jdbc;

    private long groupId;

    @BeforeEach
    void lipTherapyLine() {
        jdbc.update("update products set status = 'ACTIVE' where product_id in (?, ?, ?, ?)", ROSY_7, ORIGINAL, ALOE, ROSY);
        jdbc.update("update store_products set status = 'ACTIVE', quantity = 10, reserved_quantity = 0 where product_id in (?, ?, ?)",
                ORIGINAL, ALOE, ROSY);
        jdbc.update("update store_products set quantity = 0, reserved_quantity = 0 where product_id = ?", ROSY_7);
        Map<Long, List<String>> variants = new LinkedHashMap<>();
        variants.put(ORIGINAL, List.of("Original", "4.8g"));
        variants.put(ALOE, List.of("Aloe Vera", "4.8g"));
        variants.put(ROSY, List.of("Rosy Lips", "4.8g"));
        variants.put(ROSY_7, List.of("Rosy Lips", "7g"));
        groupId = ProductGroupFixtures.group(jdbc, "Lip Therapy (test)", List.of("Loại", "Dung tích"), variants);
    }

    @Test
    @DisplayName("every choice opens a real SKU: the exact combination, or the closest one when it is not sold")
    void pickerPointsAtExistingSkus() {
        var detail = storeProducts.getProductDetail(ALOE, null);

        assertThat(detail.product().groupId()).isEqualTo(groupId);
        assertThat(detail.product().variantLabel()).isEqualTo("Aloe Vera / 4.8g");
        assertThat(detail.variantOptions()).extracting(VariantOptionResponse::name).containsExactly("Loại", "Dung tích");
        var type = detail.variantOptions().get(0);
        assertThat(type.selectedLabel()).isEqualTo("Aloe Vera");
        assertThat(type.choices()).extracting(VariantOptionResponse.Choice::label)
                .containsExactly("Original", "Aloe Vera", "Rosy Lips");
        assertThat(type.choices()).extracting(VariantOptionResponse.Choice::productId)
                .containsExactly(ORIGINAL, ALOE, ROSY);
        assertThat(type.choices()).allMatch(VariantOptionResponse.Choice::exact)
                .allMatch(VariantOptionResponse.Choice::inStock);
        var size = detail.variantOptions().get(1);
        assertThat(size.choices().get(1).label()).isEqualTo("7g");
        assertThat(size.choices().get(1).productId()).isEqualTo(ROSY_7);
        assertThat(size.choices().get(1).exact()).as("no Aloe Vera 7g").isFalse();
        assertThat(size.choices().get(1).inStock()).isFalse();

        assertThat(storeProducts.getProductDetail(ROSY, null).variantOptions().get(1).choices().get(1).exact()).isTrue();
    }

    @Test
    @DisplayName("hidden variants disappear; a SKU left alone or without a line has no picker")
    void hiddenVariantsAreNotOffered() {
        jdbc.update("update products set status = 'HIDDEN' where product_id in (?, ?)", ROSY, ROSY_7);
        assertThat(storeProducts.getProductDetail(ALOE, null).variantOptions().get(0).choices())
                .extracting(VariantOptionResponse.Choice::label).containsExactly("Original", "Aloe Vera");
        jdbc.update("update products set status = 'HIDDEN' where product_id = ?", ORIGINAL);
        assertThat(storeProducts.getProductDetail(ALOE, null).variantOptions()).isEmpty();
        assertThat(storeProducts.getProductDetail(1L, null).variantOptions()).isEmpty();
        assertThat(storeProducts.getProductDetail(1L, null).product().groupId()).isNull();
    }

    @Test
    @DisplayName("the database refuses a duplicate combination, a half-filled variant and a value of another option")
    void constraints() {
        String key = jdbc.queryForObject("select variant_key from products where product_id = ?", String.class, ALOE);
        assertThatThrownBy(() -> jdbc.update("update products set variant_key = ? where product_id = ?", key, ROSY))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("UQ_products_group_variant");
        assertThatThrownBy(() -> jdbc.update("update products set group_id = ? where product_id = 1", groupId))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("CK_products_variant");
        Long size = jdbc.queryForObject("select option_id from product_options where group_id = ? and sort_order = 1", Long.class, groupId);
        Long type = jdbc.queryForObject("select min(v.value_id) from product_option_values v join product_options o using (option_id) where o.group_id = ? and o.sort_order = 0", Long.class, groupId);
        assertThatThrownBy(() -> jdbc.update("update product_variant_values set value_id = ? where product_id = ? and option_id = ?", type, ALOE, size))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("FK_product_variant_values_value");
    }
}
