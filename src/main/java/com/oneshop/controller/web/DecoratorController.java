package com.oneshop.controller.web;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.sitemesh.content.Content;
import org.sitemesh.content.ContentProperty;
import org.sitemesh.webapp.WebAppContext;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.util.HtmlUtils;

import static com.oneshop.config.SiteMeshConfig.ADMIN_DECORATOR_PATH;
import static com.oneshop.config.SiteMeshConfig.CLIENT_DECORATOR_PATH;
import static com.oneshop.config.SiteMeshConfig.STAFF_DECORATOR_PATH;
import static com.oneshop.config.SiteMeshConfig.STORE_DECORATOR_PATH;
import static com.oneshop.config.SiteMeshConfig.WAREHOUSE_DECORATOR_PATH;

/**
 * Bridge between SiteMesh and Thymeleaf. SiteMesh forwards to one of the decorator paths after buffering the page
 * and exposes the extracted title/head/body; the decorator template (client, staff, warehouse, store or admin)
 * merges them into its layout. Which decorator applies to which URL is configured in {@code SiteMeshConfig}.
 */
@Controller
public class DecoratorController {

    @RequestMapping(CLIENT_DECORATOR_PATH)
    public String client(HttpServletRequest request, Model model) {
        return decorate(request, model, "layouts/client");
    }

    @RequestMapping(STAFF_DECORATOR_PATH)
    public String staff(HttpServletRequest request, Model model) {
        return decorate(request, model, "layouts/staff");
    }

    @RequestMapping(WAREHOUSE_DECORATOR_PATH)
    public String warehouse(HttpServletRequest request, Model model) {
        return decorate(request, model, "layouts/warehouse");
    }

    @RequestMapping(STORE_DECORATOR_PATH)
    public String store(HttpServletRequest request, Model model) {
        return decorate(request, model, "layouts/store");
    }

    @RequestMapping(ADMIN_DECORATOR_PATH)
    public String admin(HttpServletRequest request, Model model) {
        return decorate(request, model, "layouts/admin");
    }

    private String decorate(HttpServletRequest request, Model model, String layout) {
        Object content = request.getAttribute(WebAppContext.CONTENT_KEY);
        if (content instanceof Content page) {
            ContentProperty properties = page.getExtractedProperties();
            // SiteMesh extracts the already HTML-escaped <title> text. Convert entities back to plain text
            // once; Thymeleaf th:text in the layout performs the sole output escaping.
            model.addAttribute("pageTitle", HtmlUtils.htmlUnescape(properties.getChild("title").getValue()));
            model.addAttribute("pageHead", properties.getChild("head").getValue());
            model.addAttribute("pageBody", properties.getChild("body").getValue());
        }
        // the request URI seen here is the decorator's; the page being decorated is the forward origin (menu highlight)
        String currentPath = (String) request.getAttribute(RequestDispatcher.FORWARD_REQUEST_URI);
        model.addAttribute("currentPath", currentPath);
        model.addAttribute("areaBase", areaBaseOf(currentPath));
        return layout;
    }

    public static String areaBaseOf(String path) {
        if (path == null) return "/staff";
        if (path.equals("/warehouse") || path.startsWith("/warehouse/")) return "/warehouse";
        if (path.equals("/store") || path.startsWith("/store/")) return "/store";
        if (path.equals("/staff") || path.startsWith("/staff/")) return "/staff";
        return "/staff";
    }
}
