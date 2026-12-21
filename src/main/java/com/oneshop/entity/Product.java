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

import java.math.BigDecimal;

/**
 * One sellable SKU, shared by the whole chain (V3). {@link #price} is its one online selling price across all Stores.
 * A SKU that comes in several volumes / colours / types belongs to a {@link ProductGroup} and is one variant of it; a SKU
 * without a group is sold on its own. {@link #name} is always the full name of this very SKU, variant included.
 * Physical quantity and Store-specific selling status live in {@link StoreProduct}.
 */
@Entity
@Table(name = "products")
public class Product extends TimestampedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "product_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "brand_id", nullable = false)
    private Brand brand;

    @Column(nullable = false, unique = true, length = 50)
    private String sku;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(columnDefinition = "LONGTEXT")
    private String description;

    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal price = BigDecimal.ZERO;

    @Column(name = "original_price", precision = 18, scale = 2)
    private BigDecimal originalPrice;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ProductStatus status = ProductStatus.ACTIVE;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "group_id")
    private ProductGroup group;

    /** Value ids ordered by option id, joined with "-": makes a combination unique inside its group. */
    @Column(name = "variant_key", length = 100)
    private String variantKey;

    /** Option values in display order, e.g. "Rosy Lips / 4.8g". */
    @Column(name = "variant_label")
    private String variantLabel;

    public Long getId() {
        return id;
    }

    public ProductGroup getGroup() {
        return group;
    }

    public String getVariantKey() {
        return variantKey;
    }

    public String getVariantLabel() {
        return variantLabel;
    }

    /** Joins a product line; the three columns are always set together (CK_products_variant). */
    public void joinGroup(ProductGroup group, String variantKey, String variantLabel) {
        this.group = java.util.Objects.requireNonNull(group);
        this.variantKey = java.util.Objects.requireNonNull(variantKey);
        this.variantLabel = java.util.Objects.requireNonNull(variantLabel);
    }

    /** Becomes a standalone product again. */
    public void leaveGroup() {
        this.group = null;
        this.variantKey = null;
        this.variantLabel = null;
    }

    public Category getCategory() {
        return category;
    }

    public void setCategory(Category category) {
        this.category = category;
    }

    public Brand getBrand() {
        return brand;
    }

    public void setBrand(Brand brand) {
        this.brand = brand;
    }

    public String getSku() {
        return sku;
    }

    public void setSku(String sku) {
        this.sku = sku;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public BigDecimal getOriginalPrice() {
        return originalPrice;
    }

    public void setOriginalPrice(BigDecimal originalPrice) {
        this.originalPrice = originalPrice;
    }

    public ProductStatus getStatus() {
        return status;
    }

    public void setStatus(ProductStatus status) {
        this.status = status;
    }
}
