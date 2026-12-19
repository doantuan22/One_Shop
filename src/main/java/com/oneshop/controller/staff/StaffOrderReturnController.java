package com.oneshop.controller.staff;

import com.oneshop.entity.ReturnDisposition;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.service.returns.StaffOrderReturnService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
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
@PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF')")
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

    @PostMapping("/items/{itemId}/receive")
    public String receive(@PathVariable Long itemId, Principal principal, HttpServletRequest request) {
        String base = returnsBase(request);
        try {
            returns.receive(itemId, principal.getName());
            return back(base, "received");
        } catch (AccessDeniedException ex) {
            return back(base, "forbidden");
        } catch (FulfillmentConflictException ex) {
            return back(base, "refused:" + ex.getCode());
        } catch (BadRequestException ex) {
            return back(base, "invalid:receipt");
        }
    }

    @PostMapping("/items/{itemId}/inspect")
    public String inspect(@PathVariable Long itemId, @RequestParam OrderReturnCondition condition,
                          @RequestParam(defaultValue = "false") boolean reject,
                          @RequestParam(required = false) String note, Principal principal, HttpServletRequest request) {
        String base = returnsBase(request);
        try {
            returns.inspect(itemId, condition, reject, note, principal.getName());
            return back(base, reject ? "rejected" : condition == OrderReturnCondition.SEALED ? "restocked" : "disposed");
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
