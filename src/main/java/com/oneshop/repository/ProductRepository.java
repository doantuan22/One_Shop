package com.oneshop.repository;

import com.oneshop.entity.Product;
import com.oneshop.entity.ProductStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id=:id")
    Optional<Product> findByIdForUpdate(@Param("id") Long id);

    @EntityGraph(attributePaths = {"category", "brand"})
    Page<Product> findByStatus(ProductStatus status, Pageable pageable);

    @EntityGraph(attributePaths = {"category", "brand"})
    Optional<Product> findByIdAndStatus(Long id, ProductStatus status);

    Optional<Product> findBySku(String sku);

    boolean existsBySku(String sku);

    boolean existsBySkuAndIdNot(String sku, Long id);

    /**
     * Chain-wide catalog of the Client: SKUs that are ACTIVE and whose Category and Brand are ACTIVE, whether or not a
     * Store sells them at the moment.
     *
     * @param keyword LIKE pattern (already lower-cased and escaped with {@code \}) matched on name and SKU; pass
     *                {@code "%"} for no keyword
     */
    @Query(value = """
            select p from Product p join fetch p.category c join fetch p.brand b
            where p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
              and (lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\')
            order by p.name, p.id""",
            countQuery = """
            select count(p) from Product p join p.category c join p.brand b
            where p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
              and (lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\')""")
    Page<Product> searchVisible(@Param("keyword") String keyword, @Param("categoryId") Long categoryId,
                                @Param("brandId") Long brandId, Pageable pageable);

    /**
     * Home page "discover products", whole chain: ids of the visible SKUs that at least one ACTIVE Store has in stock
     * (the quantity is only compared here). Ordered by id so that, for the same data, the candidate list is stable.
     */
    @Query("""
            select p.id from Product p join p.category c join p.brand b
            where p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and exists (select 1 from StoreProduct sp
                          where sp.product = p
                            and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
                            and (sp.quantity - sp.reservedQuantity) > 0
                            and sp.store.status = com.oneshop.entity.ActiveStatus.ACTIVE)
            order by p.id""")
    List<Long> findSellableInStockIds(Pageable pageable);

    /** The visible SKUs of an id list with Category and Brand, one query (the caller restores its own order). */
    @Query("""
            select p from Product p join fetch p.category c join fetch p.brand b
            where p.id in :ids
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE""")
    List<Product> findVisibleByIdIn(@Param("ids") java.util.Collection<Long> ids);

    /** Number of visible cards per Brand (id, count) for the Brands that have at least one; a line counts once. */
    @Query("""
            select b.id, count(distinct case when g.id is null then p.id else -g.id end)
            from Product p join p.category c join p.brand b left join p.group g
            where p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            group by b.id""")
    List<Object[]> countVisibleByBrand();

    /** Light scalar projection of visible SKUs in chain scope (no description LOB, no entities). */
    @Query("""
            select new com.oneshop.repository.CatalogSkuRow(
                p.id, p.sku, p.name, g.id, g.name, p.variantLabel, p.price,
                case when exists (
                    select 1 from StoreProduct sp
                    where sp.product = p
                      and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
                      and (sp.quantity - sp.reservedQuantity) > 0
                      and sp.store.status = com.oneshop.entity.ActiveStatus.ACTIVE
                ) then true else false end
            )
            from Product p join p.category c join p.brand b left join p.group g
            where p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
            order by p.name, p.id""")
    List<CatalogSkuRow> findVisibleCatalogRows(@Param("categoryId") Long categoryId,
                                               @Param("brandId") Long brandId);

    /** Visible SKUs of the given product lines in chain scope (scalar projection). */
    @Query("""
            select new com.oneshop.repository.CatalogSkuRow(
                p.id, p.sku, p.name, g.id, g.name, p.variantLabel, p.price,
                case when exists (
                    select 1 from StoreProduct sp
                    where sp.product = p
                      and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
                      and (sp.quantity - sp.reservedQuantity) > 0
                      and sp.store.status = com.oneshop.entity.ActiveStatus.ACTIVE
                ) then true else false end
            )
            from Product p join p.category c join p.brand b join p.group g
            where g.id in :groupIds
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by p.name, p.id""")
    List<CatalogSkuRow> findVisibleCatalogRowsByGroupIds(@Param("groupIds") java.util.Collection<Long> groupIds);

    /** Candidate cards (each line at most once) in chain scope with at least one in-stock SKU, bounded by Pageable. */
    @Query("""
            select new com.oneshop.repository.RandomCardCandidate(min(p.id), g.id)
            from Product p join p.category c join p.brand b left join p.group g
            where p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and exists (select 1 from StoreProduct sp
                          where sp.product = p
                            and sp.status = com.oneshop.entity.ActiveStatus.ACTIVE
                            and (sp.quantity - sp.reservedQuantity) > 0
                            and sp.store.status = com.oneshop.entity.ActiveStatus.ACTIVE)
            group by case when g.id is null then p.id else -g.id end, g.id
            order by min(p.id)""")
    List<RandomCardCandidate> findSellableInStockCardCandidates(Pageable pageable);

    /** One SKU as the Client may see it: ACTIVE, in an ACTIVE Category and Brand. */
    @Query("""
            select p from Product p join fetch p.category c join fetch p.brand b
            where p.id = :id
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE""")
    Optional<Product> findVisibleById(@Param("id") Long id);

    /** The variants of a product line the Client may see: same rule as {@link #findVisibleById}. */
    @Query("""
            select p from Product p join p.category c join p.brand b
            where p.group.id = :groupId
              and p.status = com.oneshop.entity.ProductStatus.ACTIVE
              and c.status = com.oneshop.entity.VisibilityStatus.ACTIVE
              and b.status = com.oneshop.entity.VisibilityStatus.ACTIVE
            order by p.price, p.id""")
    List<Product> findVisibleByGroupId(@Param("groupId") Long groupId);

    /** Admin: every variant of a product line, whatever its status. */
    List<Product> findByGroupIdOrderByIdAsc(Long groupId);

    /** Admin list: every status. */
    @Query(value = """
            select p from Product p join fetch p.category c join fetch p.brand b
            where lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\'
            order by p.name, p.id""",
            countQuery = """
            select count(p) from Product p
            where lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\'""")
    Page<Product> searchAll(@Param("keyword") String keyword, Pageable pageable);

    /**
     * Admin product console search: same text rule as {@link #searchAll} (every status) plus optional
     * Category, Brand and Product status filters (null = no filter). Stable name ordering.
     */
    @Query(value = """
            select p from Product p join fetch p.category c join fetch p.brand b
            where (lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\')
              and (:categoryId is null or c.id = :categoryId)
              and (:brandId is null or b.id = :brandId)
              and (:status is null or p.status = :status)
            order by p.name, p.id""",
            countQuery = """
            select count(p) from Product p
            where (lower(p.name) like :keyword escape '\\' or lower(p.sku) like :keyword escape '\\')
              and (:categoryId is null or p.category.id = :categoryId)
              and (:brandId is null or p.brand.id = :brandId)
              and (:status is null or p.status = :status)""")
    Page<Product> searchAdminProducts(@Param("keyword") String keyword, @Param("categoryId") Long categoryId,
                                      @Param("brandId") Long brandId,
                                      @Param("status") com.oneshop.entity.ProductStatus status, Pageable pageable);

    /** Choices of the Admin StoreProduct form. */
    List<Product> findByStatusNotOrderByName(ProductStatus status);
}
