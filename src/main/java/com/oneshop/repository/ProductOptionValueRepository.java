package com.oneshop.repository;

import com.oneshop.entity.ProductOptionValue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ProductOptionValueRepository extends JpaRepository<ProductOptionValue, Long> {

    /** All values of all options of a group, in display order. */
    @Query("""
            select v from ProductOptionValue v join fetch v.option o
            where o.group.id = :groupId
            order by o.sortOrder, o.id, v.sortOrder, v.id""")
    List<ProductOptionValue> findByGroupId(@Param("groupId") Long groupId);
}
