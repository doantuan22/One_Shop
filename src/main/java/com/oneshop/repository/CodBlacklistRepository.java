package com.oneshop.repository;

import com.oneshop.entity.CodBlacklist;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CodBlacklistRepository extends JpaRepository<CodBlacklist, Long> {

    boolean existsByPhone(String phone);

    boolean existsByAddressHash(String addressHash);

    Optional<CodBlacklist> findByPhoneAndAddressHash(String phone, String addressHash);
}
