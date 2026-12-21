package com.oneshop;

import com.oneshop.dto.request.ProductGroupRequest;
import com.oneshop.dto.request.ProductGroupRequest.*;
import com.oneshop.dto.request.ProductRequest;
import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.VariantDisplayType;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.service.ProductService;
import com.oneshop.service.variant.ProductGroupService;
import jakarta.persistence.EntityManager;
import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("test")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class ProductGroupServiceDatabaseIntegrationTest {
    @Autowired ProductGroupService groups;
    @Autowired ProductService catalog;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    private Long id, type, original, aloe;

    @BeforeEach
    void setup() {
        id = groups.create(line("Dưỡng môi P2"));
        type = groups.saveOption(id, null, option("Loại", null));
        original = groups.saveValue(id, type, null, new Value("Original", null, 0));
        aloe = groups.saveValue(id, type, null, new Value("Aloe", "#00aAbb", 1));
    }

    private ProductGroupRequest line(String name) {
        return new ProductGroupRequest(name, 2L, 7L, " Mô tả ");
    }

    private Option option(String name, String initial) {
        return new Option(name, VariantDisplayType.TEXT, 0, initial);
    }

    private Variant variant(String name, Long... ids) {
        return new Variant(name, List.of(ids), "P2-NEW", BigDecimal.TEN, BigDecimal.TEN, ProductStatus.ACTIVE);
    }

    private void pair() {
        groups.attach(id, 21L, variant("Bản gốc", original));
        groups.attach(id, 22L, variant("Lô hội", aloe));
    }

    private void sync() {
        em.flush();
        em.clear();
    }

    private void rejected(String field, ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(BadRequestException.class,
                ex -> assertThat(ex.getField()).isEqualTo(field));
    }

    @Test
    void searchCountPagingAndPropagateCategoryBrand() {
        pair();
        groups.create(line("Dưỡng môi P2 khác"));
        sync();
        var page = groups.list("duong moi P2", PageRequest.of(1, 1));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).hasSize(1);
        for (String search : List.of("P2 lo hoi", "lip-orig-48", "ban goc")) {
            assertThat(groups.list(search, PageRequest.of(0, 20)).getContent()).singleElement().satisfies(s -> {
                assertThat(s.id()).isEqualTo(id);
                assertThat(s.count()).isEqualTo(2);
            });
        }
        groups.update(id, new ProductGroupRequest("Dòng mới", 1L, 1L, " Thử "));
        sync();
        assertThat(groups.detail(id).description()).isEqualTo("Thử");
        for (Long p : List.of(21L, 22L)) {
            var product = catalog.getProductForAdmin(p);
            assertThat(product.categoryId()).isEqualTo(1);
            assertThat(product.brandId()).isEqualTo(1);
        }
    }

    @Test
    void addReorderRenameChangeAndRemoveOption() {
        pair();
        Long size = groups.saveOption(id, null, option("Dung tích", "5ml"));
        Long large = groups.saveValue(id, size, null, new Value("10ml", null, 2));
        sync();
        assertThat(groups.detail(id).variants()).allMatch(v -> v.valueIds().size() == 2 && v.label().endsWith(" / 5ml"));
        groups.changeValues(id, 21L, variant("Bản lớn", large, original));
        groups.saveOption(id, size, new Option("Cỡ", VariantDisplayType.IMAGE, -1, null));
        groups.saveValue(id, type, original, new Value("Gốc", "#112233", 5));
        sync();
        var line = groups.detail(id);
        assertThat(line.options().getFirst().name()).isEqualTo("Cỡ");
        assertThat(line.options().get(1).values().getFirst().id()).isEqualTo(aloe);
        assertThat(line.variants().getFirst().label()).isEqualTo("10ml / Gốc");
        assertThat(line.variants().getFirst().name()).isEqualTo("Bản lớn");
        assertThat(jdbc.queryForObject("select variant_key from products where product_id=21", String.class))
                .isEqualTo(original + "-" + large);
        groups.removeOption(id, size);
        sync();
        assertThat(groups.detail(id).variants().getFirst().label()).isEqualTo("Gốc");
        assertThat(jdbc.queryForObject("select variant_key from products where product_id=21", String.class))
                .isEqualTo(original.toString());
        assertThat(jdbc.queryForObject("select count(*) from product_option_values where option_id=?", Integer.class, size)).isZero();
    }

    @Test
    void detachAndDissolvePreserveOrderedSkuAndSnapshot() {
        pair();
        groups.detach(id, 22L);
        sync();
        assertThat(catalog.getProductForAdmin(22L).groupId()).isNull();
        assertThat(groups.detail(id).variants()).hasSize(1);
        String sql = "select i.product_name from order_items i join store_products s using(store_product_id) "
                + "where i.order_item_id=9 and s.product_id=21";
        String before = jdbc.queryForObject(sql, String.class);
        groups.dissolve(id);
        sync();
        assertThat(catalog.getProductForAdmin(21L).groupId()).isNull();
        assertThat(jdbc.queryForObject(sql, String.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from product_variant_values where product_id in (21,22)", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from product_options where group_id=?", Integer.class, id)).isZero();
        assertThatThrownBy(() -> groups.detail(id)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createComposesNameAndReusesCatalogRules() {
        groups.saveOption(id, null, new Option("Cỡ", VariantDisplayType.COLOR, -1, "5ml"));
        Long small = groups.detail(id).options().getFirst().values().getFirst().id();
        Long p = groups.createVariant(id, variant(" ", aloe, small));
        sync();
        var created = catalog.getProductForAdmin(p);
        assertThat(created.name()).isEqualTo("Dưỡng môi P2 5ml Aloe");
        assertThat(created.variantLabel()).isEqualTo("5ml / Aloe");
        assertThat(created.price()).isEqualByComparingTo("10");
        assertThat(created.originalPrice()).isEqualByComparingTo("10");
        rejected("sku", () -> groups.createVariant(id, variant("", original, small)));
        rejected("price", () -> groups.createVariant(id, new Variant("", List.of(original, small), "P2-BAD",
                BigDecimal.ZERO, null, ProductStatus.ACTIVE)));
        rejected("originalPrice", () -> groups.createVariant(id, new Variant("", List.of(original, small), "P2-BAD",
                BigDecimal.TEN, BigDecimal.ONE, ProductStatus.ACTIVE)));
        rejected("name", () -> groups.createVariant(id, variant(created.name(), original, small)));
        rejected("valueIds", () -> groups.createVariant(id, variant("Tên", aloe, small)));
        rejected("valueIds", () -> groups.createVariant(id, variant("Tên", original, aloe)));
        rejected("valueIds", () -> groups.createVariant(id, variant("Tên", original)));
        rejected("valueIds", () -> groups.createVariant(id, variant("Tên", original, -1L)));
    }

    @Test
    void rejectAttachConflictsAndDuplicateChanges() {
        pair();
        rejected("productId", () -> groups.attach(id, 21L, variant("Tên", original)));
        Long differentBrand = groups.create(new ProductGroupRequest("Khác hãng", 2L, 1L, null));
        Long differentCategory = groups.create(new ProductGroupRequest("Khác loại", 1L, 7L, null));
        rejected("productId", () -> groups.attach(differentBrand, 23L, variant("Tên", original)));
        rejected("productId", () -> groups.attach(differentCategory, 23L, variant("Tên", original)));
        rejected("valueIds", () -> groups.attach(id, 23L, variant("Tên", original)));
        rejected("valueIds", () -> groups.changeValues(id, 21L, variant("Tên", aloe)));
        rejected("name", () -> groups.changeValues(id, 21L, variant("Lô hội", original)));
        Long extra = groups.saveValue(id, type, null, new Value("Khác", null, 2));
        rejected("name", () -> groups.attach(id, 23L, variant("BẢN GỐC", extra)));
        rejected("name", () -> groups.attach(id, 23L, variant("", extra)));
        assertThatThrownBy(() -> groups.detach(id, 23L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void groupedSkuCannotOverrideLineOrDuplicateName() {
        pair();
        sync();
        ProductRequest request = new ProductRequest();
        request.setSku(catalog.getProductForAdmin(21L).sku());
        request.setPrice(BigDecimal.TEN);
        request.setName("Lô hội");
        request.setCategoryId(1L);
        request.setBrandId(7L);
        rejected("categoryId", () -> catalog.updateProduct(21L, request));
        request.setCategoryId(2L);
        request.setBrandId(1L);
        rejected("brandId", () -> catalog.updateProduct(21L, request));
        request.setBrandId(7L);
        rejected("name", () -> catalog.updateProduct(21L, request));
        request.setName("Tên mới");
        assertThat(catalog.updateProduct(21L, request).name()).isEqualTo("Tên mới");
    }

    @Test
    void rejectMissingInitialLastOptionCollisionsInUseAndFourthOption() {
        pair();
        rejected("initialValue", () -> groups.saveOption(id, null, option("Cỡ", " ")));
        rejected("initialValue", () -> groups.saveOption(id, null, option("Cỡ", "x".repeat(81))));
        rejected("optionId", () -> groups.removeOption(id, type));
        rejected("valueId", () -> groups.removeValue(id, type, original));
        groups.saveOption(id, null, option("Cỡ", "5ml"));
        rejected("optionId", () -> groups.removeOption(id, type));
        groups.saveOption(id, null, option("Màu", "Xanh"));
        rejected("name", () -> groups.saveOption(id, null, option("Thứ tư", "A")));
    }

    @Test
    void validateLengthsColorAndOwnership() {
        rejected("name", () -> groups.create(line("x".repeat(256))));
        rejected("name", () -> groups.create(line(" ")));
        rejected("name", () -> groups.saveOption(id, null, option("x".repeat(51), null)));
        rejected("label", () -> groups.saveValue(id, type, null, new Value("x".repeat(81), null, 0)));
        rejected("colorHex", () -> groups.saveValue(id, type, null, new Value("X", "#xyz", 0)));
        groups.update(id, line("x".repeat(255)));
        rejected("name", () -> groups.createVariant(id, variant("", aloe)));
        Long other = groups.create(line("Khác"));
        rejected("valueIds", () -> groups.attach(other, 21L, variant("Tên", aloe)));
        assertThatThrownBy(() -> groups.removeOption(other, type)).isInstanceOf(ResourceNotFoundException.class);
        groups.removeValue(id, type, aloe);
        sync();
        assertThat(groups.detail(id).options().getFirst().values()).hasSize(1);
    }

    @Test
    void databaseCombinationConflictIsFieldError() {
        groups.attach(id, 21L, variant("Gốc", original));
        // Simulate a competing key invisible to the already loaded Product in the first-level cache.
        jdbc.update("update products set variant_key=? where product_id=21", aloe.toString());
        rejected("valueIds", () -> groups.attach(id, 22L, variant("Lô hội", aloe)));
    }

    @Test
    void duplicateLineIsNameError() {
        rejected("name", () -> groups.create(line("Dưỡng môi P2")));
    }

    @Test
    void duplicateOptionIsNameError() {
        rejected("name", () -> groups.saveOption(id, null, option("LOẠI", null)));
    }

    @Test
    void duplicateValueIsLabelError() {
        rejected("label", () -> groups.saveValue(id, type, null, new Value("aloe", null, 0)));
    }
}
