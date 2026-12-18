package com.oneshop;

import com.oneshop.entity.RoleName;
import com.oneshop.entity.Store;
import com.oneshop.service.DefaultStoreTypePolicy;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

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

    @Disabled("Store#getStoreType()/store_type column is being added by another worker; enable once it lands on the branch")
    @Test
    void assignmentRejectsWarehouseRoleOnRetailStoreThroughTheStoreEntity() {
        // TODO(store_type): build a Store with getStoreType() == RETAIL_STORE / WAREHOUSE once the entity field exists,
        // then assert the default StoreTypePolicy and AdminStaffAssignmentService reject WAREHOUSE_* on RETAIL_STORE
        // and STORE_* on WAREHOUSE. The comparison is already implemented in DefaultStoreTypePolicy.allows().
        fail("Enable once Store#getStoreType() and the store_type DDL/seed land on the branch");
    }
}
