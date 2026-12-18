package com.oneshop.controller.staff;

import com.oneshop.dto.response.StoreResponse;
import com.oneshop.service.StaffOperationsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import java.util.List;

/**
 * Landing dashboard for the three staff-area prefixes: {@code /staff} (legacy alias), {@code /warehouse} and
 * {@code /store}. Every actual data read is authorized independently by the service, not by layout attributes.
 */
@Controller
@RequestMapping({"/staff", "/store", "/warehouse"})
public class StaffDashboardController {
    private final StaffOperationsService operations;

    public StaffDashboardController(StaffOperationsService operations) { this.operations = operations; }

    @GetMapping({"", "/"})
    public String landing(@RequestAttribute(value = "assignedStores", required = false) List<StoreResponse> assigned,
                          HttpServletRequest request, Model model) {
        String base = areaOf(request);
        model.addAttribute("fuilfillmentsBase", base + "/fulfillments");
        model.addAttribute("fulfillmentsQueuePath", base + "/fulfillments");
        model.addAttribute("detailBase", base + "/fulfillments");
        if (assigned != null && !assigned.isEmpty()) model.addAttribute("dashboard", operations.getDashboard());
        return "staff/dashboard";
    }

    @GetMapping("/dashboard")
    public String dashboard(HttpServletRequest request, Model model) {
        String base = areaOf(request);
        model.addAttribute("fulfillmentsQueuePath", base + "/fulfillments");
        model.addAttribute("detailBase", base + "/fulfillments");
        model.addAttribute("dashboard", operations.getDashboard());
        return "staff/dashboard";
    }

    private static String areaOf(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.startsWith("/warehouse")) return "/warehouse";
        if (path.startsWith("/store")) return "/store";
        return "/staff";
    }
}
