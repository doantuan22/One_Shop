package com.oneshop.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDate;

/**
 * FEFO inventory batch for a {@link StoreProduct} (P2 / D2). Only {@link BatchCondition#SEALED} batches with
 * remaining shelf life above the configured minimum threshold are sellable online.
 */
@Entity
@Table(name = "store_product_batches",
        uniqueConstraints = @UniqueConstraint(name = "UQ_spb_sp_lot_condition",
                columnNames = {"store_product_id", "lot_no", "batch_condition"}))
public class StoreProductBatch extends TimestampedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "batch_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_product_id", nullable = false)
    private StoreProduct storeProduct;

    @Column(name = "lot_no", nullable = false, length = 80)
    private String lotNo;

    @Column(name = "expiry_date", nullable = false)
    private LocalDate expiryDate;

    @Column(nullable = false)
    private int qty = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "batch_condition", nullable = false, length = 20)
    private BatchCondition condition = BatchCondition.SEALED;

    public Long getId() {
        return id;
    }

    public StoreProduct getStoreProduct() {
        return storeProduct;
    }

    public void setStoreProduct(StoreProduct storeProduct) {
        this.storeProduct = storeProduct;
    }

    public String getLotNo() {
        return lotNo;
    }

    public void setLotNo(String lotNo) {
        this.lotNo = lotNo;
    }

    public LocalDate getExpiryDate() {
        return expiryDate;
    }

    public void setExpiryDate(LocalDate expiryDate) {
        this.expiryDate = expiryDate;
    }

    public int getQty() {
        return qty;
    }

    public void setQty(int qty) {
        this.qty = qty;
    }

    public BatchCondition getCondition() {
        return condition;
    }

    public void setCondition(BatchCondition condition) {
        this.condition = condition;
    }
}
