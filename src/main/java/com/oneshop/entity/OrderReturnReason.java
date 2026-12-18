package com.oneshop.entity;

public enum OrderReturnReason {
    SHOP_FAULT("Lỗi sản phẩm hoặc vận chuyển"),
    WRONG_ITEM("Giao sai hoặc thiếu hàng"),
    CHANGED_MIND("Đổi ý");

    private final String label;

    OrderReturnReason(String label) { this.label = label; }

    public String getLabel() { return label; }
}
