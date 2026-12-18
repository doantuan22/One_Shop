package com.oneshop.controller.cs;

import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.service.fulfillment.AdminFulfillmentExceptionService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@PreAuthorize("hasRole('CS_AGENT')")
public class CsFulfillmentController {
    private final AdminFulfillmentExceptionService exceptions;

    public CsFulfillmentController(AdminFulfillmentExceptionService exceptions) {
        this.exceptions = exceptions;
    }

    @PostMapping("/cs/orders/{orderId}/fulfillments/{fulfillmentId}/redeliver")
    public String redeliver(@PathVariable Long orderId, @PathVariable Long fulfillmentId,
                            @RequestParam(defaultValue = "false") boolean goodsAtStore,
                            @RequestParam(required = false) String reason) {
        String back = "redirect:/cs/orders/" + orderId + "?redelivery=";
        try {
            exceptions.redeliver(orderId, fulfillmentId, goodsAtStore, reason);
            return back + "opened";
        } catch (FulfillmentConflictException ex) {
            return back + "blocked";
        } catch (BadRequestException ex) {
            return back + "invalid";
        }
    }
}
