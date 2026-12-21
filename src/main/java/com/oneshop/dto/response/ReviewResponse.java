package com.oneshop.dto.response;

import java.time.LocalDateTime;

/**
 * A visible review. Only the reviewer's display name is exposed, never the e-mail. {@code reply} is the Store's
 * answer (null when none); {@code replyStoreName} is the verified OrderItem Fulfillment's Store (null for unknown source), and the
 * name of the person who answered is never exposed.
 *
 * @param variantLabel option values of the reviewed SKU, e.g. "Rosy Lips / 4.8g"; null for a standalone Product
 */
public record ReviewResponse(Long id, String reviewerName, int rating, String comment, LocalDateTime createdAt,
                             String reply, LocalDateTime repliedAt, String replyStoreName, String variantLabel) {

    public ReviewResponse(Long id, String reviewerName, int rating, String comment, LocalDateTime createdAt,
                          String reply, LocalDateTime repliedAt, String replyStoreName) {
        this(id, reviewerName, rating, comment, createdAt, reply, repliedAt, replyStoreName, null);
    }
}
