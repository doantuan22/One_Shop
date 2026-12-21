package com.oneshop.entity;

/** How the choices of a {@link ProductOption} are shown to customers. */
public enum VariantDisplayType {
    /** The value as text, e.g. "50ml". */
    TEXT,
    /** A colour swatch ({@link ProductOptionValue#getColorHex()}) next to the text. */
    COLOR,
    /** The primary image of the variant next to the text. */
    IMAGE
}
