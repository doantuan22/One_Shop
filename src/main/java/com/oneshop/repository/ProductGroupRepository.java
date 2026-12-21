package com.oneshop.repository;

import com.oneshop.entity.ProductGroup;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ProductGroupRepository extends JpaRepository<ProductGroup, Long> {

    /** Every change to a group, its options or its variants takes this lock first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from ProductGroup g where g.id = :id")
    Optional<ProductGroup> findByIdForUpdate(@Param("id") Long id);

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);
}
