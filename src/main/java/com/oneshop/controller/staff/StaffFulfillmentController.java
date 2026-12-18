package com.oneshop.controller.staff;

import com.oneshop.dto.response.FulfillmentQueueItemResponse;
import com.oneshop.entity.DeliveryMode;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.ShippingCarrier;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.FulfillmentQueueFilter;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

import java.time.LocalDate;

/**
 * Fulfillment work queues and fixed POSTs (V3-BE-04). The unit is one Fulfillment of the assigned Store; no route
 * accepts an Order status or a Store as authority. The Store scope and every business rule live in
 * {@link StaffFulfillmentService}; this class only binds request parameters.
 *
 * <p>P0 URL partition: delivery fulfillments are canonical under {@code /warehouse/**} (WAREHOUSE roles), pickup
 * fulfillments under {@code /store/**} (STORE roles). The legacy {@code /staff/**} paths remain as a forwarding alias
 * for both types; old order-level URLs ({@code /staff/orders/**}, {@code /staff/pickup}) still redirect.
 */
@Controller
public class StaffFulfillmentController {

    private final StaffFulfillmentService fulfillments;

    public StaffFulfillmentController(StaffFulfillmentService fulfillments) {
        this.fulfillments = fulfillments;
    }

    @GetMapping({"/staff/fulfillments", "/staff/orders", "/warehouse/fulfillments", "/store/fulfillments"})
    public String queue(@RequestParam(required = false) Long storeId,
                        @RequestParam(required = false) OrderFulfillmentStatus status,
                        @RequestParam(required = false) FulfillmentType type,
                        @RequestParam(required = false) Long orderId,
                        @RequestParam(required = false) String q,
                        @RequestParam(required = false) String from,
                        @RequestParam(required = false) String to,
                        @RequestParam(defaultValue = "true") boolean open,
                        @RequestParam(defaultValue = "0") int page, HttpServletRequest request, Model model) {
        String area = areaOf(request);
        String base = request.getRequestURI();
        String detailBase = area + "/fulfillments";
        if ("/warehouse".equals(area)) {
            return show(storeId, status, FulfillmentType.DELIVERY, DeliveryMode.STANDARD, false, orderId, q, from, to,
                    open && status == null, page, FulfillmentType.DELIVERY, false, false, base, detailBase, model);
        }
        if ("/store".equals(area)) {
            DeliveryMode mode = type == FulfillmentType.DELIVERY ? DeliveryMode.EXPRESS_2H : null;
            return show(storeId, status, type, mode, true, orderId, q, from, to,
                    open && status == null, page, null, false, true, base, detailBase, model);
        }
        return show(storeId, status, type, null, false, orderId, q, from, to,
                open && status == null, page, null, false, false, base, detailBase, model);
    }

    @GetMapping({"/staff/fulfillments/delivery", "/warehouse/fulfillments/delivery"})
    public String deliveryQueue(@RequestParam(required = false) Long storeId,
                                @RequestParam(required = false) OrderFulfillmentStatus status,
                                @RequestParam(required = false) Long orderId,
                                @RequestParam(required = false) String q,
                                @RequestParam(required = false) String from,
                                @RequestParam(required = false) String to,
                                @RequestParam(defaultValue = "true") boolean open,
                                @RequestParam(defaultValue = "0") int page, HttpServletRequest request, Model model) {
        // the fixed type is this path itself; every other filter stays usable inside the delivery queue
        String area = areaOf(request);
        DeliveryMode mode = "/warehouse".equals(area) ? DeliveryMode.STANDARD : null;
        return show(storeId, status, FulfillmentType.DELIVERY, mode, false, orderId, q, from, to,
                open && status == null, page, FulfillmentType.DELIVERY, false, false,
                request.getRequestURI(), area + "/fulfillments", model);
    }

    @GetMapping({"/staff/fulfillments/pickup", "/store/fulfillments/pickup"})
    public String pickupQueue(@RequestParam(required = false) Long storeId,
                              @RequestParam(required = false) OrderFulfillmentStatus status,
                              @RequestParam(required = false) Long orderId,
                              @RequestParam(required = false) String q,
                              @RequestParam(required = false) String from,
                              @RequestParam(required = false) String to,
                              @RequestParam(defaultValue = "true") boolean open,
                              @RequestParam(defaultValue = "0") int page, HttpServletRequest request, Model model) {
        String area = areaOf(request);
        boolean storeArea = "/store".equals(area);
        return show(storeId, status, FulfillmentType.STORE_PICKUP, null, storeArea, orderId, q, from, to,
                open && status == null, page, FulfillmentType.STORE_PICKUP, false, storeArea,
                request.getRequestURI(), area + "/fulfillments", model);
    }

    @GetMapping("/store/fulfillments/express")
    public String expressQueue(@RequestParam(required = false) Long storeId,
                               @RequestParam(required = false) OrderFulfillmentStatus status,
                               @RequestParam(required = false) Long orderId,
                               @RequestParam(required = false) String q,
                               @RequestParam(required = false) String from,
                               @RequestParam(required = false) String to,
                               @RequestParam(defaultValue = "true") boolean open,
                               @RequestParam(defaultValue = "0") int page, HttpServletRequest request, Model model) {
        String area = areaOf(request);
        return show(storeId, status, FulfillmentType.DELIVERY, DeliveryMode.EXPRESS_2H, true, orderId, q, from, to,
                open && status == null, page, FulfillmentType.DELIVERY, true, true,
                request.getRequestURI(), area + "/fulfillments", model);
    }

    @GetMapping({"/staff/fulfillments/{fulfillmentId:\\d+}", "/warehouse/fulfillments/{fulfillmentId:\\d+}",
            "/store/fulfillments/{fulfillmentId:\\d+}"})
    public String detail(@PathVariable Long fulfillmentId, HttpServletRequest request, Model model) {
        String area = areaOf(request);
        var detail = fulfillments.getFulfillment(fulfillmentId);
        requireAreaType(area, detail.summary());
        model.addAttribute("detailBase", area + "/fulfillments");
        model.addAttribute("queuePath", queuePathFor(area, detail.summary()));
        model.addAttribute("detail", detail);
        model.addAttribute("carriers", fulfillments.availableCarriers());
        return "staff/fulfillments/detail";
    }

    /**
     * One POST per step: the URL segment names the action ({@code prepare}, {@code pack}, {@code ship},
     * {@code ready-for-pickup}, {@code complete-delivery}, {@code complete-pickup}, {@code fail-delivery},
     * {@code fail-pickup}) or {@code handover}, which completes either type.
     */
    @PostMapping({"/staff/fulfillments/{fulfillmentId:\\d+}/{actionPath}",
            "/warehouse/fulfillments/{fulfillmentId:\\d+}/{actionPath}",
            "/store/fulfillments/{fulfillmentId:\\d+}/{actionPath}"})
    public String act(@PathVariable Long fulfillmentId, @PathVariable String actionPath,
                      @RequestParam(required = false) String trackingCode,
                      @RequestParam(required = false) ShippingCarrier carrier,
                      @RequestParam(required = false) String pickupCode,
                      @RequestParam(required = false) String reason,
                      @RequestParam(required = false) OrderReturnCondition condition, HttpServletRequest request) {
        String area = areaOf(request);
        if ("handover".equals(actionPath)) {
            if (!"/staff".equals(area)) {
                requireAreaType(area, fulfillments.getFulfillment(fulfillmentId).summary());
            }
            fulfillments.handover(fulfillmentId, pickupCode);
            return "redirect:" + area + "/fulfillments/" + fulfillmentId;
        }
        FulfillmentAction action = FulfillmentAction.fromPath(actionPath);
        if (action == null) {
            throw new ResourceNotFoundException("Không tìm thấy thao tác xử lý.");
        }
        if (!"/staff".equals(area)) {
            var summary = fulfillments.getFulfillment(fulfillmentId).summary();
            requireAreaType(area, summary);
            requireAreaAction(area, action, summary);
        }
        if (action == FulfillmentAction.COMPLETE_RTS) {
            fulfillments.confirmRtsReturn(fulfillmentId, condition, reason);
            return "redirect:" + area + "/fulfillments/" + fulfillmentId;
        }
        String input = switch (action) {
            case SHIP -> trackingCode;
            case COMPLETE_PICKUP -> pickupCode;
            case FAIL_DELIVERY, FAIL_PICKUP, REDELIVER, START_RTS -> reason;
            default -> null;
        };
        if (action == FulfillmentAction.SHIP && request.getParameterMap().containsKey("carrier")) {
            // Blank selection means manual tracking; older clients omit the field and use the service default.
            fulfillments.perform(fulfillmentId, action, input, carrier);
        } else {
            fulfillments.perform(fulfillmentId, action, input);
        }
        return "redirect:" + area + "/fulfillments/" + fulfillmentId;
    }

    // ---- V2 URLs: read-only redirects, never a mutation ----

    @GetMapping("/staff/orders/{orderId:\\d+}")
    public String legacyOrder(@PathVariable Long orderId) {
        return "redirect:/staff/fulfillments?orderId=" + orderId + "&open=false";
    }

    @GetMapping("/staff/orders/delivery")
    public String legacyDelivery() {
        return "redirect:/staff/fulfillments/delivery";
    }

    @GetMapping({"/staff/orders/pickup", "/staff/pickup"})
    public String legacyPickup() {
        return "redirect:/staff/fulfillments/pickup";
    }

    private String show(Long storeId, OrderFulfillmentStatus status, FulfillmentType type, DeliveryMode deliveryMode,
                        boolean storeArea, Long orderId, String q, String from, String to, boolean openOnly, int page,
                        FulfillmentType fixedType, boolean fixedExpress, boolean storeAreaUi, String basePath,
                        String detailBase, Model model) {
        FulfillmentQueueFilter filter = new FulfillmentQueueFilter(storeId, status, type, orderId,
                StaffFulfillmentService.parseDate(from), StaffFulfillmentService.parseDate(to), openOnly,
                deliveryMode, storeArea);
        // a blank keyword keeps the original 2-arg queue shape; a real keyword narrows it by customer
        String customer = q == null || q.isBlank() ? null : q.trim();
        model.addAttribute("queue", customer == null ? fulfillments.getQueue(filter, page)
                : fulfillments.getQueue(filter, page, customer));
        model.addAttribute("basePath", basePath);
        model.addAttribute("detailBase", detailBase);
        model.addAttribute("filter", filter);
        model.addAttribute("customer", q == null ? "" : q);
        model.addAttribute("fixedType", fixedType);
        model.addAttribute("fixedExpress", fixedExpress);
        model.addAttribute("storeArea", storeAreaUi);
        model.addAttribute("statuses", OrderFulfillmentStatus.values());
        model.addAttribute("today", LocalDate.now());
        return "staff/fulfillments/index";
    }

    private static String areaOf(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.startsWith("/warehouse")) return "/warehouse";
        if (path.startsWith("/store")) return "/store";
        return "/staff";
    }

    private static String queuePathFor(String area, FulfillmentQueueItemResponse summary) {
        if ("/warehouse".equals(area)) return "/warehouse/fulfillments";
        if ("/store".equals(area)) {
            return summary.deliveryMode() == DeliveryMode.EXPRESS_2H
                    ? "/store/fulfillments/express" : "/store/fulfillments/pickup";
        }
        return summary.fulfillmentType() == FulfillmentType.STORE_PICKUP
                ? "/staff/fulfillments/pickup" : "/staff/fulfillments/delivery";
    }

    private static void requireAreaType(String area, FulfillmentQueueItemResponse summary) {
        FulfillmentType type = summary.fulfillmentType();
        boolean express = summary.deliveryMode() == DeliveryMode.EXPRESS_2H;
        if ("/warehouse".equals(area) && (type != FulfillmentType.DELIVERY || express)) {
            throw new AccessDeniedException("Khu vực kho tổng chỉ xử lý phần giao hàng tiêu chuẩn.");
        }
        if ("/store".equals(area) && type != FulfillmentType.STORE_PICKUP
                && !(type == FulfillmentType.DELIVERY && express)) {
            throw new AccessDeniedException("Khu vực cửa hàng chỉ xử lý phần nhận tại cửa hàng và giao nhanh 2H.");
        }
    }

    private static void requireAreaAction(String area, FulfillmentAction action, FulfillmentQueueItemResponse summary) {
        if ("/warehouse".equals(area)
                && (action.getType() == FulfillmentType.STORE_PICKUP || summary.deliveryMode() == DeliveryMode.EXPRESS_2H)) {
            throw new AccessDeniedException("Khu vực kho tổng không xử lý thao tác nhận tại cửa hàng hoặc giao nhanh 2H.");
        }
        if ("/store".equals(area) && !action.appliesTo(summary.fulfillmentType())) {
            throw new AccessDeniedException("Thao tác không phù hợp với hình thức nhận hàng của phần giao.");
        }
        if ("/store".equals(area) && action.getType() == FulfillmentType.DELIVERY
                && summary.deliveryMode() != DeliveryMode.EXPRESS_2H) {
            throw new AccessDeniedException("Khu vực cửa hàng không xử lý thao tác giao hàng tiêu chuẩn.");
        }
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ModelAndView denied(AccessDeniedException ex) {
        return error(HttpStatus.FORBIDDEN, "Bạn không được phân công xử lý phần giao hàng của chi nhánh này.");
    }

    @ExceptionHandler(DataAccessException.class)
    public ModelAndView database(DataAccessException ex) {
        return error(HttpStatus.CONFLICT,
                "Không thể lưu kết quả hoặc phần giao đang được xử lý. Vui lòng tải lại trang và thử lại.");
    }

    private static ModelAndView error(HttpStatus status, String message) {
        ModelAndView view = new ModelAndView("error-message");
        view.setStatus(status);
        view.addObject("status", status.value());
        view.addObject("error", status.getReasonPhrase());
        view.addObject("message", message);
        return view;
    }
}
