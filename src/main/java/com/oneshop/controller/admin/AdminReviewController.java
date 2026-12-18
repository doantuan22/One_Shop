package com.oneshop.controller.admin;

import com.oneshop.entity.VisibilityStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.AdminReviewService;
import com.oneshop.service.ReviewService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@RequestMapping("/admin/reviews")
public class AdminReviewController {
    private final AdminReviewService reviews;
    private final com.oneshop.service.AdminUserService users;
    private final com.oneshop.service.ProductService products;
    private final ReviewService reviewReplies;
    public AdminReviewController(AdminReviewService reviews, com.oneshop.service.AdminUserService users,
                                 com.oneshop.service.ProductService products, ReviewService reviewReplies) {
        this.reviews = reviews;
        this.users = users;
        this.products = products;
        this.reviewReplies = reviewReplies;
    }

    /** Customers (name + e-mail) and products (SKU + name) for the search-box suggestions. */
    @GetMapping("/suggest")
    @ResponseBody
    public java.util.List<java.util.Map<String, String>> suggest() {
        var out = new java.util.ArrayList<java.util.Map<String, String>>(
                users.suggestions(com.oneshop.entity.RoleName.CUSTOMER));
        products.getAssignableProducts().forEach(p -> out.add(java.util.Map.of("sku", p.sku(), "name", p.name())));
        return out;
    }
    @GetMapping
    public String list(@RequestParam(required = false) String q,
                       @RequestParam(name = "status", required = false) VisibilityStatus status,
                       @RequestParam(required = false) Boolean replied,
                       @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("reviews", reviews.getReviews(page, q, status, replied));
        model.addAttribute("stats", reviews.stats());
        model.addAttribute("q", q);
        model.addAttribute("status", status);
        model.addAttribute("replied", replied);
        return "admin/reviews";
    }
    @PostMapping("/{id}/status")
    public String status(@PathVariable Long id, @RequestParam VisibilityStatus status) {
        reviews.setStatus(id, status); return "redirect:/admin/reviews?success";
    }
    /** P0: ADMIN replies to reviews; staff review replies were removed. */
    @PostMapping("/{id}/reply")
    public String reply(@PathVariable Long id, @RequestParam(required = false) String reply,
                        @RequestParam(defaultValue = "0") int page) {
        String back = "redirect:/admin/reviews?page=" + Math.max(0, page);
        try {
            reviewReplies.reply(id, reply);
        } catch (BadRequestException ex) {
            return back + "&replyError=invalid";
        }
        return back + "&replied";
    }
}
