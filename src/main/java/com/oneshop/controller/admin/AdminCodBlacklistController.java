package com.oneshop.controller.admin;

import com.oneshop.exception.BadRequestException;
import com.oneshop.service.cod.AdminCodBlacklistService;
import com.oneshop.service.cod.AdminCodBlacklistService.TargetScope;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

/**
 * Administrator UI for COD anti-fraud blacklist management (D1b).
 */
@Controller
@RequestMapping("/admin/cod-blacklist")
@PreAuthorize("hasRole('ADMIN')")
public class AdminCodBlacklistController {

    private static final String VIEW = "admin/cod-blacklist";

    private final AdminCodBlacklistService blacklistService;

    public AdminCodBlacklistController(AdminCodBlacklistService blacklistService) {
        this.blacklistService = blacklistService;
    }

    @GetMapping
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page,
                       Model model) {
        return page(model, q, page);
    }

    @PostMapping
    public String create(@ModelAttribute("form") CreateForm form,
                         BindingResult errors,
                         @RequestParam(required = false) String q,
                         @RequestParam(defaultValue = "0") int page,
                         Model model) {
        if (!errors.hasErrors()) {
            try {
                blacklistService.create(form.getPhone(), form.getAddress(), form.getReason());
                return "redirect:/admin/cod-blacklist?success=created" + backQuery(q, 0);
            } catch (BadRequestException ex) {
                FormErrors.reject(errors, ex);
            } catch (DataIntegrityViolationException ex) {
                errors.reject("duplicate", "Mục chặn COD này đã tồn tại trong danh sách đen.");
            }
        }
        return page(model, q, page);
    }

    @PostMapping("/from-order")
    public String createFromOrder(@ModelAttribute("orderForm") OrderCreateForm orderForm,
                                  BindingResult errors,
                                  @RequestParam(required = false) String q,
                                  @RequestParam(defaultValue = "0") int page,
                                  Model model) {
        if (!errors.hasErrors()) {
            try {
                blacklistService.createFromOrder(orderForm.getOrderId(), orderForm.getScope(), orderForm.getReason());
                return "redirect:/admin/cod-blacklist?success=created" + backQuery(q, 0);
            } catch (BadRequestException ex) {
                FormErrors.reject(errors, ex);
            } catch (DataIntegrityViolationException ex) {
                errors.reject("duplicate", "Mục chặn COD từ đơn hàng này đã tồn tại trong danh sách đen.");
            }
        }
        return page(model, q, page);
    }

    @PostMapping("/{id}/delete")
    public String remove(@PathVariable Long id,
                         @RequestParam(required = false) String q,
                         @RequestParam(defaultValue = "0") int page) {
        blacklistService.remove(id);
        if (page > 0) {
            int lastPage = blacklistService.list(q, 0).getTotalPages() - 1;
            page = Math.min(page, Math.max(0, lastPage));
        }
        return "redirect:/admin/cod-blacklist?success=deleted" + backQuery(q, page);
    }

    private String page(Model model, String q, int page) {
        String cleanQ = q == null ? "" : q.trim();
        model.addAttribute("entries", blacklistService.list(cleanQ, page));
        model.addAttribute("q", cleanQ);
        model.addAttribute("scopes", TargetScope.values());
        if (!model.containsAttribute("form")) {
            model.addAttribute("form", new CreateForm());
        }
        if (!model.containsAttribute("orderForm")) {
            model.addAttribute("orderForm", new OrderCreateForm());
        }
        return VIEW;
    }

    private static String backQuery(String q, int page) {
        StringBuilder sb = new StringBuilder();
        if (q != null && !q.isBlank()) {
            sb.append("&q=").append(UriUtils.encode(q.trim(), StandardCharsets.UTF_8));
        }
        if (page > 0) {
            sb.append("&page=").append(page);
        }
        return sb.toString();
    }

    public static class CreateForm {
        private String phone;
        private String address;
        private String reason;

        public String getPhone() {
            return phone;
        }

        public void setPhone(String phone) {
            this.phone = phone;
        }

        public String getAddress() {
            return address;
        }

        public void setAddress(String address) {
            this.address = address;
        }

        public String getReason() {
            return reason;
        }

        public void setReason(String reason) {
            this.reason = reason;
        }
    }

    public static class OrderCreateForm {
        private Long orderId;
        private TargetScope scope = TargetScope.BOTH;
        private String reason;

        public Long getOrderId() {
            return orderId;
        }

        public void setOrderId(Long orderId) {
            this.orderId = orderId;
        }

        public TargetScope getScope() {
            return scope;
        }

        public void setScope(TargetScope scope) {
            this.scope = scope;
        }

        public String getReason() {
            return reason;
        }

        public void setReason(String reason) {
            this.reason = reason;
        }
    }
}
