package com.oneshop.repository;

import com.oneshop.entity.Product;
import com.oneshop.entity.ProductGroup;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductGroupRepository extends JpaRepository<ProductGroup, Long> {

    /** Every change to a group, its options or its variants takes this lock first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from ProductGroup g where g.id = :id")
    Optional<ProductGroup> findByIdForUpdate(@Param("id") Long id);

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);

    @Query("select p.group.id from Product p where p.id = :id")
    Optional<Long> membership(Long id);

    // A current read even if the membership probe opened a repeatable-read snapshot before the lock.
    @Query(value = """
            select product_id from products where group_id = :groupId and name = :name
            and product_id <> :exceptId limit 1 for update""", nativeQuery = true)
    Optional<Long> siblingNamed(Long groupId, String name, long exceptId);

    @Query("select p.id from Product p where p.group.id = :id order by p.id")
    List<Long> variantIds(Long id);

    @Query("select p from Product p join fetch p.group where p.id in :ids")
    List<Product> groupedProducts(Collection<Long> ids);

    @Query("select g from ProductGroup g join fetch g.category join fetch g.brand order by g.name, g.id")
    List<ProductGroup> orderedGroups();

    interface SearchRow {
        Long getGroupId();
        String getSku();
        String getName();
    }

    @Query("select p.group.id as groupId, p.sku as sku, p.name as name from Product p where p.group is not null")
    List<SearchRow> variantIndex();

    @Query("""
            select p from Product p where p.group is null and p.category.id = :categoryId
            and p.brand.id = :brandId order by p.name, p.id""")
    List<Product> candidates(Long categoryId, Long brandId);
}
