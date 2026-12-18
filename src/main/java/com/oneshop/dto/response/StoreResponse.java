package com.oneshop.dto.response;

import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.StoreType;

/** Store Finder & Admin view of a Store / Warehouse. */
public record StoreResponse(Long id, String code, String name, String address, String provinceCity, String area,
                            String phone, String openingHours, boolean deliveryEnabled, boolean pickupEnabled,
                            ActiveStatus status, StoreType storeType, String shippingRegion) {

    public StoreResponse(Long id, String code, String name, String address, String provinceCity, String area,
                         String phone, String openingHours, boolean deliveryEnabled, boolean pickupEnabled,
                         ActiveStatus status) {
        this(id, code, name, address, provinceCity, area, phone, openingHours, deliveryEnabled, pickupEnabled,
                status, StoreType.RETAIL_STORE, null);
    }
}
