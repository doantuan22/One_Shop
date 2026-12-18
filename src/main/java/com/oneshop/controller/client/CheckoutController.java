package com.oneshop.controller.client;

import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.CheckoutPreviewResponse;
import com.oneshop.dto.response.CheckoutResultResponse;
import com.oneshop.entity.AddressCodes;
import com.oneshop.entity.DeliveryMode;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.CheckoutConflictException;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.allocation.AddressCatalogue;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.security.Principal;
import java.util.List;

/**
 * Checkout of the logged-in customer ({@code /checkout/**} is CUSTOMER only, see SecurityConfig). The request names
 * the chosen cart lines and how to receive and pay for the whole order. It never carries a user, a Store for
 * delivery, a price, a total or a status: those come from the principal and from the database. A pickup Store may be
 * named and is validated again by the service.
 */
@Controller
@RequestMapping("/checkout")
public class CheckoutController {

    private static final String VIEW = "checkout/index";
    private static final String BUSY = "Hệ thống đang xử lý nhiều đơn cho sản phẩm này. Vui lòng thử đặt hàng lại.";

    private final CheckoutService checkoutService;
    private final CartService cartService;
    private final AddressCatalogue catalogue;
    private final com.oneshop.service.CustomerOrderService customerOrders;

    public CheckoutController(CheckoutService checkoutService, CartService cartService,
                              com.oneshop.service.CustomerOrderService customerOrders, AddressCatalogue catalogue) {
        this.catalogue = catalogue;
        this.customerOrders = customerOrders;
        this.checkoutService = checkoutService;
        this.cartService = cartService;
    }

    /** The checkout page for the lines ticked in the cart, for the way to receive and pay chosen so far. */
    @GetMapping
    public String form(@RequestParam(name = "cartItemIds", required = false) List<Long> cartItemIds,
                       @RequestParam(name = "fulfillmentType", required = false) FulfillmentType fulfillmentType,
                       @RequestParam(name = "paymentMethod", required = false) PaymentMethod paymentMethod,
                       @RequestParam(name = "pickupStoreId", required = false) Long pickupStoreId,
                       @RequestParam(name = "shippingAddress", required = false) String shippingAddress,
                       @RequestParam(name = "receiverName", required = false) String receiverName,
                       @RequestParam(name = "receiverPhone", required = false) String receiverPhone,
                       @RequestParam(name = "promotionCode", required = false) String promotionCode,
                       @RequestParam(required = false) String provinceCode,
                       @RequestParam(required = false) String districtCode,
                       @RequestParam(required = false) String wardCode,
                       @RequestParam(required = false) Boolean saveAddress,
                       @RequestParam(name = "deliveryMode", required = false) DeliveryMode deliveryMode,
                       Principal principal, Model model, HttpServletResponse response) {
        DeliveryMode effectiveMode = fulfillmentType == FulfillmentType.STORE_PICKUP
                ? DeliveryMode.STANDARD : deliveryMode;
        PlaceOrderRequest edited = receiverName == null && receiverPhone == null && provinceCode == null ? null
                : new PlaceOrderRequest(cartItemIds, fulfillmentType, paymentMethod, receiverName, receiverPhone,
                shippingAddress, pickupStoreId, null, null, promotionCode, provinceCode, districtCode, wardCode, null,
                saveAddress, effectiveMode);
        return checkoutPage(principal, model, response, cartItemIds, fulfillmentType, paymentMethod, pickupStoreId,
                shippingAddress, promotionCode, edited, effectiveMode, null, null);
    }

    /** Places the order. On any refusal nothing was created and the page says why, with a fresh preview. */
    @PostMapping
    public String placeOrder(@Valid @ModelAttribute PlaceOrderRequest request, BindingResult bindingResult,
                             @RequestHeader(name = "Idempotency-Key", required = false) String key,
                             @RequestParam(name = "cartItemIds", required = false) List<Long> cartItemIds,
                             Principal principal, Model model, HttpServletResponse response) {
        String error;
        String code = null;
        if (bindingResult.hasErrors()) {
            error = bindingResult.getFieldErrors().stream().map(FieldError::getDefaultMessage).distinct()
                    .findFirst().orElse("Thông tin đặt hàng không hợp lệ.");
        } else {
            try {
                CheckoutResultResponse result = checkoutService.placeOrder(principal.getName(),
                        key == null ? request : request.withKey(key));
                return "redirect:/checkout/" + result.checkoutId() + "?success=placed";
            } catch (CheckoutConflictException ex) {
                error = ex.getMessage();
                code = ex.getCode();
            } catch (BadRequestException ex) {
                error = ex.getMessage();
            } catch (ConcurrencyFailureException ex) {
                // MySQL chose this transaction as a deadlock victim or a lock wait ran out: nothing was kept
                error = BUSY;
            }
        }
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        // `request` is null when a value could not even be converted (for example an unknown fulfillment type)
        return checkoutPage(principal, model, response, cartItemIds,
                request == null ? null : request.fulfillmentType(),
                request == null ? null : request.paymentMethod(),
                request == null ? null : request.pickupStoreId(),
                request == null ? null : request.shippingAddress(), request == null ? null : request.promotionCode(),
                request, request == null ? null : request.deliveryMode(), error, code);
    }

    /** What a checkout created: its Order(s), and for each Order the Fulfillment of every supplying Store. */
    @GetMapping("/{checkoutId}")
    public String result(@PathVariable Long checkoutId, Principal principal, Model model) {
        model.addAttribute("checkout", checkoutService.getCheckout(principal.getName(), checkoutId));
        model.addAttribute("orderNumbers", customerOrders.getOrderNumbers(principal.getName()));
        return "checkout/result";
    }

    /**
     * Shows the checkout page for the given lines. If those lines cannot be checked out at all (not in the cart any
     * more, sold out, ...) the customer is shown their cart with the reason instead.
     */
    private String checkoutPage(Principal principal, Model model, HttpServletResponse response,
                                List<Long> cartItemIds, FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                                Long pickupStoreId, String shippingAddress, String promotionCode,
                                PlaceOrderRequest submitted, DeliveryMode deliveryMode, String error, String errorCode) {
        try {
            AddressCodes codes = submitted == null ? null : submitted.codes();
            boolean fast = deliveryMode == DeliveryMode.EXPRESS_2H && fulfillmentType != FulfillmentType.STORE_PICKUP;
            CheckoutPreviewResponse preview;
            if (fast) {
                preview = checkoutService.preview(principal.getName(), cartItemIds, fulfillmentType, paymentMethod,
                        pickupStoreId, shippingAddress, promotionCode, codes, DeliveryMode.EXPRESS_2H);
            } else if (codes == null) {
                preview = checkoutService.preview(principal.getName(), cartItemIds, fulfillmentType, paymentMethod,
                        pickupStoreId, shippingAddress, promotionCode);
            } else {
                preview = checkoutService.preview(principal.getName(), cartItemIds, fulfillmentType, paymentMethod,
                        pickupStoreId, shippingAddress, promotionCode, codes);
            }
            model.addAttribute("preview", preview);
            model.addAttribute("provinces", catalogue.provinces());
            model.addAttribute("districts", catalogue.children(preview.codes() == null ? null : preview.codes().provinceCode()));
            model.addAttribute("wards", catalogue.children(preview.codes() == null ? null : preview.codes().districtCode()));
            model.addAttribute("shipping", preview.shipping());
            model.addAttribute("form", submitted);
            model.addAttribute("idempotencyKey", java.util.UUID.randomUUID().toString());
            model.addAttribute("checkoutError", error);
            model.addAttribute("checkoutErrorCode", errorCode);
            return VIEW;
        } catch (BadRequestException ex) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            model.addAttribute("cart", cartService.getCart(principal.getName()));
            model.addAttribute("cartError", error != null ? error : ex.getMessage());
            return "cart/index";
        }
    }
}
