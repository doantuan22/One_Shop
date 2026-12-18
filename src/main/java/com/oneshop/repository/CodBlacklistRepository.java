package com.oneshop.repository;

import com.oneshop.entity.CodBlacklist;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface CodBlacklistRepository extends JpaRepository<CodBlacklist, Long> {

    /**
     * Exact-match check against {@code cod_blacklist}: matches a phone-only entry ({@code addressHash IS NULL}),
     * an address-only entry ({@code phone IS NULL}), or a composite ({@code phone + addressHash}) entry.
     * Never matches a composite entry by phone alone or addressHash alone.
     */
    @Query("""
            select count(b) > 0 from CodBlacklist b
            where (:phone is not null and b.phone = :phone and b.addressHash is null)
               or (:addressHash is not null and b.phone is null and b.addressHash = :addressHash)
               or (:phone is not null and :addressHash is not null and b.phone = :phone and b.addressHash = :addressHash)
            """)
    boolean isBlacklisted(@Param("phone") String phone, @Param("addressHash") String addressHash);

    @Query("""
            select b from CodBlacklist b
            where ((:phone is null and b.phone is null) or b.phone = :phone)
              and ((:addressHash is null and b.addressHash is null) or b.addressHash = :addressHash)
            """)
    Optional<CodBlacklist> findExact(@Param("phone") String phone, @Param("addressHash") String addressHash);

    /**
     * Admin paged search over phone, addressHash, and reason (pass {@code like = ""} to list all).
     */
    @EntityGraph(attributePaths = "createdBy")
    @Query(value = """
            select b from CodBlacklist b
            where (:like = ''
                   or (b.phone is not null and lower(b.phone) like :like escape '!')
                   or (b.addressHash is not null and lower(b.addressHash) like :like escape '!')
                   or lower(b.reason) like :like escape '!')
            order by b.createdAt desc, b.id desc
            """,
            countQuery = """
            select count(b) from CodBlacklist b
            where (:like = ''
                   or (b.phone is not null and lower(b.phone) like :like escape '!')
                   or (b.addressHash is not null and lower(b.addressHash) like :like escape '!')
                   or lower(b.reason) like :like escape '!')
            """)
    Page<CodBlacklist> searchAdmin(@Param("like") String like, Pageable pageable);
}
