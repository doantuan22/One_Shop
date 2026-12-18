package com.oneshop.repository;

import com.oneshop.entity.OrderOtpVerification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface OrderOtpVerificationRepository extends JpaRepository<OrderOtpVerification, Long> {

    Optional<OrderOtpVerification> findFirstByOrderIdAndVerifiedAtIsNullOrderByIdDesc(Long orderId);

    Optional<OrderOtpVerification> findFirstByCheckoutSessionIdAndVerifiedAtIsNullOrderByIdDesc(Long checkoutId);

    Optional<OrderOtpVerification> findFirstByCheckoutRefAndPhoneOrderByIdDesc(String checkoutRef, String phone);
}
