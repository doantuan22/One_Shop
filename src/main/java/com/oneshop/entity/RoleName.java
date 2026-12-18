package com.oneshop.entity;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Values of {@code roles.name}. Spring Security authorities add the {@code ROLE_} prefix.
 *
 * <p>P0 role restructure: the old {@code STAFF} role was migrated to {@code STORE_STAFF}. Warehouse roles work in
 * {@code /warehouse/**}, store roles in {@code /store/**}; {@code CS_AGENT} is reserved for P2 and stays inactive.
 */
public enum RoleName {
    CUSTOMER(false),
    ADMIN(false),
    WAREHOUSE_MANAGER(true),
    WAREHOUSE_STAFF(true),
    STORE_MANAGER(true),
    STORE_STAFF(true),
    /** Reserved for P2; the role row exists but no account may hold it yet. */
    CS_AGENT(false);

    public static final String WAREHOUSE_STORE_TYPE = "WAREHOUSE";
    public static final String RETAIL_STORE_TYPE = "RETAIL_STORE";

    private final boolean staffRole;

    RoleName(boolean staffRole) {
        this.staffRole = staffRole;
    }

    /** True for the four roles assigned to a Warehouse or Store through {@code staff_store_assignments}. */
    public boolean isStaff() {
        return staffRole;
    }

    public boolean isWarehouse() {
        return this == WAREHOUSE_MANAGER || this == WAREHOUSE_STAFF;
    }

    public boolean isStore() {
        return this == STORE_MANAGER || this == STORE_STAFF;
    }

    /** The {@code stores.store_type} this role may be assigned to; null for non-staff roles. */
    public String requiredStoreType() {
        if (isWarehouse()) return WAREHOUSE_STORE_TYPE;
        if (isStore()) return RETAIL_STORE_TYPE;
        return null;
    }

    /** Public security authority, for example {@code ROLE_STORE_STAFF}. */
    public String authority() {
        return "ROLE_" + name();
    }

    public static List<RoleName> staffRoles() {
        return Arrays.stream(values()).filter(RoleName::isStaff).toList();
    }

    public static Optional<RoleName> fromAuthority(String authority) {
        if (authority == null || !authority.startsWith("ROLE_")) return Optional.empty();
        try {
            return Optional.of(valueOf(authority.substring("ROLE_".length())));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static boolean isStaffAuthority(String authority) {
        return fromAuthority(authority).map(RoleName::isStaff).orElse(false);
    }

    /** Roles an Admin may put on an account; CS_AGENT stays reserved/inactive until P2. */
    public static List<RoleName> selectable() {
        return Arrays.stream(values()).filter(role -> role != CS_AGENT).toList();
    }
}
