package com.oneshop.controller.store;

import com.oneshop.service.StaffInventoryService;
import com.oneshop.service.StaffOperationsService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Read-only branch stock view for STORE roles ({@code /store/stock}); no adjustment POST exists here. */
@Controller
@RequestMapping("/store/stock")
public class StoreStockController {

    private final StaffInventoryService inventory;

    public StoreStockController(StaffInventoryService inventory) {
        this.inventory = inventory;
    }

    @GetMapping
    public String stock(@RequestParam(required = false) String q,
                        @RequestParam(name = "level", required = false) String level,
                        @RequestParam(required = false) String sort,
                        @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("stock", inventory.getStock(page, q, level, sort));
        model.addAttribute("stats", inventory.stockStats());
        model.addAttribute("lowStockThreshold", StaffOperationsService.LOW_STOCK_THRESHOLD);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("level", level == null ? "all" : level);
        model.addAttribute("sort", sort == null ? "" : sort);
        return "store/stock/index";
    }
}
