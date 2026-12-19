package com.oneshop.repository;

import com.oneshop.entity.OrderOtpVerification;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface OrderOtpVerificationRepository extends JpaRepository<OrderOtpVerification, Long> {

    Optional<OrderOtpVerification> findFirstByOrderIdAndVerifiedAtIsNullOrderByIdDesc(Long orderId);

    Optional<OrderOtpVerification> findFirstByCheckoutSessionIdAndVerifiedAtIsNullOrderByIdDesc(Long checkoutId);

    Optional<OrderOtpVerification> findFirstByCheckoutRefAndPhoneOrderByIdDesc(String checkoutRef, String phone);

    /** The newest code of this account for one checkout form (it may be verified, expired or used up: the caller checks). */
    Optional<OrderOtpVerification> findFirstByUserIdAndCheckoutRefOrderByIdDesc(Long userId, String checkoutRef);

    /** Locking lookup of the newest code for verification so concurrent attempts serialize. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<OrderOtpVerification> findTopByUserIdAndCheckoutRefOrderByIdDesc(Long userId, String checkoutRef);

    /** The newest code ever sent to this account, used or not (resend cool-down). */
    Optional<OrderOtpVerification> findFirstByUserIdOrderByIdDesc(Long userId);

    long countByUserIdAndCreatedAtAfter(Long userId, LocalDateTime since);

    /** Marks one code verified exactly once: 1 when this call marked it, 0 when someone else already did. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update OrderOtpVerification o set o.verifiedAt = :now where o.id = :id and o.verifiedAt is null")
    int markVerified(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update OrderOtpVerification o set o.attempts = o.attempts + 1 where o.id = :id")
    int addAttempt(@Param("id") Long id);
}
