package com.oneshop.repository;

import com.oneshop.entity.ShippingRegion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.Optional;

public interface ShippingRegionRepository extends JpaRepository<ShippingRegion, String> {
    // Read a fresh quote even when the preview and confirmation share a persistence context.
    @Query("select new com.oneshop.entity.ShippingRegion(r.code, r.fee, r.threshold) from ShippingRegion r where r.code = :code")
    Optional<ShippingRegion> rate(String code);
}
