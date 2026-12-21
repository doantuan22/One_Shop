package com.oneshop.repository;

/**
 * One candidate card for random home-page selection: either a standalone SKU ({@code groupId == null}) or a product
 * line ({@code groupId != null}) represented by its lowest in-stock SKU id.
 */
public record RandomCardCandidate(Long minProductId, Long groupId) {
}
