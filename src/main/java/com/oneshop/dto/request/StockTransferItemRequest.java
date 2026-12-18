package com.oneshop.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record StockTransferItemRequest(
        @NotNull(message = "Vui lòng chọn sản phẩm.") Long productId,
        @Min(value = 1, message = "Số lượng điều chuyển phải lớn hơn 0.") int quantity) {
}
