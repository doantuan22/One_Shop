package com.oneshop.service.allocation;

import com.oneshop.config.CheckoutProperties;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.Brand;
import com.oneshop.entity.Category;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Product;
import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreType;
import com.oneshop.entity.VisibilityStatus;
import com.oneshop.repository.CheckoutOfferRow;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.service.impl.StoreAllocationServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pure unit tests for StoreType-scoped DeliveryServiceAreaPolicy and single-source StoreAllocationServiceImpl locking.
 */
@ExtendWith(MockitoExtension.class)
class DeliveryServiceAreaPolicyAndAllocationLockUnitTest {

    @Mock
    private StoreProductRepository storeProductRepository;

    private static Store store(Long id, String code, StoreType type, boolean delivery, boolean pickup) {
        Store store = new Store();
        ReflectionTestUtils.setField(store, "id", id);
        store.setCode(code);
        store.setName(code);
        store.setAddress("addr");
        store.setProvinceCity("TP.HCM");
        store.setArea("Thủ Đức");
        store.setStoreType(type);
        store.setDeliveryEnabled(delivery);
        store.setPickupEnabled(pickup);
        store.setStatus(ActiveStatus.ACTIVE);
        return store;
    }

    private static StoreProduct storeProduct(Long id, Store store, Product product, int qty) {
        StoreProduct sp = new StoreProduct();
        ReflectionTestUtils.setField(sp, "id", id);
        sp.setStore(store);
        sp.setProduct(product);
        sp.setQuantity(qty);
        sp.setReservedQuantity(0);
        sp.setStatus(ActiveStatus.ACTIVE);
        return sp;
    }

    private static Product activeProduct(Long id) {
        Category cat = new Category();
        cat.setStatus(VisibilityStatus.ACTIVE);
        Brand brand = new Brand();
        brand.setStatus(VisibilityStatus.ACTIVE);
        Product p = new Product();
        ReflectionTestUtils.setField(p, "id", id);
        p.setSku("SKU-" + id);
        p.setName("Prod " + id);
        p.setPrice(BigDecimal.valueOf(100000));
        p.setCategory(cat);
        p.setBrand(brand);
        p.setStatus(ProductStatus.ACTIVE);
        return p;
    }

    @Test
    void deliveryAreaPolicyAllowsOnlyActiveDeliveryEnabledWarehouse() {
        CheckoutProperties props = new CheckoutProperties();
        DeliveryServiceAreaPolicy policy = new DeliveryServiceAreaPolicy(props);

        Store warehouse = store(7L, "WH-HCM", StoreType.WAREHOUSE, true, false);
        Store retail = store(1L, "OS-THUDUC", StoreType.RETAIL_STORE, true, true);
        Store inactiveWh = store(8L, "WH-OLD", StoreType.WAREHOUSE, true, false);
        inactiveWh.setStatus(ActiveStatus.INACTIVE);

        assertThat(policy.canServe(warehouse, "123 Lê Lợi")).isTrue();
        assertThat(policy.canServe(retail, "123 Lê Lợi")).isFalse();
        assertThat(policy.canServe(inactiveWh, "123 Lê Lợi")).isFalse();
    }

    @Test
    void allocateForUpdateLocksOnlyChosenWarehouseRowsNeverAllCandidateStores() throws Exception {
        CheckoutProperties props = new CheckoutProperties();
        DeliveryServiceAreaPolicy policy = new DeliveryServiceAreaPolicy(props);
        StoreAllocationServiceImpl service = new StoreAllocationServiceImpl(storeProductRepository, policy,
                new AddressCatalogue());

        Store wh = store(7L, "WH-HCM", StoreType.WAREHOUSE, true, false);
        Product p1 = activeProduct(1L);
        StoreProduct spWh = storeProduct(48L, wh, p1, 20);

        when(storeProductRepository.findCheckoutOfferRowsByProductIds(List.of(1L))).thenReturn(List.of(
                new CheckoutOfferRow(10L, 1L, StoreType.RETAIL_STORE, true, true, "SOUTH", false, null, 1L, 50),
                new CheckoutOfferRow(48L, 7L, StoreType.WAREHOUSE, true, false, "SOUTH", false, null, 1L, 20)));
        when(storeProductRepository.findByStoreIdAndProductIdInForUpdate(7L, List.of(1L)))
                .thenReturn(List.of(spWh));

        LockedAllocation locked = service.allocateForUpdate(
                List.of(new AllocationDemand(1L, 2)), FulfillmentType.DELIVERY, null, "12 Võ Văn Ngân");

        assertThat(locked.result().success()).isTrue();
        assertThat(locked.result().stores()).hasSize(1);
        assertThat(locked.result().stores().getFirst().storeId()).isEqualTo(7L);
        assertThat(locked.lockedStoreProducts()).containsOnlyKeys(48L);
        verify(storeProductRepository).findByStoreIdAndProductIdInForUpdate(7L, List.of(1L));
        verify(storeProductRepository, never()).findAllByIdForUpdate(anyCollection());
        verify(storeProductRepository, never()).findCheckoutCandidateIdsByProductIds(anyCollection());
    }
}
