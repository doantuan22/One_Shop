package com.oneshop.security;

import com.oneshop.dto.response.StoreResponse;
import com.oneshop.service.StoreService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.security.Principal;
import java.util.List;
import java.util.Set;

/**
 * Establishes the Store scope of every request to the staff areas before its controller runs (Roadmap V2 BR-14):
 * the canonical {@code /warehouse/**} (WAREHOUSE roles), {@code /store/**} (STORE roles), the legacy-migration alias
 * {@code /staff/**} and their {@code /api/**} counterparts.
 *
 * <p>The scope is the list of Stores the authenticated account has an ACTIVE assignment to, read from the database on
 * each request and exposed as the request attribute {@link #ASSIGNED_STORES}. It is never taken from a request
 * parameter, header or the JWT. An account without a valid assignment only reaches the landing page of its area;
 * every other URL answers 403. Role checks stay in {@code SecurityConfig}.
 */
@Component
public class StaffStoreScopeInterceptor implements HandlerInterceptor {

    /** Request attribute holding the {@code List<StoreResponse>} scope; also read by the staff layouts. */
    public static final String ASSIGNED_STORES = "assignedStores";

    /** Landing pages allowed without an ACTIVE assignment (they explain the missing scope, no Store data). */
    private static final Set<String> LANDING_PAGES = Set.of(
            "/staff", "/staff/", "/warehouse", "/warehouse/", "/store", "/store/");

    private final StoreService storeService;

    public StaffStoreScopeInterceptor(StoreService storeService) {
        this.storeService = storeService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Principal principal = request.getUserPrincipal();
        List<StoreResponse> stores = principal == null
                ? List.of()
                : storeService.getAssignedStores(principal.getName());
        request.setAttribute(ASSIGNED_STORES, stores);

        if (stores.isEmpty() && !isLandingPage(request)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Tài khoản chưa được phân công chi nhánh");
            return false;
        }
        return true;
    }

    private static boolean isLandingPage(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return LANDING_PAGES.contains(path);
    }
}
