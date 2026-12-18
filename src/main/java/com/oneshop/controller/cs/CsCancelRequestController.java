package com.oneshop.controller.cs;

import com.oneshop.service.payment.OrderCancelRequestService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.security.Principal;

@Controller
@RequestMapping("/cs/cancel-requests")
@PreAuthorize("hasRole('CS_AGENT')")
public class CsCancelRequestController {
    private final OrderCancelRequestService requests;

    public CsCancelRequestController(OrderCancelRequestService requests) {
        this.requests = requests;
    }

    @GetMapping
    public String list(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("requests", requests.pendingForCs(page));
        return "cs/cancel-requests";
    }

    @PostMapping("/{id}/approve")
    public String approve(@PathVariable Long id, @RequestParam(required = false) String note, Principal principal) {
        requests.approve(id, principal.getName(), note);
        return "redirect:/cs/cancel-requests";
    }

    @PostMapping("/{id}/reject")
    public String reject(@PathVariable Long id, @RequestParam(required = false) String note, Principal principal) {
        requests.reject(id, principal.getName(), note);
        return "redirect:/cs/cancel-requests";
    }
}
