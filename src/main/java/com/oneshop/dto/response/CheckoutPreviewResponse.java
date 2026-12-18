package com.oneshop.dto.response;

import com.oneshop.entity.AddressCodes;
import com.oneshop.entity.DeliveryMode;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.service.allocation.ShippingFeeCalculator.Quote;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.service.cod.CodPolicyService;
import com.oneshop.service.promotion.PromotionService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * What the checkout page shows before the customer confirms. Everything is recalculated, and compared with
 * {@code plan.signature} / {@code grandTotal}, when the order is placed; a preview reserves nothing. Every checkout
 * always yields one single-source Order with one Fulfillment and one shipping fee.
 */
public record CheckoutPreviewResponse(CartResponse selection, String receiverName, String receiverPhone,
                                      String shippingAddress, FulfillmentType fulfillmentType,
                                      PaymentMethod paymentMethod, Long pickupStoreId, boolean onlineEnabled,
                                      boolean deliveryAvailable, String deliveryBlockedReason,
                                      List<PickupStoreOption> pickupStores, AllocationPlanResponse plan,
                                      String planProblem, BigDecimal shippingFeePerOrder, int orderCount,
                                      BigDecimal grandTotal, int paymentTimeoutMinutes,
                                      PromotionService.Applied appliedPromotion, String promotionProblem,
                                      List<PromotionService.Option> promotions, BigDecimal discountTotal,
                                      AddressCodes codes, Quote shipping,
                                      Map<Long, Stock> stock, PickupStoreOption suggestedPickup,
                                      String codBlockedReason, CodPolicyService.Decision codDecision,
                                      DeliveryMode deliveryMode,
                                      boolean expressAvailable, BigDecimal expressFee, String expressEta) {

    public record Stock(int delivery, int pickup) {}

    public CheckoutPreviewResponse(CartResponse selection, String receiverName, String receiverPhone,
                                   String shippingAddress, FulfillmentType fulfillmentType,
                                   PaymentMethod paymentMethod, Long pickupStoreId, boolean onlineEnabled,
                                   boolean deliveryAvailable, String deliveryBlockedReason,
                                   List<PickupStoreOption> pickupStores, AllocationPlanResponse plan,
                                   String planProblem, BigDecimal shippingFeePerOrder, int orderCount,
                                   BigDecimal grandTotal, int paymentTimeoutMinutes,
                                   PromotionService.Applied appliedPromotion, String promotionProblem,
                                   List<PromotionService.Option> promotions, BigDecimal discountTotal,
                                   AddressCodes codes, Quote shipping,
                                   Map<Long, Stock> stock, PickupStoreOption suggestedPickup,
                                   String codBlockedReason) {
        this(selection, receiverName, receiverPhone, shippingAddress, fulfillmentType, paymentMethod, pickupStoreId,
                onlineEnabled, deliveryAvailable, deliveryBlockedReason, pickupStores, plan, planProblem,
                shippingFeePerOrder, orderCount, grandTotal, paymentTimeoutMinutes, appliedPromotion, promotionProblem,
                promotions, discountTotal, codes, shipping, stock, suggestedPickup, codBlockedReason, null,
                DeliveryMode.STANDARD, false, null, null);
    }

    /** The shape without promotions (no code applied, none offered). */
    public CheckoutPreviewResponse(CartResponse selection, String receiverName, String receiverPhone,
                                   String shippingAddress, FulfillmentType fulfillmentType,
                                   PaymentMethod paymentMethod, Long pickupStoreId, boolean onlineEnabled,
                                   boolean deliveryAvailable, String deliveryBlockedReason,
                                   List<PickupStoreOption> pickupStores, AllocationPlanResponse plan,
                                   String planProblem, BigDecimal shippingFeePerOrder, int orderCount,
                                   BigDecimal grandTotal, int paymentTimeoutMinutes) {
        this(selection, receiverName, receiverPhone, shippingAddress, fulfillmentType, paymentMethod, pickupStoreId,
                onlineEnabled, deliveryAvailable, deliveryBlockedReason, pickupStores, plan, planProblem,
                shippingFeePerOrder, orderCount, grandTotal, paymentTimeoutMinutes, null, null,
                List.of(), BigDecimal.ZERO, null, null, Map.of(), null, null);
    }

    public boolean hasDiscount() {
        return discountTotal != null && discountTotal.signum() > 0;
    }

    /** Total shipping fee of this single-source order (or {@code null} if fee policy is not decided). */
    public BigDecimal shippingFeeTotal() {
        return shippingFeePerOrder == null ? null : shippingFeePerOrder.multiply(BigDecimal.valueOf(orderCount));
    }

    /** Legacy shape (cart selection and receiver suggestions only), kept for V2 callers and tests. */
    public CheckoutPreviewResponse(CartResponse selection, String receiverName, String receiverPhone,
                                   String shippingAddress) {
        this(selection, receiverName, receiverPhone, shippingAddress, FulfillmentType.DELIVERY, PaymentMethod.COD,
                null, false, false, null, List.of(), null, null, null, 0, null, 15);
    }
}
