package com.oneshop.repository;

import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.StoreProduct;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StoreProductRepository extends JpaRepository<StoreProduct, Long> {

    long countByStoreId(Long storeId);

    /** Catalog of one Store (BR-04): only the StoreProducts of that Store with the given status. */
    @EntityGraph(attributePaths = "product")
    List<StoreProduct> findByStoreIdAndStatus(Long storeId, ActiveStatus status);

    /** Every StoreProduct of one Store whatever its status: the Staff/Admin inventory view. */
    @EntityGraph(attributePaths = "product")
    List<StoreProduct> findByStoreId(Long storeId);

    /** Chain-wide availability of a SKU: one row per Store that sells it. */
    @EntityGraph(attributePaths = "store")
    List<StoreProduct> findByProductIdAndStatus(Long productId, ActiveStatus status);

    Optional<StoreProduct> findByStoreIdAndProductId(Long storeId, Long productId);

    boolean existsByStoreIdAndProductId(Long storeId, Long productId);

    // ---- Client catalog. "Sellable" = StoreProduct ACTIVE at an ACTIVE Store (Roadmap V2 6.1). ----

    /**
     * Where the given SKUs are on sale: one query for a whole catalog page (no N+1). Whether the SKU itself is visible
     * is decided by the product query that produced the ids.
     */
    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where p.id in :productIds
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
            order by s.name, s.id""")
    List<StoreProduct> findSellableByProductIds(@Param("productIds") Collection<Long> productIds);

    /**
     * Catalog of ONE Store (BR-04): only its own ACTIVE StoreProducts, of SKUs the Client may see.
     *
     * @param keyword LIKE pattern, see {@link ProductRepository#searchVisible}
     */
    @Query(value = """
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
              join fetch p.category c join fetch p.brand b
            where s.id = :storeId
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
              and (lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\')
            order by p.name, p.id""",
            countQuery = """
            select count(sp) from StoreProduct sp join sp.store s join sp.product p join p.category c join p.brand b
            where s.id = :storeId
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
              and (lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\')""")
    Page<StoreProduct> searchSellableInStore(@Param("storeId") Long storeId, @Param("keyword") String keyword,
                                             @Param("categoryId") Long categoryId, @Param("brandId") Long brandId,
                                             Pageable pageable);

    /**
     * Home page "discover products", ONE Store: ids of its ACTIVE StoreProducts that are in stock (quantity is only
     * compared here, never returned). Ordered by id so that, for the same data, the candidate list is stable.
     */
    @Query("""
            select sp.id from StoreProduct sp join sp.store s join sp.product p
              join p.category c join p.brand b
            where s.id = :storeId
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and (sp.quantity - sp.reservedQuantity) > 0
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by sp.id""")
    List<Long> findInStockIdsInStore(@Param("storeId") Long storeId, Pageable pageable);

    /** The StoreProducts of an id list with Store, Product, Category and Brand: one query. */
    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
              join fetch p.category c join fetch p.brand b
            where sp.id in :ids""")
    List<StoreProduct> findWithProductByIdIn(@Param("ids") Collection<Long> ids);

    /** Light scalar projection of visible SKUs on sale at one Store. */
    @Query("""
            select new com.oneshop.repository.CatalogSkuRow(
                p.id, p.sku, p.name, g.id, g.name, p.variantLabel, p.price,
                case when (sp.quantity - sp.reservedQuantity) > 0 then true else false end
            )
            from StoreProduct sp join sp.store s join sp.product p
              join p.category c join p.brand b left join p.group g
            where s.id = :storeId
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
            order by p.name, p.id""")
    List<CatalogSkuRow> findSellableCatalogRowsInStore(@Param("storeId") Long storeId,
                                                       @Param("categoryId") Long categoryId,
                                                       @Param("brandId") Long brandId);

    /** Visible SKUs of the given product lines on sale at one Store (scalar projection). */
    @Query("""
            select new com.oneshop.repository.CatalogSkuRow(
                p.id, p.sku, p.name, g.id, g.name, p.variantLabel, p.price,
                case when (sp.quantity - sp.reservedQuantity) > 0 then true else false end
            )
            from StoreProduct sp join sp.store s join sp.product p
              join p.category c join p.brand b join p.group g
            where s.id = :storeId
              and g.id in :groupIds
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by p.name, p.id""")
    List<CatalogSkuRow> findSellableCatalogRowsInStoreByGroupIds(@Param("storeId") Long storeId,
                                                                 @Param("groupIds") Collection<Long> groupIds);

    /** Candidate cards (each line at most once) on sale and in stock at one Store, bounded by Pageable. */
    @Query("""
            select new com.oneshop.repository.RandomCardCandidate(min(p.id), g.id)
            from StoreProduct sp join sp.store s join sp.product p
              join p.category c join p.brand b left join p.group g
            where s.id = :storeId
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and (sp.quantity - sp.reservedQuantity) > 0
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            group by case when g.id is null then p.id else -g.id end, g.id
            order by min(sp.id)""")
    List<RandomCardCandidate> findInStockCardCandidatesInStore(@Param("storeId") Long storeId, Pageable pageable);

    /** Active StoreProducts for the given SKUs at one active Store, with Store and Product loaded. */
    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where s.id = :storeId
              and p.id in :productIds
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE""")
    List<StoreProduct> findSellableByStoreIdAndProductIdIn(@Param("storeId") Long storeId,
                                                           @Param("productIds") Collection<Long> productIds);

    /**
     * One StoreProduct, only if a customer may buy it right now: same "on sale" rule as the catalog (StoreProduct,
     * Store, Product, Category and Brand all ACTIVE). Used when something is put into a cart.
     */
    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
              join p.category c join p.brand b
            where sp.id = :id
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE""")
    Optional<StoreProduct> findSellableById(@Param("id") Long id);

    /** Which of the given StoreProducts are on sale right now (same rule): one query for a whole cart. */
    @Query("""
            select sp.id from StoreProduct sp join sp.store s join sp.product p join p.category c join p.brand b
            where sp.id in :ids
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE""")
    List<Long> findSellableIdsIn(@Param("ids") Collection<Long> ids);

    /**
     * V3 checkout candidates, ids only: every StoreProduct of the given SKUs that may supply an order right now
     * (StoreProduct, Store, Product, Category and Brand ACTIVE). Scalar ids on purpose: no entity is loaded, so the
     * locking read that follows in the same transaction returns the row as it is at that moment, not an older copy.
     */
    @Query("""
            select sp.id from StoreProduct sp join sp.store s join sp.product p join p.category c join p.brand b
            where p.id in :productIds
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by sp.id""")
    List<Long> findCheckoutCandidateIdsByProductIds(@Param("productIds") Collection<Long> productIds);

    /** Same candidates as entities (Store and Product fetched) for the read-only checkout preview. */
    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
              join p.category c join p.brand b
            where p.id in :productIds
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by sp.id""")
    List<StoreProduct> findCheckoutCandidatesByProductIds(@Param("productIds") Collection<Long> productIds);

    /**
     * Scalar projection for single-source selection before acquiring {@code PESSIMISTIC_WRITE} locks.
     * Avoids loading {@link StoreProduct} entities into the L1 cache under READ_COMMITTED before locking.
     */
    @Query("""
            select new com.oneshop.repository.CheckoutOfferRow(
                sp.id, s.id, s.storeType, s.deliveryEnabled, s.pickupEnabled, s.shippingRegion,
                s.expressDeliveryEnabled, s.provinceCity, p.id, (sp.quantity - sp.reservedQuantity)
            )
            from StoreProduct sp join sp.store s join sp.product p join p.category c join p.brand b
            where p.id in :productIds
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by s.id, sp.id""")
    List<CheckoutOfferRow> findCheckoutOfferRowsByProductIds(@Param("productIds") Collection<Long> productIds);

    // ---- Admin: every status, exact quantity. ----

    /**
     * Admin product-per-Store assignment list: every status, optional Store, optional SKU, and an optional
     * StoreProduct status (all three null/empty = unfiltered).
     */
    @Query(value = """
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where (:storeId is null or s.id = :storeId)
              and (:productId is null or p.id = :productId)
              and (:status is null or sp.status = :status)
            order by s.name, p.name, sp.id""",
            countQuery = """
            select count(sp) from StoreProduct sp
            where (:storeId is null or sp.store.id = :storeId)
              and (:productId is null or sp.product.id = :productId)
              and (:status is null or sp.status = :status)""")
    Page<StoreProduct> searchForAdmin(@Param("storeId") Long storeId, @Param("productId") Long productId,
                                      @Param("status") ActiveStatus status, Pageable pageable);

    /**
     * Chain-wide inventory console (admin/inventory): same breadth as {@link #searchForAdmin} (all statuses)
     * plus a contains-filter over SKU / product name / Store name and a quantity level
     * (all / out = 0 / low = 1..threshold / ok = above threshold). Ordering is chosen by the {@code sort}
     * parameter (name, qty_desc, qty_asc); the stable Phase 6 ordering stays the fallback.
     */
    @Query(value = """
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where (:storeId is null or s.id = :storeId)
              and (:like = '' or lower(p.sku) like :like escape '!' or lower(p.name) like :like escape '!'
                or lower(s.name) like :like escape '!')
              and (:level = 'all' or (:level = 'out' and sp.quantity = 0)
                or (:level = 'low' and sp.quantity between 1 and :threshold)
                or (:level = 'ok' and sp.quantity > :threshold))
            order by (case when :sort = 'qty_desc' then sp.quantity end) desc,
                     (case when :sort = 'qty_asc' then sp.quantity end) asc,
                     s.name, p.name, sp.id""",
            countQuery = """
            select count(sp) from StoreProduct sp join sp.store s join sp.product p
            where (:storeId is null or s.id = :storeId)
              and (:like = '' or lower(p.sku) like :like escape '!' or lower(p.name) like :like escape '!'
                or lower(s.name) like :like escape '!')
              and (:level = 'all' or (:level = 'out' and sp.quantity = 0)
                or (:level = 'low' and sp.quantity between 1 and :threshold)
                or (:level = 'ok' and sp.quantity > :threshold))""")
    Page<StoreProduct> searchInventory(@Param("storeId") Long storeId, @Param("like") String like,
                                       @Param("level") String level, @Param("threshold") int threshold,
                                       @Param("sort") String sort, Pageable pageable);

    /** Same console breadth for the Staff Store scope: {@code storeIds} replaces the single Store filter. */
    @Query(value = """
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where s.id in :storeIds
              and (:like = '' or lower(p.sku) like :like escape '!' or lower(p.name) like :like escape '!'
                or lower(s.name) like :like escape '!')
              and (:level = 'all' or (:level = 'out' and sp.quantity = 0)
                or (:level = 'low' and sp.quantity between 1 and :threshold)
                or (:level = 'ok' and sp.quantity > :threshold))
            order by (case when :sort = 'qty_desc' then sp.quantity end) desc,
                     (case when :sort = 'qty_asc' then sp.quantity end) asc,
                     s.name, p.name, sp.id""",
            countQuery = """
            select count(sp) from StoreProduct sp join sp.store s join sp.product p
            where s.id in :storeIds
              and (:like = '' or lower(p.sku) like :like escape '!' or lower(p.name) like :like escape '!'
                or lower(s.name) like :like escape '!')
              and (:level = 'all' or (:level = 'out' and sp.quantity = 0)
                or (:level = 'low' and sp.quantity between 1 and :threshold)
                or (:level = 'ok' and sp.quantity > :threshold))""")
    Page<StoreProduct> searchForStaffStores(@Param("storeIds") Collection<Long> storeIds, @Param("like") String like,
                                            @Param("level") String level, @Param("threshold") int threshold,
                                            @Param("sort") String sort, Pageable pageable);

    /** Low rows of the inventory summary: ACTIVE StoreProducts at the chosen breadth with 1..threshold quantity. */
    @Query("select count(sp) from StoreProduct sp where (:storeId is null or sp.store.id = :storeId)"
            + " and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE and sp.quantity between 1 and :threshold")
    long countLowByStoreId(@Param("storeId") Long storeId, @Param("threshold") int threshold);

    /** Out rows of the inventory summary: ACTIVE StoreProducts with quantity 0 at the chosen breadth. */
    @Query("select count(sp) from StoreProduct sp where (:storeId is null or sp.store.id = :storeId)"
            + " and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE and sp.quantity = 0")
    long countOutByStoreId(@Param("storeId") Long storeId);

    long countByStoreIdIn(Collection<Long> storeIds);

    @EntityGraph(attributePaths = {"store", "product"})
    Optional<StoreProduct> findWithStoreAndProductById(Long id);

    /** Staff lookup: allowed Store ids are resolved by the service from ACTIVE assignments, never browser input. */
    @EntityGraph(attributePaths = {"store", "product"})
    Optional<StoreProduct> findByIdAndStoreIdIn(Long id, Collection<Long> storeIds);

    /** Exact Staff stock, all statuses, restricted to server-resolved assignments before pagination/count. */
    @EntityGraph(attributePaths = {"store", "product"})
    Page<StoreProduct> findByStoreIdInOrderByStoreNameAscProductNameAscIdAsc(Collection<Long> storeIds, Pageable pageable);

    /** Dashboard inventory counts of active StoreProducts at an assigned Store. Zero is counted separately. */
    long countByStoreIdAndStatusAndQuantityBetween(Long storeId, ActiveStatus status, int min, int max);

    long countByStoreIdAndStatusAndQuantity(Long storeId, ActiveStatus status, int quantity);

    // ---- Locking: used by stock changes (InventoryService) and by Phase 8 Checkout. ----

    /**
     * Loads one StoreProduct with {@code PESSIMISTIC_WRITE}. Must be called inside a
     * transaction; the row stays locked until that transaction ends (Roadmap V2 8.2).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select sp from StoreProduct sp where sp.id = :id")
    Optional<StoreProduct> findByIdForUpdate(@Param("id") Long id);

    /**
     * Loads several StoreProducts with {@code PESSIMISTIC_WRITE}. Rows are always locked in ascending id order so two
     * checkouts that share SKUs cannot deadlock by locking them in opposite order.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select sp from StoreProduct sp where sp.id in :ids order by sp.id")
    List<StoreProduct> findAllByIdForUpdate(@Param("ids") Collection<Long> ids);

    /** Plain (non-locking) id lookup through UQ(store_id, product_id); never locks rows of other stores. */
    @Query("select sp.id from StoreProduct sp where sp.store.id = :storeId and sp.product.id in :productIds order by sp.id")
    List<Long> findIdsByStoreIdAndProductIdIn(@Param("storeId") Long storeId,
                                              @Param("productIds") Collection<Long> productIds);

    /**
     * Locks only the chosen fulfillment source's {@code store_products} rows for the demanded SKUs in ascending id
     * order. The ids are resolved first without a lock: a locking predicate scan on the primary key would also lock
     * (and wait on) the rows of other stores under InnoDB.
     */
    default List<StoreProduct> findByStoreIdAndProductIdInForUpdate(Long storeId, Collection<Long> productIds) {
        List<Long> ids = findIdsByStoreIdAndProductIdIn(storeId, productIds);
        return ids.isEmpty() ? List.of() : findAllByIdForUpdate(ids);
    }

    // ---- D3: min/max replenishment alerts ----

    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where s.id in :storeIds
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.quantity <= sp.minStock
            order by (sp.quantity - sp.minStock) asc, sp.quantity asc, s.name asc, p.name asc, sp.id asc""")
    List<StoreProduct> findLowStockAlerts(@Param("storeIds") Collection<Long> storeIds);

    @Query("""
            select sp from StoreProduct sp join fetch sp.store s join fetch sp.product p
            where s.storeType = com.oneshop.entity.StoreType.RETAIL_STORE
              and s.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
              and sp.quantity <= sp.minStock
            order by (sp.quantity - sp.minStock) asc, sp.quantity asc, s.name asc, p.name asc, sp.id asc""")
    List<StoreProduct> findRetailLowStockAlerts();
}
