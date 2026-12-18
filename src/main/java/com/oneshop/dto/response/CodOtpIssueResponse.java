package com.oneshop.dto.response;

/** JSON body after a COD verification code was sent; the code itself is never returned. */
public record CodOtpIssueResponse(String message, int validMinutes, int resendCooldownSeconds) {
}
