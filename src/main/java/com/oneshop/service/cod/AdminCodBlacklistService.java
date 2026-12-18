package com.oneshop.service.cod;

import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.entity.CodBlacklist;
import com.oneshop.entity.Order;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.query.Paging;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * Administrator management of COD anti-fraud blacklist entries (D1b): paged list/search, creation from phone/address
 * or from an existing order (always canonicalizing via {@link CodPolicyService} and rejecting duplicates via
 * {@link CodBlacklistRepository#findExact}), and removal.
 */
@Service
@PreAuthorize("hasRole('ADMIN')")
@Transactional(readOnly = true)
public class AdminCodBlacklistService {

    public static final int REASON_MAX = 500;
    public static final int PHONE_MAX = 20;
    private static final int PAGE_SIZE = 20;

    /** Target fields extracted when blacklisting from an existing Order. */
    public enum TargetScope {
        BOTH,
        PHONE,
        ADDRESS
    }

    public record Entry(
            Long id,
            String phone,
            String addressHash,
            String reason,
            String createdByEmail,
            String createdByName,
            LocalDateTime createdAt) {

        public String scopeLabel() {
            if (phone != null && addressHash != null) {
                return "SĐT + Địa chỉ";
            }
            if (phone != null) {
                return "Chỉ SĐT";
            }
            return "Chỉ địa chỉ";
        }
    }

    private final CodBlacklistRepository blacklistRepository;
    private final CodPolicyService codPolicyService;
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;

    public AdminCodBlacklistService(CodBlacklistRepository blacklistRepository,
                                    CodPolicyService codPolicyService,
                                    OrderRepository orderRepository,
                                    UserRepository userRepository) {
        this.blacklistRepository = blacklistRepository;
        this.codPolicyService = codPolicyService;
        this.orderRepository = orderRepository;
        this.userRepository = userRepository;
    }

    public Page<Entry> list(String q, int page) {
        String like = likePattern(q);
        return blacklistRepository.searchAdmin(like, Paging.page(page, PAGE_SIZE)).map(this::toEntry);
    }

    @Transactional
    public Entry create(String phone, String address, String reason) {
        User admin = currentAdmin();
        String canonicalPhone = null;
        if (phone != null && !phone.isBlank()) {
            if (!phone.trim().matches(PlaceOrderRequest.RECEIVER_PHONE_REGEX)) {
                throw new BadRequestException("phone", "Số điện thoại không hợp lệ.");
            }
            canonicalPhone = codPolicyService.canonicalizePhone(phone);
        }
        String addressHash = codPolicyService.addressHash(address);
        return saveEntry(canonicalPhone, addressHash, reason, admin);
    }

    @Transactional
    public Entry createFromOrder(Long orderId, String reason) {
        return createFromOrder(orderId, TargetScope.BOTH, reason);
    }

    @Transactional
    public Entry createFromOrder(Long orderId, TargetScope scope, String reason) {
        User admin = currentAdmin();
        if (orderId == null || orderId <= 0) {
            throw new BadRequestException("orderId", "Vui lòng nhập mã đơn hàng hợp lệ.");
        }
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng #" + orderId + "."));
        TargetScope effective = scope == null ? TargetScope.BOTH : scope;
        String canonicalPhone = null;
        String addressHash = null;
        if (effective == TargetScope.BOTH || effective == TargetScope.PHONE) {
            canonicalPhone = codPolicyService.canonicalizePhone(order.getReceiverPhone());
        }
        if (effective == TargetScope.BOTH || effective == TargetScope.ADDRESS) {
            addressHash = codPolicyService.addressHash(order.getShippingAddress());
            if (effective == TargetScope.ADDRESS && addressHash == null) {
                throw new BadRequestException("orderId", "Đơn hàng #" + orderId + " không có địa chỉ giao hàng để chặn.");
            }
        }
        return saveEntry(canonicalPhone, addressHash, reason, admin);
    }

    @Transactional
    public void remove(Long id) {
        currentAdmin();
        CodBlacklist entry = blacklistRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy mục chặn COD."));
        blacklistRepository.delete(entry);
        blacklistRepository.flush();
    }

    private Entry saveEntry(String canonicalPhone, String addressHash, String reason, User admin) {
        if (canonicalPhone == null && addressHash == null) {
            throw new BadRequestException("phone", "Vui lòng nhập ít nhất số điện thoại hoặc địa chỉ cần chặn COD.");
        }
        if (canonicalPhone != null && canonicalPhone.length() > PHONE_MAX) {
            throw new BadRequestException("phone", "Số điện thoại sau chuẩn hóa không được vượt quá " + PHONE_MAX + " ký tự.");
        }
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.isEmpty() || cleanReason.length() > REASON_MAX) {
            throw new BadRequestException("reason", "Vui lòng nhập lý do chặn COD (1–" + REASON_MAX + " ký tự).");
        }
        if (blacklistRepository.findExact(canonicalPhone, addressHash).isPresent()) {
            throw new BadRequestException("Mục chặn COD này đã tồn tại trong danh sách đen.");
        }

        CodBlacklist entry = new CodBlacklist();
        entry.setPhone(canonicalPhone);
        entry.setAddressHash(addressHash);
        entry.setReason(cleanReason);
        entry.setCreatedBy(admin);
        return toEntry(blacklistRepository.saveAndFlush(entry));
    }

    private Entry toEntry(CodBlacklist row) {
        User creator = row.getCreatedBy();
        return new Entry(
                row.getId(),
                row.getPhone(),
                row.getAddressHash(),
                row.getReason(),
                creator == null ? null : creator.getEmail(),
                creator == null ? null : creator.getFullName(),
                row.getCreatedAt());
    }

    private User currentAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Chỉ quản trị viên mới được quản lý danh sách chặn COD.");
        }
        return userRepository.findByEmail(auth.getName())
                .filter(u -> u.isActive() && u.getRole() != null && u.getRole().getName() == RoleName.ADMIN)
                .orElseThrow(() -> new AccessDeniedException("Tài khoản quản trị không hợp lệ."));
    }

    static String likePattern(String q) {
        String text = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return "";
        }
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
}
