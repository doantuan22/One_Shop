package com.oneshop.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "stock_reservations")
public class StockReservation {
    public enum Status { ACTIVE, CONSUMED, RELEASED, EXPIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "reservation_id")
    private Long id;
    @Column(name = "order_id", nullable = false)
    private Long orderId;
    @Column(name = "store_product_id", nullable = false)
    private Long storeProductId;
    private int quantity;
    @Enumerated(EnumType.STRING)
    @Column(length = 16, nullable = false)
    private Status status = Status.ACTIVE;
    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected StockReservation() {}

    public StockReservation(Order order, StoreProduct stock, int quantity, LocalDateTime expiresAt) {
        this.orderId = order.getId();
        this.storeProductId = stock.getId();
        this.quantity = quantity;
        this.createdAt = order.getCreatedAt();
        this.expiresAt = expiresAt;
    }

    public Long getStoreProductId() { return storeProductId; }
    public int getQuantity() { return quantity; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
}
