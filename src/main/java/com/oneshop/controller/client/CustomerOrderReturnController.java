package com.oneshop.controller.client;

import com.oneshop.exception.BadRequestException;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.exception.ImageStorageException;
import com.oneshop.service.returns.CustomerOrderReturnService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

/**
 * Return of a received Order: the form ({@code GET}) and the request ({@code POST}, multipart). The Customer sends
 * quantities, reason and photos; amounts and eligibility are decided by the Service. The answer to
 * a refused request is a redirect back to the form with a short {@code error} code.
 */
@Controller
@RequestMapping("/orders/{orderId}/return")
public class CustomerOrderReturnController {

    private final CustomerOrderReturnService returns;
    private final com.oneshop.service.CustomerOrderService customerOrders;

    public CustomerOrderReturnController(CustomerOrderReturnService returns, com.oneshop.service.CustomerOrderService customerOrders) {
        this.returns = returns;
        this.customerOrders = customerOrders;
    }

    @GetMapping
    public String form(@PathVariable Long orderId, Principal principal, Model model) {
        if (returns.find(principal.getName(), orderId).isPresent()) {
            return "redirect:/orders/" + orderId;
        }
        model.addAttribute("orderId", orderId);
        model.addAttribute("orderNumber", customerOrders.getOrderNumbers(principal.getName()).get(orderId));
        model.addAttribute("eligibility", returns.eligibility(principal.getName(), orderId));
        model.addAttribute("windowDays", CustomerOrderReturnService.RETURN_WINDOW.toDays());
        model.addAttribute("reasons", OrderReturnReason.values());
        model.addAttribute("maxImages", CustomerOrderReturnService.MAX_IMAGES);
        model.addAttribute("minReason", CustomerOrderReturnService.MIN_REASON);
        model.addAttribute("maxReason", CustomerOrderReturnService.MAX_REASON);
        return "orders/return-form";
    }

    @PostMapping(consumes = "multipart/form-data")
    public String request(@PathVariable Long orderId, Principal principal,
                          @RequestParam(required = false) String reason,
                          @RequestParam(required = false) OrderReturnReason reasonCode,
                          @RequestParam(required = false) String refundBankName,
                          @RequestParam(required = false) String refundAccountNumber,
                          @RequestParam(required = false) String refundAccountHolder,
                          @RequestParam Map<String, String> fields,
                          @RequestParam(name = "images", required = false) List<MultipartFile> images) {
        try {
            Map<Long, Integer> quantities = new HashMap<>();
            for (var entry : fields.entrySet()) {
                if (entry.getKey().startsWith("quantity_")) {
                    quantities.put(Long.valueOf(entry.getKey().substring("quantity_".length())), Integer.valueOf(entry.getValue()));
                }
            }
            returns.request(principal.getName(), orderId, reason, images, reasonCode, quantities,
                    refundBankName, refundAccountNumber, refundAccountHolder);
            return "redirect:/orders/" + orderId + "?returned";
        } catch (NumberFormatException ex) {
            return back(orderId, "items");
        } catch (ImageStorageException ex) {
            return back(orderId, "upload");
        } catch (BadRequestException ex) {
            String field = ex.getField();
            if (field == null) {
                return back(orderId, "refused");
            }
            if ("items".equals(field) && ex.getMessage() != null && ex.getMessage().contains("voucher")) {
                return back(orderId, "voucher");
            }
            return back(orderId, switch (field) {
                case "reason", "images", "items" -> field;
                case "refundBankName", "refundAccountNumber", "refundAccountHolder" -> "bank";
                default -> "refused";
            });
        } catch (DataIntegrityViolationException ex) {
            // a second request for the same Order lost the race against the unique key
            return back(orderId, "refused");
        }
    }

    private static String back(Long orderId, String code) {
        return "redirect:/orders/" + orderId + "/return?error=" + code;
    }
}
