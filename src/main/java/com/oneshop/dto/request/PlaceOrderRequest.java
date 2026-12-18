package com.oneshop.dto.request;

import com.oneshop.entity.AddressCodes;
import com.oneshop.entity.DeliveryMode;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.PaymentMethod;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * Checkout request: the chosen cart lines and ONE way to receive and pay for the whole single-source order. There is
 * no Store for DELIVERY (the system allocates a single central warehouse), no price, no stock and no status; the only
 * Store a request may name is the pickup Store, and the backend validates it again.
 *
 * <p>{@code planSignature} and {@code expectedTotal} are what the customer saw on the preview. They are never written
 * to the order: they only let the backend refuse to continue when the plan or total no longer match what was agreed.
 *
 * @param pickupStoreId   the Store to collect at, STORE_PICKUP only
 * @param planSignature   fingerprint of the single-source allocation shown on the preview
 * @param expectedTotal   total shown on the preview, to detect a price or fee change
 * @param promotionCode   the ONE promotion code picked on the checkout page, or blank for none
 */
public record PlaceOrderRequest(
        @NotEmpty(message = "Vui lòng chọn ít nhất một sản phẩm") List<@NotNull Long> cartItemIds,
        @NotNull(message = "Vui lòng chọn cách nhận hàng") FulfillmentType fulfillmentType,
        @NotNull(message = "Vui lòng chọn phương thức thanh toán") PaymentMethod paymentMethod,
        @NotBlank(message = "Vui lòng nhập tên người nhận")
        @Size(max = 150, message = "Tên người nhận tối đa 150 ký tự") String receiverName,
        @NotBlank(message = "Vui lòng nhập số điện thoại người nhận")
        @Pattern(regexp = PlaceOrderRequest.RECEIVER_PHONE_REGEX, message = "Số điện thoại không hợp lệ") String receiverPhone,
        @Size(max = 500, message = "Địa chỉ tối đa 500 ký tự") String shippingAddress,
        Long pickupStoreId,
        String planSignature,
        BigDecimal expectedTotal,
        @Size(max = 50, message = "Mã khuyến mãi tối đa 50 ký tự") String promotionCode,
        String provinceCode, String districtCode, String wardCode, String idempotencyKey, Boolean saveAddress,
        DeliveryMode deliveryMode) {

    public PlaceOrderRequest {
        if (deliveryMode == null) {
            deliveryMode = DeliveryMode.STANDARD;
        }
    }

    public PlaceOrderRequest(List<Long> cartItemIds, FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                             String receiverName, String receiverPhone, String shippingAddress, Long pickupStoreId,
                             String planSignature, BigDecimal expectedTotal, String promotionCode,
                             String provinceCode, String districtCode, String wardCode,
                             String idempotencyKey, Boolean saveAddress) {
        this(cartItemIds, fulfillmentType, paymentMethod, receiverName, receiverPhone, shippingAddress, pickupStoreId,
                planSignature, expectedTotal, promotionCode, provinceCode, districtCode, wardCode,
                idempotencyKey, saveAddress, DeliveryMode.STANDARD);
    }

    public PlaceOrderRequest(List<Long> cartItemIds, FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                             String receiverName, String receiverPhone, String shippingAddress, Long pickupStoreId,
                             String planSignature, BigDecimal expectedTotal, String promotionCode) {
        this(cartItemIds, fulfillmentType, paymentMethod, receiverName, receiverPhone, shippingAddress, pickupStoreId,
                planSignature, expectedTotal, promotionCode, null, null, null, null, null, DeliveryMode.STANDARD);
    }

    public PlaceOrderRequest withKey(String key) {
        return new PlaceOrderRequest(cartItemIds, fulfillmentType, paymentMethod, receiverName, receiverPhone,
                shippingAddress, pickupStoreId, planSignature, expectedTotal, promotionCode,
                provinceCode, districtCode, wardCode, key, saveAddress, deliveryMode);
    }

    public AddressCodes codes() {
        return provinceCode == null && districtCode == null && wardCode == null ? null
                : new AddressCodes(provinceCode, districtCode, wardCode);
    }

    /**
     * 8 to 20 characters of digits and spaces, with an optional leading {@code +}, and at least 8 digits (so a value
     * such as "++++++++" is refused).
     */
    public static final String RECEIVER_PHONE_REGEX = "^(?=(?:\\D*\\d){8})(?=.{8,20}$)\\+?[0-9 ]+$";

    /** The request without a promotion code. */
    public PlaceOrderRequest(List<Long> cartItemIds, FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                             String receiverName, String receiverPhone, String shippingAddress, Long pickupStoreId,
                             String planSignature, BigDecimal expectedTotal) {
        this(cartItemIds, fulfillmentType, paymentMethod, receiverName, receiverPhone, shippingAddress, pickupStoreId,
                planSignature, expectedTotal, null);
    }
}
