package com.oneshop;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.StoreAllocationService;
import com.oneshop.service.allocation.AllocationDemand;
import com.oneshop.service.allocation.AllocationFailure;
import com.oneshop.service.allocation.AllocationResult;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * P3b: several ACTIVE WAREHOUSE stores may serve DELIVERY. The source is chosen by region first, then by
 * whole-cart availability; 1 Order = 1 Fulfillment and only the chosen warehouse is locked by the caller.
 */
@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class RegionalWarehouseAllocationDatabaseIntegrationTest {

    /** NOT stocked at seed WH-HCM, so only the warehouses created by these tests can supply it. */
    private static final long PRODUCT_ID = 27L;
    private static final String NORTH_ADDRESS = "12 Tràng Tiền, Phường Tràng Tiền, Quận Hoàn Kiếm, Hà Nội";
    private static final String CENTRAL_ADDRESS = "12 Nguyễn Văn Linh, Phường Hải Châu, Quận Hải Châu, Đà Nẵng";
    private static final String SOUTH_ADDRESS = "12 Lê Lợi, Phường Bến Nghé, Quận 1, TP. Hồ Chí Minh";

    @PersistenceContext
    EntityManager entityManager;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    StoreAllocationService allocationService;
    @Autowired
    StoreRepository storeRepository;

    @BeforeEach
    void onlyOnTheTestDatabase() {
        assumeTrue(new SeedGuardV3(jdbc).isTestDatabase(), "run with an isolated oneshop test database");
    }

    /** Creates an ACTIVE WAREHOUSE inside the test transaction; seed data itself is never changed. */
    long addWarehouse(String code, String region, int quantity) {
        jdbc.update("""
                INSERT INTO stores (code, name, address, province_city, area, store_type, shipping_region,
                                    delivery_enabled, pickup_enabled, status)
                VALUES (?, ?, 'KCN kiểm thử', ?, 'KCN', 'WAREHOUSE', ?, 1, 0, 'ACTIVE')
                """, code, "Kho " + code, "Hà Nội", region);
        long id = storeRepository.findByCode(code).orElseThrow().getId();
        jdbc.update("""
                INSERT INTO store_products (store_id, product_id, price, quantity, reserved_quantity, status)
                SELECT ?, product_id, price, ?, 0, 'ACTIVE' FROM products WHERE product_id = ?
                """, id, quantity, PRODUCT_ID);
        entityManager.flush();
        entityManager.clear();
        return id;
    }

    AllocationResult preview(int quantity, String address) {
        return allocationService.preview(List.of(new AllocationDemand(PRODUCT_ID, quantity)),
                FulfillmentType.DELIVERY, null, address);
    }

    @Test
    @DisplayName("Region match wins over a larger stocked warehouse in another region")
    void regionMatchWins() {
        long north = addWarehouse("WH-P3B-N", "NORTH", 5);
        long south = addWarehouse("WH-P3B-S", "SOUTH", 100);

        AllocationResult result = preview(2, NORTH_ADDRESS);

        assertThat(result.singleStore()).isTrue();
        assertThat(result.stores().getFirst().storeId()).isEqualTo(north).isNotEqualTo(south);
    }

    @Test
    @DisplayName("Fallback goes to the nearest region that covers the WHOLE cart when the local warehouse is short")
    void fallbackWhenLocalStockIsMissing() {
        long north = addWarehouse("WH-P3B-N", "NORTH", 1);
        long central = addWarehouse("WH-P3B-C", "CENTRAL", 5);

        AllocationResult result = preview(2, NORTH_ADDRESS);

        assertThat(result.singleStore()).isTrue();
        assertThat(result.stores().getFirst().storeId()).isEqualTo(central).isNotEqualTo(north);
    }

    @Test
    @DisplayName("Nearest-region fallback also works in the opposite direction (SOUTH -> CENTRAL -> NORTH)")
    void fallbackFromSouthPrefersCentral() {
        long south = addWarehouse("WH-P3B-S", "SOUTH", 1);
        long central = addWarehouse("WH-P3B-C", "CENTRAL", 5);
        long north = addWarehouse("WH-P3B-N", "NORTH", 100);

        AllocationResult result = preview(2, SOUTH_ADDRESS);

        assertThat(result.singleStore()).isTrue();
        assertThat(result.stores().getFirst().storeId()).isEqualTo(central)
                .isNotEqualTo(south).isNotEqualTo(north);
    }

    @Test
    @DisplayName("No warehouse covers the whole cart: allocation fails without splitting the order")
    void noneAvailableFails() {
        addWarehouse("WH-P3B-N", "NORTH", 1);
        addWarehouse("WH-P3B-C", "CENTRAL", 1);

        AllocationResult result = preview(3, NORTH_ADDRESS);

        assertThat(result.success()).isFalse();
        assertThat(result.stores()).isEmpty();
        assertThat(result.failure()).isEqualTo(AllocationFailure.OUT_OF_STOCK);
    }

    @Test
    @DisplayName("One warehouse behaves exactly as before regardless of the destination region")
    void singleWarehouseBehaviourUnchanged() {
        long only = addWarehouse("WH-P3B-N", "NORTH", 5);

        assertThat(preview(2, NORTH_ADDRESS).stores().getFirst().storeId()).isEqualTo(only);
        assertThat(preview(2, CENTRAL_ADDRESS).stores().getFirst().storeId()).isEqualTo(only);
        assertThat(preview(2, SOUTH_ADDRESS).stores().getFirst().storeId()).isEqualTo(only);
    }
}
