package com.oneshop.service;

import com.oneshop.dto.request.AdminUserRequest;
import com.oneshop.dto.response.AdminUserResponse;
import com.oneshop.entity.*;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.List;

@Service
@Validated
@PreAuthorize("hasRole('ADMIN')")
@Transactional(readOnly = true)
public class AdminUserService {
    private final UserRepository users;
    private final RoleRepository roles;
    private final StaffStoreAssignmentRepository assignments;
    private final PasswordEncoder passwords;

    public AdminUserService(UserRepository users, RoleRepository roles,
                            StaffStoreAssignmentRepository assignments, PasswordEncoder passwords) {
        this.users = users; this.roles = roles; this.assignments = assignments; this.passwords = passwords;
    }

    public Page<AdminUserResponse> getUsers(RoleName role, int page) {
        return users.searchAdmin(role, com.oneshop.service.query.Paging.page(page, 20)).map(AdminUserService::response);
    }

    /** Name and e-mail of every account for the search-box suggestions. */
    public List<java.util.Map<String, String>> suggestions() {
        return suggestions(null);
    }

    /** Same, limited to one role (the order and payment consoles search customers). */
    public List<java.util.Map<String, String>> suggestions(RoleName role) {
        return users.findAll().stream()
                .filter(u -> role == null || u.getRole().getName() == role)
                .map(u -> java.util.Map.of("sku", u.getFullName() == null ? u.getEmail() : u.getFullName(),
                        "name", u.getEmail()))
                .toList();
    }

    /** User console search: role + account status + contains text over name / e-mail / user name. */
    public Page<AdminUserResponse> searchUsers(RoleName role, ActiveStatus status, String q, int page) {
        var words = com.oneshop.service.search.TextSearch.words(q);
        if (!words.isEmpty()) {
            var matched = users.searchAdmin(role, status, "", org.springframework.data.domain.Pageable.unpaged())
                    .getContent().stream()
                    .filter(u -> com.oneshop.service.search.TextSearch.matchesAll(words, u.getFullName(), u.getEmail(), u.getUserName()))
                    .toList();
            return com.oneshop.service.search.TextSearch.slice(matched, com.oneshop.service.query.Paging.page(page, 20)).map(AdminUserService::response);
        }
        var like = likeOf(q);
        return users.searchAdmin(role, status, like, com.oneshop.service.query.Paging.page(page, 20)).map(AdminUserService::response);
    }

    /** lower-case contains pattern with ! as the escape character (same rule as the other admin searches). */
    private static String likeOf(String q) {
        var text = q == null ? "" : q.trim().toLowerCase();
        if (text.isEmpty()) {
            return "";
        }
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    public AdminUserResponse getUser(Long id) { return response(user(id)); }

    public List<AdminUserResponse> getStaffAccounts() {
        return users.findByRoleNameInOrderByFullNameAscIdAsc(RoleName.staffRoles()).stream()
                .map(AdminUserService::response).toList();
    }

    @Transactional
    public AdminUserResponse create(@NotNull @Valid AdminUserRequest request) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        if (users.existsByEmail(email)) throw new BadRequestException("email", "Email đã được sử dụng.");
        String userName = userName(request);
        if (userName != null && users.existsByUserNameIgnoreCase(userName)) {
            throw new BadRequestException("userName", "Tên đăng nhập đã được sử dụng.");
        }
        String password = request.password();
        if (password == null || password.isBlank() || password.length() < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BadRequestException("password", "Mật khẩu cần ít nhất 8 ký tự và tối đa 72 byte.");
        }
        User user = new User();
        user.setEmail(email);
        user.setUserName(userName);
        user.setPasswordHash(passwords.encode(password));
        apply(user, request);
        return response(users.saveAndFlush(user));
    }

    @Transactional
    public AdminUserResponse update(Long id, @NotNull @Valid AdminUserRequest request) {
        User user = users.findByIdForUpdate(id).orElseThrow(AdminUserService::notFound);
        if (!user.getEmail().equals(request.email())) {
            throw new BadRequestException("email", "Email của tài khoản đã tạo không được thay đổi.");
        }
        if (request.password() != null && !request.password().isBlank()) {
            throw new BadRequestException("Không đổi mật khẩu bằng form cập nhật thông tin.");
        }
        String userName = userName(request);
        if (userName != null && !userName.equalsIgnoreCase(user.getUserName())
                && users.existsByUserNameIgnoreCase(userName)) {
            throw new BadRequestException("userName", "Tên đăng nhập đã được sử dụng.");
        }
        user.setUserName(userName);
        if (user.getEmail().equals(SecurityContextHolder.getContext().getAuthentication().getName())
                && (request.role() != RoleName.ADMIN || request.status() != ActiveStatus.ACTIVE)) {
            throw new BadRequestException("Không thể tự tắt tài khoản hoặc bỏ quyền Admin đang sử dụng.");
        }
        // The same User lock serializes assignment creation and role changes. Leaving a staff role (or moving
        // between staff roles) revokes rows; changing back never silently restores an earlier assignment.
        RoleName oldRole = user.getRole().getName();
        if (oldRole.isStaff() && oldRole != request.role()) {
            assignments.findByUserId(id).forEach(a -> a.setStatus(ActiveStatus.INACTIVE));
        }
        apply(user, request);
        users.flush();
        return response(user);
    }

    /** Trimmed user_name, or null when blank. Format is enforced by {@link AdminUserRequest}'s validation. */
    private static String userName(AdminUserRequest request) {
        return request.userName() == null || request.userName().isBlank() ? null : request.userName().trim();
    }

    private void apply(User user, AdminUserRequest request) {
        if (request.role() == RoleName.CS_AGENT) {
            throw new BadRequestException("role", "Vai trò CS_AGENT đang được bảo lưu cho giai đoạn P2 và chưa kích hoạt.");
        }
        user.setFullName(request.fullName().trim());
        user.setPhone(request.phone() == null || request.phone().isBlank() ? null : request.phone().trim());
        user.setRole(roles.findByName(request.role()).orElseThrow(() -> new BadRequestException("Role không tồn tại.")));
        user.setStatus(request.status());
    }

    private User user(Long id) { return users.findById(id).orElseThrow(AdminUserService::notFound); }
    private static ResourceNotFoundException notFound() { return new ResourceNotFoundException("Không tìm thấy người dùng."); }
    public static AdminUserResponse response(User user) {
        return new AdminUserResponse(user.getId(), user.getEmail(), user.getUserName(), user.getFullName(), user.getPhone(),
                user.getRole().getName(), user.getStatus());
    }
}
