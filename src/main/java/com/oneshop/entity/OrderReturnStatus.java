package com.oneshop.entity;

/** Values of {@code order_returns.status}. The Order and its Fulfillments stay COMPLETED whatever happens here. */
public enum OrderReturnStatus {
    REQUESTED("Chờ quản trị viên duyệt"),
    APPROVED("Đã duyệt, chờ khách gửi hàng"),
    RECEIVED("Đã nhận hàng, chờ kiểm tra"),
    INSPECTED("Đã kiểm tra, chờ hoàn tiền"),
    REFUNDED("Đã hoàn tiền"),
    REJECTED("Bị từ chối");

    private final String label;

    OrderReturnStatus(String label) { this.label = label; }

    public String getLabel() { return label; }
}
