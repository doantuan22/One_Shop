package com.oneshop.repository;

import com.oneshop.entity.CustomerFraudFlag;
import com.oneshop.entity.FraudFlagStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CustomerFraudFlagRepository extends JpaRepository<CustomerFraudFlag, Long> {

    List<CustomerFraudFlag> findByUserIdOrderByCreatedAtDescIdDesc(Long userId);

    long countByUserIdAndStatus(Long userId, FraudFlagStatus status);
}
