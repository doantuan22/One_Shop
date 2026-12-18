package com.oneshop.controller.staff;

import com.oneshop.service.sla.SlaDashboardService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.ModelAndView;

/**
 * Store-scoped fulfillment SLA dashboard for Warehouse Managers and Warehouse Staff.
 */
@Controller
@RequestMapping("/warehouse/sla")
public class WarehouseSlaController {

    private final SlaDashboardService sla;

    public WarehouseSlaController(SlaDashboardService sla) {
        this.sla = sla;
    }

    @GetMapping({"", "/"})
    public String dashboard(Model model) {
        model.addAttribute("sla", sla.getWarehouseDashboard());
        return "warehouse/sla";
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ModelAndView denied(AccessDeniedException ex) {
        ModelAndView view = new ModelAndView("error-message");
        view.setStatus(HttpStatus.FORBIDDEN);
        view.addObject("status", HttpStatus.FORBIDDEN.value());
        view.addObject("error", HttpStatus.FORBIDDEN.getReasonPhrase());
        view.addObject("message", ex.getMessage());
        return view;
    }
}
