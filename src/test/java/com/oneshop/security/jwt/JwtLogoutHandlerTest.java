package com.oneshop.security.jwt;

import com.oneshop.entity.User;
import com.oneshop.repository.UserRepository;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JwtLogoutHandlerTest {

    @Test
    void logoutBumpsTheTokenVersionOfTheAccountThatOwnsTheToken() {
        UserRepository users = mock(UserRepository.class);
        JwtCookieService cookies = mock(JwtCookieService.class);
        JwtService jwt = mock(JwtService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);
        User user = new User();
        user.setTokenVersion(2);

        when(cookies.resolveToken(request)).thenReturn("token");
        when(jwt.extractUserId("token")).thenReturn(7L);
        when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(user));

        new JwtLogoutHandler(users, cookies, jwt).logout(request, response, null);

        assertThat(user.getTokenVersion()).isEqualTo(3);
        verify(users).findByIdForUpdate(7L);
    }

    @Test
    void invalidOrMissingTokenTouchesNothing() {
        UserRepository users = mock(UserRepository.class);
        JwtCookieService cookies = mock(JwtCookieService.class);
        JwtService jwt = mock(JwtService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        HttpServletResponse response = mock(HttpServletResponse.class);

        new JwtLogoutHandler(users, cookies, jwt).logout(request, response, null);
        when(cookies.resolveToken(request)).thenReturn("forged");
        when(jwt.extractUserId("forged")).thenThrow(new JwtException("bad"));

        new JwtLogoutHandler(users, cookies, jwt).logout(request, response, null);

        verify(users, never()).findByIdForUpdate(org.mockito.ArgumentMatchers.anyLong());
    }
}
