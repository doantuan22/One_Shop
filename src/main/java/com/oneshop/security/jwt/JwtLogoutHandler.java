package com.oneshop.security.jwt;

import com.oneshop.entity.User;
import com.oneshop.repository.UserRepository;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Revokes the JWTs of the account that logs out by bumping its token version, so a token copied before logout stops
 * authenticating even though the cookie is only deleted on the client side.
 */
@Component
public class JwtLogoutHandler implements LogoutHandler {

    private final UserRepository users;
    private final JwtCookieService cookieService;
    private final JwtService jwtService;

    public JwtLogoutHandler(UserRepository users, JwtCookieService cookieService, JwtService jwtService) {
        this.users = users;
        this.cookieService = cookieService;
        this.jwtService = jwtService;
    }

    @Override
    @Transactional
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        String token = cookieService.resolveToken(request);
        if (token == null) {
            return;
        }
        Long userId;
        try {
            userId = jwtService.extractUserId(token);
        } catch (JwtException | IllegalArgumentException ex) {
            return;
        }
        users.findByIdForUpdate(userId).ifPresent(JwtLogoutHandler::revoke);
    }

    private static void revoke(User user) {
        user.setTokenVersion(user.getTokenVersion() + 1);
    }
}
