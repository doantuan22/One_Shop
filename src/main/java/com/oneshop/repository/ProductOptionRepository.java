package com.oneshop.repository;

import com.oneshop.entity.ProductOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProductOptionRepository extends JpaRepository<ProductOption, Long> {

    List<ProductOption> findByGroupIdOrderBySortOrderAscIdAsc(Long groupId);
}
