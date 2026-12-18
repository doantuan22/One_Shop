package com.oneshop.service;

import com.oneshop.entity.RoleName;
import com.oneshop.entity.Store;

/**
 * Small bridge that validates a staff {@link RoleName} against the Store's {@code store_type}:
 * {@code WAREHOUSE_*} roles may only be assigned to a {@code WAREHOUSE}, {@code STORE_*} roles only to a
 * {@code RETAIL_STORE}.
 *
 * <p>{@link #storeTypeOf(Store)} is the explicitly marked hook for the {@code store_type} column that another worker
 * is adding to the schema and the {@link Store} entity. Until that value exists it returns {@code null}, which means
 * "type not modelled yet" and tolerates the missing field instead of failing every assignment.
 */
public interface StoreTypePolicy {

    /**
     * Whether {@code role} may be assigned to {@code store}. A non-staff role is never assignable.
     *
     * <p>TODO(store_type): once {@link Store#getStoreType()} exists (WAREHOUSE / RETAIL_STORE), {@link #storeTypeOf}
     * returns that value and this method enforces {@code role.requiredStoreType().equals(storeType)}.
     */
    boolean allows(RoleName role, Store store);

    /**
     * Store type of the given Store, or {@code null} while {@code store_type} is not yet part of the Store entity.
     * Hook point for the store_type worker: replace the body with {@code return store.getStoreType();}.
     */
    String storeTypeOf(Store store);
}
