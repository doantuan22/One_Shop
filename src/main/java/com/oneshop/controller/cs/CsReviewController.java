package com.oneshop.controller.cs;

import com.oneshop.entity.VisibilityStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.AdminReviewService;
import com.oneshop.service.ReviewService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
@RequestMapping("/cs/reviews")
@PreAuthorize("hasRole('CS_AGENT')")
public class CsReviewController {
    private final AdminReviewService reviews;
    private final ReviewService replies;

    public CsReviewController(AdminReviewService reviews, ReviewService replies) {
        this.reviews = reviews;
        this.replies = replies;
    }

    @GetMapping
    public String list(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("reviews", reviews.getReviews(page));
        return "cs/reviews";
    }

    @PostMapping("/{id}/reply")
    public String reply(@PathVariable Long id, @RequestParam String reply,
                        @RequestParam(defaultValue = "0") int page) {
        try {
            replies.reply(id, reply);
        } catch (BadRequestException ex) {
            return back(page) + "&replyError";
        }
        return back(page) + "&success";
    }

    @PostMapping("/{id}/status")
    public String status(@PathVariable Long id, @RequestParam VisibilityStatus status,
                         @RequestParam(defaultValue = "0") int page) {
        reviews.setStatus(id, status);
        return back(page) + "&success";
    }

    private String back(int page) {
        return "redirect:/cs/reviews?page=" + Math.max(0, page);
    }
}
