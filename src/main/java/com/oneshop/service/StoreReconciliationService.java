package com.oneshop.service;

import com.oneshop.dto.response.StoreReconciliationPaymentLine;
import com.oneshop.dto.response.StoreReconciliationResponse;
import com.oneshop.dto.response.StoreReconciliationStaffRow;
import com.oneshop.dto.response.StoreResponse;
import com.oneshop.entity.Payment;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.repository.PaymentRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.query.SqlDayRange;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * End-of-day reconciliation for a STORE_MANAGER: successful PAY_AT_STORE / COD collections of the manager's assigned
 * branch on one calendar day, grouped per staff member who actually collected the money ({@code collected_by_user_id}).
 * The Store scope comes from the account's ACTIVE assignments, never from a request parameter; national warehouse COD
 * is naturally outside a retail branch's assigned Stores.
 */
@Service
public class StoreReconciliationService {

    /** Offline methods where a staff member physically hands over/collects money (ONLINE is gateway money). */
    static final List<PaymentMethod> OFFLINE_METHODS = List.of(PaymentMethod.PAY_AT_STORE, PaymentMethod.COD);

    private final PaymentRepository payments;
    private final StoreService stores;
    private final UserRepository users;
    private final Clock clock;

    public StoreReconciliationService(PaymentRepository payments, StoreService stores, UserRepository users, Clock clock) {
        this.payments = payments;
        this.stores = stores;
        this.users = users;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public StoreReconciliationResponse forManager(String managerEmail, LocalDate date, Long staffId) {
        User manager = users.findByEmail(managerEmail)
                .filter(u -> u.isActive() && u.getRole() != null
                        && u.getRole().getName() == RoleName.STORE_MANAGER)
                .orElseThrow(() -> new AccessDeniedException("Chỉ quản lý chi nhánh được xem đối soát thu ngân."));
        List<StoreResponse> assigned = stores.getAssignedStores(manager.getEmail());
        if (assigned == null || assigned.isEmpty()) {
            throw new AccessDeniedException("Tài khoản chưa được phân công chi nhánh hoạt động.");
        }
        List<Long> storeIds = assigned.stream().map(StoreResponse::id).toList();
        LocalDate day = date == null ? LocalDate.now(clock) : date;
        SqlDayRange range = SqlDayRange.of(day, day);
        LocalDateTime from = range.fromInclusive();
        LocalDateTime to = range.toExclusive();

        List<Payment> collected = payments.findCollectedOfflineForStores(OFFLINE_METHODS, storeIds, from, to).stream()
                .filter(p -> p.getCollectedBy() != null)
                .filter(p -> staffId == null || staffId.equals(p.getCollectedBy().getId()))
                .toList();

        Map<Long, List<Payment>> byStaff = collected.stream().collect(Collectors.groupingBy(
                p -> p.getCollectedBy().getId(), LinkedHashMap::new, Collectors.toList()));

        List<StoreReconciliationStaffRow> staffRows = new ArrayList<>();
        for (Map.Entry<Long, List<Payment>> entry : byStaff.entrySet()) {
            List<Payment> rows = entry.getValue();
            User collector = rows.getFirst().getCollectedBy();
            List<StoreReconciliationPaymentLine> lines = rows.stream()
                    .sorted(Comparator.comparing(Payment::getPaidAt, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(Payment::getId))
                    .map(p -> new StoreReconciliationPaymentLine(p.getId(), p.getOrder().getId(), p.getAmount(),
                            p.getMethod(), p.getPaidAt(), p.getTransactionCode()))
                    .toList();
            BigDecimal total = rows.stream().map(Payment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            staffRows.add(new StoreReconciliationStaffRow(collector.getId(), collector.getFullName(),
                    collector.getEmail(), rows.size(), total, lines));
        }
        staffRows.sort(Comparator.comparing(StoreReconciliationStaffRow::fullName,
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparing(StoreReconciliationStaffRow::userId));
        BigDecimal grandTotal = staffRows.stream().map(StoreReconciliationStaffRow::totalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int count = staffRows.stream().mapToInt(StoreReconciliationStaffRow::paymentCount).sum();
        return new StoreReconciliationResponse(day, assigned.stream().map(StoreResponse::name).toList(), staffRows,
                count, grandTotal);
    }
}
