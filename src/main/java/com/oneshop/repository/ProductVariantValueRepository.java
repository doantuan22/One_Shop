package com.oneshop.repository;

import com.oneshop.entity.ProductVariantValue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface ProductVariantValueRepository extends JpaRepository<ProductVariantValue, Long> {

    /** The option values of the given SKUs with option and value loaded, in display order. */
    @Query("""
            select pv from ProductVariantValue pv join fetch pv.option o join fetch pv.value v
            where pv.product.id in :productIds
            order by o.sortOrder, o.id, v.sortOrder, v.id, pv.product.id""")
    List<ProductVariantValue> findByProductIds(@Param("productIds") Collection<Long> productIds);

    boolean existsByValueId(Long valueId);
}
