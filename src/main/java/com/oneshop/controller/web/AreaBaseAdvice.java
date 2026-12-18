package com.oneshop.controller.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Exposes the URL prefix of the current staff area ({@code /staff}, {@code /warehouse}, {@code /store}) to templates. */
@ControllerAdvice
public class AreaBaseAdvice {

    @ModelAttribute("areaBase")
    public String areaBase(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.equals("/warehouse") || path.startsWith("/warehouse/")) return "/warehouse";
        if (path.equals("/store") || path.startsWith("/store/")) return "/store";
        if (path.equals("/staff") || path.startsWith("/staff/")) return "/staff";
        return null;
    }
}
