package com.oneshop;

import com.oneshop.entity.InventoryMovementType;
import com.oneshop.entity.StockTransferStatus;
import com.oneshop.entity.StoreProduct;
import com.oneshop.repository.StockTransferItemRepository;
import com.oneshop.repository.StockTransferRepository;
import com.oneshop.repository.StoreProductRepository;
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
class StockTransferDatabaseIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StoreProductRepository storeProductRepository;

    @Autowired
    private StockTransferRepository stockTransferRepository;

    @Autowired
    private StockTransferItemRepository stockTransferItemRepository;

    @Test
    @DisplayName("store_products exposes min_stock/max_stock defaults and CHECK constraints")
    void storeProductMinMaxColumnsAndChecksWork() {
        StoreProduct sp = storeProductRepository.findAll().getFirst();
        assertThat(sp.getMinStock()).isEqualTo(5);
        assertThat(sp.getMaxStock()).isNull();

        assertThatThrownBy(() -> jdbc.update(
                "update store_products set min_stock = -1 where store_product_id = ?", sp.getId()))
                .matches(MySqlFixtures::isCheckViolation);

        assertThatThrownBy(() -> jdbc.update(
                "update store_products set min_stock = 10, max_stock = 5 where store_product_id = ?", sp.getId()))
                .matches(MySqlFixtures::isCheckViolation);
    }

    @Test
    @DisplayName("stock_transfers and stock_transfer_items enforce status, four-eyes, distinct stores and positive qty CHECKs")
    void stockTransferDdlAndCheckConstraintsWork() {
        assertThat(stockTransferRepository.count()).isZero();
        assertThat(stockTransferItemRepository.count()).isZero();
        assertThat(StockTransferStatus.values()).containsExactly(
                StockTransferStatus.DRAFT,
                StockTransferStatus.IN_TRANSIT,
                StockTransferStatus.RECEIVED,
                StockTransferStatus.CANCELLED);
        assertThat(InventoryMovementType.values()).contains(
                InventoryMovementType.TRANSFER_OUT,
                InventoryMovementType.TRANSFER_IN);

        // Same from_store and to_store rejected
        assertThatThrownBy(() -> jdbc.update(
                "insert into stock_transfers(from_store_id, to_store_id, status, created_by) values (7, 7, 'DRAFT', 11)"))
                .matches(MySqlFixtures::isCheckViolation);

        // Invalid status rejected
        assertThatThrownBy(() -> jdbc.update(
                "insert into stock_transfers(from_store_id, to_store_id, status, created_by) values (7, 1, 'PENDING', 11)"))
                .matches(MySqlFixtures::isCheckViolation);

        // Four-eyes: approved_by == created_by rejected at DB level
        assertThatThrownBy(() -> jdbc.update(
                "insert into stock_transfers(from_store_id, to_store_id, status, created_by, approved_by, approved_at) "
                        + "values (7, 1, 'DRAFT', 11, 11, CURRENT_TIMESTAMP(6))"))
                .matches(MySqlFixtures::isCheckViolation);

        // Valid DRAFT row + invalid item qty <= 0 rejected
        long transferId = MySqlFixtures.insert(jdbc,
                "insert into stock_transfers(from_store_id, to_store_id, status, created_by) values (7, 1, 'DRAFT', 11)");
        assertThatThrownBy(() -> jdbc.update(
                "insert into stock_transfer_items(transfer_id, product_id, quantity) values (?, 1, 0)", transferId))
                .matches(MySqlFixtures::isCheckViolation);

        // inventory_movements accepts TRANSFER_OUT (<0) and TRANSFER_IN (>0) only with matching sign and staff_id
        long spId = jdbc.queryForObject(
                "select store_product_id from store_products where store_id = 7 and product_id = 1", Long.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into inventory_movements(store_product_id, type, quantity_change, quantity_before, quantity_after, staff_id) "
                        + "values (?, 'TRANSFER_OUT', 5, 100, 105, 11)", spId))
                .matches(MySqlFixtures::isCheckViolation);
        assertThatThrownBy(() -> jdbc.update(
                "insert into inventory_movements(store_product_id, type, quantity_change, quantity_before, quantity_after, staff_id) "
                        + "values (?, 'TRANSFER_IN', -5, 100, 95, 11)", spId))
                .matches(MySqlFixtures::isCheckViolation);
    }
}
