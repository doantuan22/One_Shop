package com.oneshop;

import com.oneshop.entity.RoleName;
import com.oneshop.entity.Store;
import com.oneshop.service.DefaultStoreTypePolicy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** P0 role restructure: role model and the RoleName ↔ store_type compatibility hook. */
class StoreTypeCompatibilityTest {

    @Test
    void roleModelHasSevenRolesAndTheLegacyStaffRoleIsGone() {
        assertThat(RoleName.values()).containsExactlyInAnyOrder(RoleName.CUSTOMER, RoleName.ADMIN,
                RoleName.WAREHOUSE_MANAGER, RoleName.WAREHOUSE_STAFF, RoleName.STORE_MANAGER,
                RoleName.STORE_STAFF, RoleName.CS_AGENT);
        assertThat(RoleName.staffRoles()).containsExactlyInAnyOrder(RoleName.WAREHOUSE_MANAGER,
                RoleName.WAREHOUSE_STAFF, RoleName.STORE_MANAGER, RoleName.STORE_STAFF);
        assertThat(RoleName.selectable()).doesNotContain(RoleName.CS_AGENT).contains(RoleName.STORE_STAFF);
        assertThat(RoleName.isStaffAuthority("ROLE_STORE_STAFF")).isTrue();
        assertThat(RoleName.isStaffAuthority("ROLE_CS_AGENT")).isFalse();
        assertThat(RoleName.WAREHOUSE_MANAGER.requiredStoreType()).isEqualTo("WAREHOUSE");
        assertThat(RoleName.STORE_STAFF.requiredStoreType()).isEqualTo("RETAIL_STORE");
    }

    @Test
    void missingStoreTypeIsToleratedUntilTheColumnLands() {
        DefaultStoreTypePolicy policy = new DefaultStoreTypePolicy();
        Store store = new Store();
        assertThat(policy.storeTypeOf(store)).isNull();
        assertThat(policy.allows(RoleName.WAREHOUSE_MANAGER, store)).isTrue();
        assertThat(policy.allows(RoleName.WAREHOUSE_STAFF, store)).isTrue();
        assertThat(policy.allows(RoleName.STORE_MANAGER, store)).isTrue();
        assertThat(policy.allows(RoleName.STORE_STAFF, store)).isTrue();
        assertThat(policy.allows(RoleName.CUSTOMER, store)).isFalse();
        assertThat(policy.allows(RoleName.ADMIN, store)).isFalse();
        assertThat(policy.allows(RoleName.CS_AGENT, store)).isFalse();
    }

    @Test
    void roleMustMatchStoreTypeWhenTheHookReturnsAType() {
        Store store = new Store();
        DefaultStoreTypePolicy retail = new DefaultStoreTypePolicy() {
            @Override public String storeTypeOf(Store ignored) { return "RETAIL_STORE"; }
        };
        DefaultStoreTypePolicy warehouse = new DefaultStoreTypePolicy() {
            @Override public String storeTypeOf(Store ignored) { return "WAREHOUSE"; }
        };
        assertThat(retail.allows(RoleName.STORE_STAFF, store)).isTrue();
        assertThat(retail.allows(RoleName.STORE_MANAGER, store)).isTrue();
        assertThat(retail.allows(RoleName.WAREHOUSE_STAFF, store)).isFalse();
        assertThat(retail.allows(RoleName.WAREHOUSE_MANAGER, store)).isFalse();
        assertThat(warehouse.allows(RoleName.WAREHOUSE_STAFF, store)).isTrue();
        assertThat(warehouse.allows(RoleName.WAREHOUSE_MANAGER, store)).isTrue();
        assertThat(warehouse.allows(RoleName.STORE_STAFF, store)).isFalse();
    }

    @Test
    void assignmentRejectsWarehouseRoleOnRetailStoreThroughTheStoreEntity() {
        DefaultStoreTypePolicy policy = new DefaultStoreTypePolicy();
        Store retail = new Store();
        retail.setStoreType(com.oneshop.entity.StoreType.RETAIL_STORE);
        Store warehouse = new Store();
        warehouse.setStoreType(com.oneshop.entity.StoreType.WAREHOUSE);
        assertThat(policy.allows(RoleName.WAREHOUSE_STAFF, retail)).isFalse();
        assertThat(policy.allows(RoleName.STORE_MANAGER, warehouse)).isFalse();
        assertThat(policy.allows(RoleName.WAREHOUSE_MANAGER, warehouse)).isTrue();
        assertThat(policy.allows(RoleName.STORE_STAFF, retail)).isTrue();
    }
}
