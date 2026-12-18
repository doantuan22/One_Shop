package com.oneshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * FEFO batch allocation values ({@code oneshop.fefo.*}, D2).
 *
 * <p>{@code min-shelf-life-days}: minimum remaining shelf life, counted from today, for a SEALED batch to be
 * sellable. A batch whose expiry date is earlier than {@code today + minShelfLifeDays} is skipped by FEFO and is
 * not included in {@code store_products.quantity}.
 */
@ConfigurationProperties(prefix = "oneshop.fefo")
public class ShelfLifeProperties {

    private int minShelfLifeDays = 30;

    public int getMinShelfLifeDays() {
        return minShelfLifeDays;
    }

    public void setMinShelfLifeDays(int minShelfLifeDays) {
        this.minShelfLifeDays = minShelfLifeDays;
    }
}
