package com.oneshop.repository;

import com.oneshop.entity.StockReservation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Pageable;
import java.time.LocalDateTime;
import java.util.List;

public interface StockReservationRepository extends JpaRepository<StockReservation, Long> {
    // All transitions are serialized by the owning order's write lock.
    List<StockReservation> findByOrderIdOrderByStoreProductId(Long orderId);

    @Query("""
            select distinct r.orderId from StockReservation r
            where r.status = 'ACTIVE' and r.expiresAt <= :now and r.orderId > :afterId
            order by r.orderId
            """)
    List<Long> findExpiredOrderIds(LocalDateTime now, long afterId, Pageable page);

    @Query(value = """
            select s.store_product_id from store_products s
            left join stock_reservations r on r.store_product_id=s.store_product_id and r.status='ACTIVE'
            group by s.store_product_id, s.reserved_quantity
            having s.reserved_quantity <> coalesce(sum(r.quantity), 0)
            """, nativeQuery = true)
    List<Long> findInconsistentStockIds();

    @Query("""
            select coalesce(sum(r.quantity), 0) from StockReservation r
            where r.storeProductId = :stockId and r.status = 'ACTIVE'
            """)
    long sumActiveQuantity(long stockId);
}
