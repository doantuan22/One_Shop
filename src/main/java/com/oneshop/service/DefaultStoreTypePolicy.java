package com.oneshop.service;

import com.oneshop.entity.RoleName;
import com.oneshop.entity.Store;
import org.springframework.stereotype.Service;

/** Default {@link StoreTypePolicy}. */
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
        return store.getStoreType() == null ? null : store.getStoreType().name();
    }
}
