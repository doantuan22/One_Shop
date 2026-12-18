package com.oneshop;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreType;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.StoreAllocationService;
import com.oneshop.service.allocation.AllocationDemand;
import com.oneshop.service.allocation.AllocationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class StoreAllocationPolicyDatabaseIntegrationTest {

    @Autowired
    private StoreAllocationService storeAllocationService;

    @Autowired
    private StoreRepository storeRepository;

    @Test
    void deliverySelectsWarehouseOnlyAndRejectsRetailOnlySku() {
        Store wh = storeRepository.findByCode("WH-HCM").orElseThrow();
        assertThat(wh.getStoreType()).isEqualTo(StoreType.WAREHOUSE);

        // Product 12 is stocked at both WH-HCM and retail stores; delivery must pick WH-HCM.
        AllocationResult delivery = storeAllocationService.preview(
                List.of(new AllocationDemand(12L, 2)), FulfillmentType.DELIVERY, null, "12 Võ Văn Ngân");
        assertThat(delivery.success()).isTrue();
        assertThat(delivery.singleStore()).isTrue();
        assertThat(delivery.stores().getFirst().storeId()).isEqualTo(wh.getId());

        // Product 27 is only stocked at retail store OS-QUAN7, never in WH-HCM -> delivery must fail.
        AllocationResult retailOnly = storeAllocationService.preview(
                List.of(new AllocationDemand(27L, 1)), FulfillmentType.DELIVERY, null, "12 Võ Văn Ngân");
        assertThat(retailOnly.success()).isFalse();
        assertThat(retailOnly.stores()).isEmpty();
    }

    @Test
    void pickupListsRetailStoresOnlyAndRejectsWarehouse() {
        Store wh = storeRepository.findByCode("WH-HCM").orElseThrow();

        List<Store> pickupStores = storeAllocationService.pickupStoresCovering(
                List.of(new AllocationDemand(12L, 1)));
        assertThat(pickupStores).isNotEmpty();
        assertThat(pickupStores).allMatch(s -> s.isRetailStore() && s.isPickupEnabled());
        assertThat(pickupStores).extracting(Store::getCode).doesNotContain("WH-HCM", "OS-HOANKIEM", "OS-HAICHAU");

        AllocationResult pickupAtWh = storeAllocationService.preview(
                List.of(new AllocationDemand(12L, 1)), FulfillmentType.STORE_PICKUP, wh.getId(), null);
        assertThat(pickupAtWh.success()).isFalse();
    }
}
