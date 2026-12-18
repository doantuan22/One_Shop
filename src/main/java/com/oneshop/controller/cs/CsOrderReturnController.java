package com.oneshop.controller.cs;

import com.oneshop.entity.OrderReturn;
import com.oneshop.entity.OrderReturnImage;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.OrderReturnImageRepository;
import com.oneshop.repository.OrderReturnItemRepository;
import com.oneshop.repository.OrderReturnRepository;
import com.oneshop.service.query.Paging;
import com.oneshop.service.returns.AdminOrderReturnService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.security.Principal;
import java.time.LocalDateTime;

@Controller
@RequestMapping("/cs/returns")
@PreAuthorize("hasRole('CS_AGENT')")
public class CsOrderReturnController {
    public record Summary(Long id, Long orderId, LocalDateTime requestedAt, OrderReturnStatus status,
                          OrderReturnReason reasonCode, String maskedAccount) {
        static Summary from(OrderReturn r) {
            return new Summary(r.getId(), r.getOrder().getId(), r.getRequestedAt(), r.getStatus(),
                    r.getReasonCode(), CsOrderController.mask(r.getRefundAccountNumber()));
        }
    }

    public record Item(String name, int quantity) {}

    private final OrderReturnRepository returns;
    private final OrderReturnItemRepository items;
    private final OrderReturnImageRepository images;
    private final AdminOrderReturnService decisions;

    public CsOrderReturnController(OrderReturnRepository returns, OrderReturnItemRepository items,
                                   OrderReturnImageRepository images, AdminOrderReturnService decisions) {
        this.returns = returns;
        this.items = items;
        this.images = images;
        this.decisions = decisions;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public String list(@RequestParam(required = false) OrderReturnStatus status,
                       @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("status", status);
        model.addAttribute("returns", returns.search(status, Paging.page(page, 20)).map(Summary::from));
        return "cs/returns";
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public String detail(@PathVariable Long id, Model model) {
        var row = returns.findDetailById(id).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu trả hàng."));
        model.addAttribute("r", Summary.from(row));
        model.addAttribute("reason", row.getReason());
        model.addAttribute("reviewNote", row.getReviewNote());
        model.addAttribute("items", items.findByOrderReturnIdOrderByIdAsc(id).stream()
                .map(i -> new Item(i.getProductName(), i.getQuantity())).toList());
        model.addAttribute("images", images.findByOrderReturnIdOrderBySortOrderAscIdAsc(id).stream()
                .map(OrderReturnImage::getImageUrl).toList());
        model.addAttribute("minNote", AdminOrderReturnService.MIN_NOTE);
        model.addAttribute("maxNote", AdminOrderReturnService.MAX_NOTE);
        return "cs/return-detail";
    }

    @PostMapping("/{id}/approve")
    public String approve(@PathVariable Long id, Principal principal) {
        decisions.approveForCs(id, principal.getName());
        return "redirect:/cs/returns/" + id;
    }

    @PostMapping("/{id}/reject")
    public String reject(@PathVariable Long id, @RequestParam String note, Principal principal) {
        decisions.rejectForCs(id, note, principal.getName());
        return "redirect:/cs/returns/" + id;
    }
}
