package com.oneshop.dto.response;

/** What must be persisted in MySQL for an uploaded image. */
public record ImageUploadResult(String url, String publicId) {
}
