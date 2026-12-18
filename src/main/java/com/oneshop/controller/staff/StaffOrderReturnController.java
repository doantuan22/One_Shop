package com.oneshop.controller.staff;

import com.oneshop.entity.ReturnDisposition;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.service.returns.StaffOrderReturnService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.security.Principal;

/**
 * Work list of returned goods: canonical under {@code /warehouse/returns} for warehouse roles; {@code /staff/returns}
 * remains the legacy forwarding alias. Two fixed POSTs; the Store of a line is never taken from the request, it is the
 * Store that delivered the line and is checked against the account's assignments.
 */
@Controller
@RequestMapping({"/staff/returns", "/warehouse/returns"})
public class StaffOrderReturnController {

    private final StaffOrderReturnService returns;

    public StaffOrderReturnController(StaffOrderReturnService returns) {
        this.returns = returns;
    }

    @GetMapping
    public String list(@RequestParam(defaultValue = "pending") String view,
                       @RequestParam(defaultValue = "0") int page, HttpServletRequest request, Model model) {
        boolean all = "all".equals(view);
        model.addAttribute("lines", returns.list(all ? null : ReturnDisposition.PENDING, page));
        model.addAttribute("view", all ? "all" : "pending");
        model.addAttribute("waiting", returns.waitingCount());
        model.addAttribute("maxNote", StaffOrderReturnService.MAX_NOTE);
        model.addAttribute("returnsBase", returnsBase(request));
        return "staff/returns/index";
    }

    @PostMapping("/items/{itemId}/restock")
    public String restock(@PathVariable Long itemId, @RequestParam(required = false) String note,
                          Principal principal, HttpServletRequest request) {
        return handle(itemId, ReturnDisposition.RESTOCKED, note, principal, request);
    }

    @PostMapping("/items/{itemId}/dispose")
    public String dispose(@PathVariable Long itemId, @RequestParam(required = false) String note,
                          Principal principal, HttpServletRequest request) {
        return handle(itemId, ReturnDisposition.DISPOSED, note, principal, request);
    }

    private String handle(Long itemId, ReturnDisposition target, String note, Principal principal,
                          HttpServletRequest request) {
        String base = returnsBase(request);
        try {
            returns.handle(itemId, target, note, principal.getName());
            return back(base, target == ReturnDisposition.RESTOCKED ? "restocked" : "disposed");
        } catch (AccessDeniedException ex) {
            return back(base, "forbidden");
        } catch (FulfillmentConflictException ex) {
            return back(base, "refused:" + ex.getCode());
        } catch (BadRequestException ex) {
            return back(base, "invalid:" + ex.getField());
        }
    }

    private static String returnsBase(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/warehouse") ? "/warehouse/returns" : "/staff/returns";
    }

    private static String back(String base, String code) {
        return "redirect:" + base + "?result=" + code;
    }
}
