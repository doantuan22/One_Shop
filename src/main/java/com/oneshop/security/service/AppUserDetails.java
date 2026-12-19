package com.oneshop.security.service;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.util.Collection;

/**
 * Authenticated principal. {@link #getUsername()} stays the account e-mail (so {@code Principal#getName()}
 * and the Staff/Customer services keep working); {@link #getUserId()} is what the JWT subject carries.
 */
public class AppUserDetails extends User {

    private final Long userId;
    private final String fullName;
    private final int tokenVersion;

    public AppUserDetails(Long userId, String email, String passwordHash, boolean enabled,
                          Collection<? extends GrantedAuthority> authorities) {
        this(userId, email, null, passwordHash, enabled, 0, authorities);
    }

    public AppUserDetails(Long userId, String email, String fullName, String passwordHash, boolean enabled,
                          Collection<? extends GrantedAuthority> authorities) {
        this(userId, email, fullName, passwordHash, enabled, 0, authorities);
    }

    public AppUserDetails(Long userId, String email, String fullName, String passwordHash, boolean enabled,
                          int tokenVersion, Collection<? extends GrantedAuthority> authorities) {
        super(email, passwordHash, enabled, true, true, true, authorities);
        this.userId = userId;
        this.fullName = fullName;
        this.tokenVersion = tokenVersion;
    }

    public Long getUserId() {
        return userId;
    }

    public String getFullName() {
        return fullName;
    }

    public int getTokenVersion() {
        return tokenVersion;
    }
}
