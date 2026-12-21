package com.oneshop.dto.response;

import java.math.BigDecimal;

/**
 * One cart line. In V3, it represents a SKU (Product) in the central cart.
 *
 * @param unitPrice current unified online price of the Product
 * @param originalPrice original price (if any, for discount display)
 * @param subtotal {@code unitPrice x quantity}, calculated by the server
 * @param variantLabel option values of the SKU, e.g. "Rosy Lips / 4.8g"; null for a standalone Product
 */
public record CartItemResponse(Long cartItemId, Long storeProductId, Long productId, String sku, String productName,
                               String imageUrl, BigDecimal unitPrice, BigDecimal originalPrice, int quantity, BigDecimal subtotal,
                               CartItemStatus status, String variantLabel) {

    public CartItemResponse(Long cartItemId, Long storeProductId, Long productId, String sku, String productName,
                            String imageUrl, BigDecimal unitPrice, BigDecimal originalPrice, int quantity, BigDecimal subtotal,
                            CartItemStatus status) {
        this(cartItemId, storeProductId, productId, sku, productName, imageUrl, unitPrice, originalPrice, quantity,
                subtotal, status, null);
    }

    public CartItemResponse(Long cartItemId, Long storeProductId, Long productId, String sku, String productName,
                            String imageUrl, BigDecimal unitPrice, int quantity, BigDecimal subtotal,
                            CartItemStatus status) {
        this(cartItemId, storeProductId, productId, sku, productName, imageUrl, unitPrice, null, quantity, subtotal, status);
    }

    /** Only a line that can be bought right now may be chosen for checkout. */
    public boolean selectable() {
        return status == CartItemStatus.AVAILABLE;
    }
}
