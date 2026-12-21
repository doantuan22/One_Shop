package com.oneshop.controller.admin;

import com.oneshop.dto.request.ProductGroupRequest;
import com.oneshop.dto.response.ProductGroupResponse;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.ProductService;
import com.oneshop.service.query.Paging;
import com.oneshop.service.variant.ProductGroupService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;

@Controller
@RequestMapping("/admin/product-groups")
public class AdminProductGroupController {
    private static final String REDIRECT = "redirect:/admin/product-groups";
    private final ProductGroupService groups;
    private final ProductService catalog;

    public AdminProductGroupController(ProductGroupService groups, ProductService catalog) {
        this.groups = groups;
        this.catalog = catalog;
    }

    @GetMapping
    public String list(@RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("lines", groups.list(q, Paging.page(page, 20)));
        model.addAttribute("q", q);
        return "admin/product-groups";
    }

    @GetMapping({"/new", "/{id}/edit"})
    public String edit(@PathVariable(required = false) Long id,
                       @RequestParam(required = false) Long candidateId, Model model) {
        return form(id, candidateId, model);
    }

    private String form(Long id, Long candidateId, Model model) {
        ProductGroupResponse line = id == null ? null : groups.detail(id);
        model.addAttribute("line", line);
        if (!model.containsAttribute("form")) {
            model.addAttribute("form", line == null ? new ProductGroupRequest(null, null, null, null)
                    : new ProductGroupRequest(line.name(), line.categoryId(), line.brandId(), line.description()));
        }
        if (line != null && candidateId != null) {
            model.addAttribute("candidate", line.candidates().stream().filter(c -> candidateId.equals(c.id()))
                    .findFirst().orElse(null));
        }
        model.addAttribute("categories", catalog.getAllCategories());
        model.addAttribute("brands", catalog.getAllBrands());
        return "admin/product-group-form";
    }

    @PostMapping({"", "/{id}"})
    public String save(@PathVariable(required = false) Long id, @ModelAttribute("form") ProductGroupRequest form,
                       BindingResult errors, Model model) {
        if (!errors.hasErrors()) {
            try {
                if (id == null) return saved(groups.create(form));
                groups.update(id, form);
                return saved(id);
            } catch (BadRequestException ex) {
                FormErrors.reject(errors, ex);
            }
        }
        return form(id, null, model);
    }

    @PostMapping("/{id}/options")
    public String option(@PathVariable Long id, @RequestParam(required = false) Long optionId,
                         @ModelAttribute ProductGroupRequest.Option option, BindingResult errors, Model model) {
        model.addAttribute("editingOption", optionId);
        return submit(id, "option", errors, model, () -> groups.saveOption(id, optionId, option));
    }

    @PostMapping("/{id}/values")
    public String value(@PathVariable Long id, @RequestParam Long optionId, @RequestParam(required = false) Long valueId,
                        @ModelAttribute ProductGroupRequest.Value value, BindingResult errors, Model model) {
        model.addAttribute("editingOption", optionId);
        model.addAttribute("editingValue", valueId);
        return submit(id, "value", errors, model, () -> groups.saveValue(id, optionId, valueId, value));
    }

    @PostMapping("/{id}/{operation:attach|change|create}")
    public String variant(@PathVariable Long id, @PathVariable String operation,
                          @RequestParam(required = false) Long productId,
                          @ModelAttribute ProductGroupRequest.Variant variant, BindingResult errors, Model model) {
        model.addAttribute("editingProduct", productId);
        model.addAttribute("selected", variant == null || variant.valueIds() == null ? java.util.List.of() : variant.valueIds());
        return submit(id, operation, errors, model, () -> {
            switch (operation) {
                case "attach" -> groups.attach(id, productId, variant);
                case "change" -> groups.changeValues(id, productId, variant);
                case "create" -> groups.createVariant(id, variant);
            }
        });
    }

    private String submit(Long id, String action, BindingResult errors, Model model, Runnable write) {
        if (!errors.hasErrors()) {
            try {
                write.run();
                return saved(id);
            } catch (BadRequestException ex) {
                if ("productId".equals(ex.getField())) errors.reject("invalid", ex.getMessage());
                else FormErrors.reject(errors, ex);
            }
        }
        model.addAttribute("failed", action);
        var error = errors.getAllErrors().getFirst();
        model.addAttribute("message", "typeMismatch".equals(error.getCode())
                ? "Dữ liệu không đúng định dạng. Vui lòng kiểm tra lại." : error.getDefaultMessage());
        return form(id, "attach".equals(action) ? (Long) model.getAttribute("editingProduct") : null, model);
    }

    @PostMapping("/{id}/options/delete")
    public String deleteOption(@PathVariable Long id, @RequestParam Long optionId, Model model) {
        return remove(id, model, () -> groups.removeOption(id, optionId));
    }

    @PostMapping("/{id}/values/delete")
    public String deleteValue(@PathVariable Long id, @RequestParam Long optionId, @RequestParam Long valueId, Model model) {
        return remove(id, model, () -> groups.removeValue(id, optionId, valueId));
    }

    private String remove(Long id, Model model, Runnable action) {
        try {
            action.run();
            return saved(id);
        } catch (BadRequestException ex) {
            model.addAttribute("message", ex.getMessage());
            return form(id, null, model);
        }
    }

    @PostMapping("/{id}/detach")
    public String detach(@PathVariable Long id, @RequestParam Long productId) {
        groups.detach(id, productId);
        return saved(id);
    }

    @PostMapping("/{id}/dissolve")
    public String dissolve(@PathVariable Long id) {
        groups.dissolve(id);
        return REDIRECT + "?success=dissolved";
    }

    private static String saved(Long id) {
        return REDIRECT + "/" + id + "/edit?success=saved";
    }
}
