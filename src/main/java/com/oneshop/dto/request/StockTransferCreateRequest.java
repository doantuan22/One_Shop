package com.oneshop.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record StockTransferCreateRequest(
        @NotNull(message = "Vui lòng chọn nơi xuất.") Long fromStoreId,
        @NotNull(message = "Vui lòng chọn nơi nhận.") Long toStoreId,
        @Size(max = 500, message = "Ghi chú tối đa 500 ký tự.") String note,
        @NotEmpty(message = "Phiếu điều chuyển cần ít nhất 1 sản phẩm.") @Valid List<StockTransferItemRequest> items) {
}
