package com.oneshop.controller.admin;

import com.oneshop.entity.OrderCancelRequestStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.service.payment.OrderCancelRequestService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.security.Principal;

/**
 * D5 cancel request queue and decisions for a WAREHOUSE_MANAGER ({@code /warehouse/cancel-requests}) or an ADMIN
 * ({@code /admin/cancel-requests}). The service re-checks the role, four-eyes, the Order lock and the payment rules;
 * the controller only binds the request. Fixed POSTs only, answer with a redirect + short result code.
 */
@Controller
@PreAuthorize("hasAnyRole('ADMIN', 'WAREHOUSE_MANAGER')")
public class AdminOrderCancelRequestController {

    private final OrderCancelRequestService requests;

    public AdminOrderCancelRequestController(OrderCancelRequestService requests) {
        this.requests = requests;
    }

    @GetMapping({"/admin/cancel-requests", "/warehouse/cancel-requests"})
    public String list(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
                       HttpServletRequest request, Model model) {
        OrderCancelRequestStatus filter = parseStatus(status);
        model.addAttribute("requests", requests.list(filter, page));
        model.addAttribute("status", filter == null ? "ALL" : filter.name());
        model.addAttribute("statuses", OrderCancelRequestStatus.values());
        model.addAttribute("pendingCount", requests.pendingCount());
        model.addAttribute("basePath", base(request));
        return "cancel-requests/index";
    }

    @PostMapping({"/admin/cancel-requests/{id}/approve", "/warehouse/cancel-requests/{id}/approve"})
    public String approve(@PathVariable Long id, @RequestParam(required = false) String note, Principal principal,
                          HttpServletRequest request) {
        String base = base(request);
        try {
            requests.approve(id, principal.getName(), note);
            return "redirect:" + base + "?result=approved";
        } catch (FulfillmentConflictException ex) {
            return "redirect:" + base + "?result=refused:" + ex.getCode();
        } catch (BadRequestException ex) {
            return "redirect:" + base + "?result=invalid";
        }
    }

    @PostMapping({"/admin/cancel-requests/{id}/reject", "/warehouse/cancel-requests/{id}/reject"})
    public String reject(@PathVariable Long id, @RequestParam(required = false) String note, Principal principal,
                         HttpServletRequest request) {
        String base = base(request);
        try {
            requests.reject(id, principal.getName(), note);
            return "redirect:" + base + "?result=rejected";
        } catch (FulfillmentConflictException ex) {
            return "redirect:" + base + "?result=refused:" + ex.getCode();
        } catch (BadRequestException ex) {
            return "redirect:" + base + "?result=invalid";
        }
    }

    private static OrderCancelRequestStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return OrderCancelRequestStatus.CANCEL_REQUESTED;
        }
        if ("ALL".equalsIgnoreCase(status)) {
            return null;
        }
        try {
            return OrderCancelRequestStatus.valueOf(status.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("status", "Trạng thái yêu cầu hủy không hợp lệ.");
        }
    }

    private static String base(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/warehouse") ? "/warehouse/cancel-requests"
                : "/admin/cancel-requests";
    }
}
