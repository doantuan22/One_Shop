package com.oneshop.controller.store;

import com.oneshop.service.StaffOperationsService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Read-only legacy order history for STORE roles ({@code /store/orders}); GET only, no transition POSTs. */
@Controller
@RequestMapping("/store/orders")
public class StoreLegacyOrderController {

    private final StaffOperationsService operations;

    public StoreLegacyOrderController(StaffOperationsService operations) {
        this.operations = operations;
    }

    @GetMapping
    public String list(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("orders", operations.getOrders(page));
        return "store/orders/index";
    }

    @GetMapping("/{orderId:\\d+}")
    public String detail(@PathVariable Long orderId, Model model) {
        model.addAttribute("orderDetail", operations.getOrder(orderId));
        return "store/orders/detail";
    }
}
