package com.oneshop.controller.admin;

import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.ShippingRegionRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.math.BigDecimal;

@Controller
@RequestMapping("/admin/shipping-regions")
public class AdminShippingRegionController {
    private final ShippingRegionRepository regions;

    public AdminShippingRegionController(ShippingRegionRepository regions) {
        this.regions = regions;
    }

    public record Rate(@NotNull @PositiveOrZero @Digits(integer = 12, fraction = 0) BigDecimal fee,
                       @NotNull @PositiveOrZero @Digits(integer = 12, fraction = 0) BigDecimal freeShippingThreshold) {}

    @GetMapping
    public String list(Model model) {
        model.addAttribute("regions", regions.findAll(Sort.by("code")));
        return "admin/shipping-regions";
    }

    @PostMapping("/{code}")
    @Transactional
    public String update(@PathVariable String code, @Valid @ModelAttribute Rate rate, BindingResult errors, Model model) {
        if (errors.hasErrors()) {
            model.addAttribute("rateError", "Nhập số tiền nguyên không âm, tối đa 12 chữ số.");
            return list(model);
        }
        var region = regions.findById(code).orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vùng."));
        region.update(rate.fee(), rate.freeShippingThreshold());
        return "redirect:/admin/shipping-regions?updated";
    }
}
