package com.oneshop.security.jwt;

import com.oneshop.config.JwtProperties;
import com.oneshop.security.service.AppUserDetails;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * Issues and validates signed JWTs (HMAC). The subject is the user_id, never text typed by the user.
 * The secret is read from the {@code JWT_SECRET}
 * environment variable through {@link JwtProperties}; it is never logged.
 */
@Service
public class JwtService {

    private static final int MIN_SECRET_BYTES = 32;
    private static final String ROLES_CLAIM = "roles";
    static final String TOKEN_VERSION_CLAIM = "ver";

    private final SecretKey signingKey;
    private final Duration expiration;

    public JwtService(JwtProperties properties) {
        byte[] secret = properties.secret() == null
                ? new byte[0]
                : properties.secret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT secret is missing or shorter than " + MIN_SECRET_BYTES
                            + " characters. Set the JWT_SECRET environment variable.");
        }
        this.signingKey = Keys.hmacShaKeyFor(secret);
        this.expiration = Duration.ofMinutes(properties.expirationMinutes());
    }

    public String generateToken(UserDetails userDetails) {
        Instant now = Instant.now();
        List<String> roles = userDetails.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        return Jwts.builder()
                .subject(String.valueOf(userId(userDetails)))
                .claim(ROLES_CLAIM, roles)
                .claim(TOKEN_VERSION_CLAIM, tokenVersion(userDetails))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(expiration)))
                .signWith(signingKey)
                .compact();
    }

    /**
     * @return the user_id carried by the token subject
     * @throws JwtException if the token is malformed, tampered with or expired
     * @throws IllegalArgumentException if the subject is not a user_id (for example a token issued before
     *         the subject became the user_id)
     */
    public Long extractUserId(String token) {
        return Long.valueOf(parseClaims(token).getSubject());
    }

    public boolean isTokenValid(String token, UserDetails userDetails) {
        try {
            Claims claims = parseClaims(token);
            if (!userDetails.isEnabled() || !userDetails.isAccountNonLocked()
                    || !userId(userDetails).equals(Long.valueOf(claims.getSubject()))) {
                return false;
            }
            if (userDetails instanceof AppUserDetails app) {
                Number version = claims.get(TOKEN_VERSION_CLAIM, Number.class);
                int tokenVersion = version == null ? 0 : version.intValue();
                return tokenVersion == app.getTokenVersion();
            }
            return true;
        } catch (JwtException | IllegalArgumentException ex) {
            return false;
        }
    }

    public long getExpirationSeconds() {
        return expiration.toSeconds();
    }

    private static Long userId(UserDetails userDetails) {
        if (userDetails instanceof AppUserDetails app && app.getUserId() != null) {
            return app.getUserId();
        }
        throw new IllegalArgumentException("A JWT can only be issued for an authenticated application user");
    }

    private static int tokenVersion(UserDetails userDetails) {
        return userDetails instanceof AppUserDetails app ? app.getTokenVersion() : 0;
    }

    private Claims parseClaims(String token) {
        return Jwts.parser().verifyWith(signingKey).build().parseSignedClaims(token).getPayload();
    }
}
