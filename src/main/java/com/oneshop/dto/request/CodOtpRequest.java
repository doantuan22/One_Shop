package com.oneshop.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Asking for a COD verification code: the checkout form's key and the receiver phone being verified. */
public record CodOtpRequest(
        @NotBlank(message = "Thiếu khóa đặt hàng.")
        @Pattern(regexp = "[!-~]{1,128}", message = "Khóa đặt hàng không hợp lệ.") String idempotencyKey,
        @NotBlank(message = "Vui lòng nhập số điện thoại người nhận")
        @Pattern(regexp = PlaceOrderRequest.RECEIVER_PHONE_REGEX, message = "Số điện thoại không hợp lệ") String receiverPhone) {
}
