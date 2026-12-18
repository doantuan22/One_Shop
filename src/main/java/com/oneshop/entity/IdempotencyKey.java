package com.oneshop.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {
    @Id
    @Column(name = "checkout_id")
    private Long checkoutId;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    @Column(name = "request_key", length = 128, nullable = false)
    private String requestKey;

    protected IdempotencyKey() {}

    public IdempotencyKey(Long checkoutId, Long userId, String requestKey) {
        this.checkoutId = checkoutId;
        this.userId = userId;
        this.requestKey = requestKey;
    }

    public Long getCheckoutId() { return checkoutId; }
}
