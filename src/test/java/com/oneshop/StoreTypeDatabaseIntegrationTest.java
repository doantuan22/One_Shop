package com.oneshop;

import com.oneshop.dto.request.StoreRequest;
import com.oneshop.dto.response.StoreResponse;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreType;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.StoreService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class StoreTypeDatabaseIntegrationTest {

    @Autowired
    private StoreRepository storeRepository;

    @Autowired
    private StoreService storeService;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("WH-HCM is seeded as WAREHOUSE with delivery enabled and pickup disabled")
    void warehouseWhHcmIsSeeded() {
        Store warehouse = storeRepository.findByCode("WH-HCM").orElseThrow();
        assertThat(warehouse.getStoreType()).isEqualTo(StoreType.WAREHOUSE);
        assertThat(warehouse.getShippingRegion()).isEqualTo("SOUTH");
        assertThat(warehouse.isDeliveryEnabled()).isTrue();
        assertThat(warehouse.isPickupEnabled()).isFalse();
        assertThat(warehouse.isActive()).isTrue();
    }

    @Test
    @DisplayName("Database enforces store_type and WAREHOUSE flag constraints")
    void databaseEnforcesStoreTypeChecks() {
        assertThatThrownBy(() -> jdbc.update(
                "insert into stores (code, name, address, province_city, area, delivery_enabled, pickup_enabled, status, store_type) "
                        + "values ('WH-BAD-1', 'Bad WH', '123', 'HCM', 'Q1', 1, 1, 'ACTIVE', 'WAREHOUSE')"))
                .matches(MySqlFixtures::isCheckViolation);

        assertThatThrownBy(() -> jdbc.update(
                "insert into stores (code, name, address, province_city, area, delivery_enabled, pickup_enabled, status, store_type) "
                        + "values ('WH-BAD-2', 'Bad WH 2', '123', 'HCM', 'Q1', 0, 0, 'ACTIVE', 'WAREHOUSE')"))
                .matches(MySqlFixtures::isCheckViolation);

        assertThatThrownBy(() -> jdbc.update(
                "insert into stores (code, name, address, province_city, area, delivery_enabled, pickup_enabled, status, store_type) "
                        + "values ('WH-BAD-3', 'Bad Type', '123', 'HCM', 'Q1', 1, 1, 'ACTIVE', 'HUB')"))
                .matches(MySqlFixtures::isCheckViolation);
    }

    @Test
    @DisplayName("Store finder and client store selection list only RETAIL_STORE, never WAREHOUSE")
    void storeFinderExcludesWarehouse() {
        Long whId = storeRepository.findByCode("WH-HCM").orElseThrow().getId();

        assertThat(storeService.findStores(null, null))
                .extracting(StoreResponse::code)
                .doesNotContain("WH-HCM")
                .contains("OS-THUDUC", "OS-HAICHAU");
        assertThat(storeService.getActiveStores())
                .extracting(StoreResponse::code)
                .doesNotContain("WH-HCM");
        assertThat(storeService.getAreas("TP. Hồ Chí Minh"))
                .doesNotContain("Bình Tân");
        assertThat(storeService.findSelectableStore(whId)).isEmpty();
        assertThat(storeService.getAllStores())
                .extracting(StoreResponse::code)
                .contains("WH-HCM");
    }

    @Test
    @DisplayName("Creating a WAREHOUSE via StoreService normalizes deliveryEnabled=true and pickupEnabled=false")
    void creatingWarehouseEnforcesFlags() {
        StoreRequest req = new StoreRequest();
        req.setCode("WH-HN");
        req.setName("Kho tổng Hà Nội");
        req.setAddress("10 Giải Phóng");
        req.setProvinceCity("Hà Nội");
        req.setArea("Hai Bà Trưng");
        req.setStoreType(StoreType.WAREHOUSE);
        req.setShippingRegion("NORTH");
        req.setDeliveryEnabled(false);
        req.setPickupEnabled(true);
        req.setStatus(ActiveStatus.ACTIVE);

        StoreResponse created = storeService.createStore(req);
        assertThat(created.storeType()).isEqualTo(StoreType.WAREHOUSE);
        assertThat(created.shippingRegion()).isEqualTo("NORTH");
        assertThat(created.deliveryEnabled()).isTrue();
        assertThat(created.pickupEnabled()).isFalse();
    }
}
