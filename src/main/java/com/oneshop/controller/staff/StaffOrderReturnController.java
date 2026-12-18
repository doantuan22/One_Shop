package com.oneshop.controller.staff;

import com.oneshop.entity.ReturnDisposition;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.service.returns.StaffOrderReturnService;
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
 * Staff receipt and inspection. The Store of a line is never taken from the request, it is the
 * Store that delivered the line and is checked against the Staff's assignments.
 */
@Controller
@RequestMapping("/staff/returns")
public class StaffOrderReturnController {

    private final StaffOrderReturnService returns;

    public StaffOrderReturnController(StaffOrderReturnService returns) {
        this.returns = returns;
    }

    @GetMapping
    public String list(@RequestParam(defaultValue = "pending") String view,
                       @RequestParam(defaultValue = "0") int page, Model model) {
        boolean all = "all".equals(view);
        model.addAttribute("lines", returns.list(all ? null : ReturnDisposition.PENDING, page));
        model.addAttribute("view", all ? "all" : "pending");
        model.addAttribute("waiting", returns.waitingCount());
        model.addAttribute("maxNote", StaffOrderReturnService.MAX_NOTE);
        return "staff/returns/index";
    }

    @PostMapping("/items/{itemId}/receive")
    public String receive(@PathVariable Long itemId, Principal principal) {
        try {
            returns.receive(itemId, principal.getName());
            return back("received");
        } catch (AccessDeniedException ex) {
            return back("forbidden");
        } catch (BadRequestException ex) {
            return back("invalid:receipt");
        }
    }

    @PostMapping("/items/{itemId}/inspect")
    public String inspect(@PathVariable Long itemId, @RequestParam OrderReturnCondition condition,
                          @RequestParam(defaultValue = "false") boolean reject,
                          @RequestParam(required = false) String note, Principal principal) {
        try {
            returns.inspect(itemId, condition, reject, note, principal.getName());
            return back(reject ? "rejected" : condition == OrderReturnCondition.SEALED ? "restocked" : "disposed");
        } catch (AccessDeniedException ex) {
            return back("forbidden");
        } catch (FulfillmentConflictException ex) {
            return back("refused:" + ex.getCode());
        } catch (BadRequestException ex) {
            return back("invalid:" + ex.getField());
        }
    }

    private static String back(String code) {
        return "redirect:/staff/returns?result=" + code;
    }
}
