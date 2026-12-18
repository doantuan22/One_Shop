package com.oneshop.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record StockThresholdRequest(
        @NotNull(message = "Vui lòng chọn sản phẩm tại chi nhánh.") Long storeProductId,
        @Min(value = 0, message = "Tồn tối thiểu không được âm.") int minStock,
        @Min(value = 0, message = "Tồn tối đa không được âm.") Integer maxStock) {
}
