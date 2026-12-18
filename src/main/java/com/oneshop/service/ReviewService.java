package com.oneshop.service;

import com.oneshop.dto.request.ReviewRequest;
import com.oneshop.dto.response.ProductReviewsResponse;
import com.oneshop.dto.response.ReviewResponse;
import com.oneshop.dto.response.ReviewableItemResponse;
import java.util.List;

/** V3-BE-06: one review per received OrderItem. */
public interface ReviewService {
    /** Customer identity comes from authentication. Optional orderId/productId are checked context, never authority. */
    ReviewResponse submit(String email, ReviewRequest request, Long orderId);
    ProductReviewsResponse getProductReviews(Long productId);
    boolean canReview(String emailOrNull, Long productId);
    List<ReviewableItemResponse> getProductReviewItems(String emailOrNull, Long productId);
    List<ReviewableItemResponse> getOrderReviewItems(String email, Long orderId);
    /** ADMIN and CS_AGENT reply without a store assignment. */
    void reply(Long reviewId, String text);
}
