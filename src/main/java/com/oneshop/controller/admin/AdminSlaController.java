package com.oneshop.controller.admin;

import com.oneshop.service.StoreService;
import com.oneshop.service.sla.SlaDashboardService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Chain-wide and optional per-branch fulfillment SLA dashboard for Administrators.
 */
@Controller
@RequestMapping("/admin/sla")
public class AdminSlaController {

    private final SlaDashboardService sla;
    private final StoreService stores;

    public AdminSlaController(SlaDashboardService sla, StoreService stores) {
        this.sla = sla;
        this.stores = stores;
    }

    @GetMapping({"", "/"})
    public String dashboard(@RequestParam(required = false) Long storeId, Model model) {
        model.addAttribute("sla", sla.getChainDashboard(storeId));
        model.addAttribute("stores", stores.getAllStores());
        model.addAttribute("storeId", storeId);
        return "admin/sla";
    }
}
