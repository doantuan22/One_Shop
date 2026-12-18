package com.oneshop.controller.cs;

import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderReturnRepository;
import com.oneshop.service.OrderViewService;
import com.oneshop.service.query.Paging;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@RequestMapping("/cs")
@PreAuthorize("hasRole('CS_AGENT')")
@Transactional(readOnly = true)
public class CsOrderController {
    private final OrderRepository orders;
    private final OrderReturnRepository returns;
    private final OrderViewService views;

    public CsOrderController(OrderRepository orders, OrderReturnRepository returns, OrderViewService views) {
        this.orders = orders;
        this.returns = returns;
        this.views = views;
    }

    @GetMapping({"", "/"})
    public String dashboard(Model model) {
        model.addAttribute("orderCount", orders.count());
        return "cs/dashboard";
    }

    @GetMapping("/orders")
    public String list(@RequestParam(required = false) Long orderId,
                       @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("orderId", orderId);
        model.addAttribute("orders", orders.searchAdmin(null, orderId == null ? "" : orderId.toString(), "",
                null, null, null, null, null, Paging.page(page, 20))
                .map(order -> views.summary(order, false, null)));
        return "cs/orders";
    }

    @GetMapping("/orders/{id}")
    public String detail(@PathVariable Long id, Model model) {
        var order = orders.findById(id).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng."));
        var detail = views.detail(order, false, null);
        model.addAttribute("order", detail.order());
        model.addAttribute("items", detail.items());
        model.addAttribute("fulfillments", detail.fulfillments());
        // Never expose a return entity or its raw bank account to the template.
        returns.findByOrderId(id).ifPresent(request -> {
            model.addAttribute("returnStatus", request.getStatus());
            model.addAttribute("maskedAccount", mask(request.getRefundAccountNumber()));
        });
        return "cs/order-detail";
    }

    static String mask(String number) {
        if (number == null || number.isBlank()) return null;
        String digits = number.trim();
        return digits.length() <= 4 ? "****" : "****" + digits.substring(digits.length() - 4);
    }
}
