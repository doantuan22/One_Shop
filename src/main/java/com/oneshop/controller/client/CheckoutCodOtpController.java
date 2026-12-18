package com.oneshop.controller.client;

import com.oneshop.config.CodProperties;
import com.oneshop.dto.request.CodOtpRequest;
import com.oneshop.dto.request.CodOtpVerifyRequest;
import com.oneshop.dto.response.ApiErrorResponse;
import com.oneshop.dto.response.CodOtpIssueResponse;
import com.oneshop.dto.response.CodOtpVerifyResponse;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.cod.CodOtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * COD verification codes for the checkout page (D8): {@code POST /checkout/cod-otp} sends a code to the signed-in
 * account's e-mail and {@code POST /checkout/cod-otp/verify} proves it. Both paths are CUSTOMER-only and require the
 * CSRF token through the existing {@code /checkout/**} rules in SecurityConfig. The code is never returned in a
 * response body.
 */
@RestController
@RequestMapping("/checkout/cod-otp")
public class CheckoutCodOtpController {

    private final CodOtpService codOtps;
    private final CodProperties properties;

    public CheckoutCodOtpController(CodOtpService codOtps, CodProperties properties) {
        this.codOtps = codOtps;
        this.properties = properties;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public CodOtpIssueResponse issue(@Valid @RequestBody CodOtpRequest request, Principal principal) {
        codOtps.issue(principal.getName(), request.idempotencyKey(), request.receiverPhone());
        return new CodOtpIssueResponse("Mã OTP đã được gửi tới email tài khoản của bạn.",
                properties.getOtpValidMinutes(), properties.getOtpResendCooldownSeconds());
    }

    @PostMapping(path = "/verify", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public CodOtpVerifyResponse verify(@Valid @RequestBody CodOtpVerifyRequest request, Principal principal) {
        codOtps.verify(principal.getName(), request.idempotencyKey(), request.otp());
        return new CodOtpVerifyResponse("Xác minh mã OTP thành công.");
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiErrorResponse> handleBadRequest(BadRequestException ex, HttpServletRequest request) {
        Map<String, String> fieldErrors = ex.getField() == null ? null : Map.of(ex.getField(), ex.getMessage());
        return error(HttpStatus.BAD_REQUEST, ex.getMessage(), request, fieldErrors);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex,
                                                             HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return error(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ", request, fieldErrors);
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleUnreadableJson(HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "Dữ liệu JSON không hợp lệ", request, null);
    }

    private static ResponseEntity<ApiErrorResponse> error(HttpStatus status, String message,
                                                          HttpServletRequest request, Map<String, String> fieldErrors) {
        ApiErrorResponse body = new ApiErrorResponse(status.value(), status.getReasonPhrase(), message,
                request.getRequestURI(), fieldErrors);
        return ResponseEntity.status(status).body(body);
    }
}
