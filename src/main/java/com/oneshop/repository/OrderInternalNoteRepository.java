package com.oneshop.repository;

import com.oneshop.entity.OrderInternalNote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderInternalNoteRepository extends JpaRepository<OrderInternalNote, Long> {

    List<OrderInternalNote> findByOrderIdOrderByCreatedAtDescIdDesc(Long orderId);
}
