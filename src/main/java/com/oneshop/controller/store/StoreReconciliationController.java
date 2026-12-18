package com.oneshop.controller.store;

import com.oneshop.service.StoreReconciliationService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.security.Principal;
import java.time.LocalDate;

/** End-of-day cash reconciliation for STORE_MANAGER: per staff totals of PAY_AT_STORE / COD at the assigned Store(s). */
@Controller
@RequestMapping("/store/reconciliation")
@PreAuthorize("hasRole('STORE_MANAGER')")
public class StoreReconciliationController {

    private final StoreReconciliationService reconciliation;

    public StoreReconciliationController(StoreReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @GetMapping
    public String show(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                       @RequestParam(required = false) Long staffId, Principal principal, Model model) {
        var view = reconciliation.forManager(principal.getName(), date, staffId);
        model.addAttribute("reconciliation", view);
        model.addAttribute("date", view.date());
        model.addAttribute("staffId", staffId);
        return "store/reconciliation/index";
    }
}
