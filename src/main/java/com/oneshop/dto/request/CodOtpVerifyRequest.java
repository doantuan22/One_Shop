package com.oneshop.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Confirming the 6-digit code a COD verification e-mail contained. */
public record CodOtpVerifyRequest(
        @NotBlank(message = "Thiếu khóa đặt hàng.")
        @Pattern(regexp = "[!-~]{1,128}", message = "Khóa đặt hàng không hợp lệ.") String idempotencyKey,
        @NotBlank(message = "Vui lòng nhập mã OTP")
        @Pattern(regexp = "^\\s*[0-9]{6}\\s*$", message = "Mã OTP gồm 6 chữ số") String otp) {
}
