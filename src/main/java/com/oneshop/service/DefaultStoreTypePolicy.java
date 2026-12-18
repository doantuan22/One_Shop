package com.oneshop.service;

import com.oneshop.entity.RoleName;
import com.oneshop.entity.Store;
import org.springframework.stereotype.Service;

/** Default {@link StoreTypePolicy}. See the TODO hook in {@link #storeTypeOf(Store)} for the store_type worker. */
@Service
public class DefaultStoreTypePolicy implements StoreTypePolicy {

    @Override
    public boolean allows(RoleName role, Store store) {
        if (role == null || !role.isStaff() || store == null) {
            return false;
        }
        String storeType = storeTypeOf(store);
        if (storeType == null) {
            // Tolerates store_type not existing on the branch yet: any staff role stays assignable.
            return true;
        }
        return storeType.equals(role.requiredStoreType());
    }

    @Override
    public String storeTypeOf(Store store) {
        // TODO(store_type): Store has no store_type column/field yet (added concurrently by another worker).
        // When Store#getStoreType() lands, return it here; allows() already compares it to role.requiredStoreType().
        return null;
    }
}
