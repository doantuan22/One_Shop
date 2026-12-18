package com.oneshop.service.cod;

import com.oneshop.config.CodProperties;
import com.oneshop.entity.CodBlacklist;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Order;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminCodBlacklistServiceTest {

    @Mock
    private CodBlacklistRepository blacklistRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private UserRepository userRepository;

    private CodPolicyService codPolicyService;
    private AdminCodBlacklistService service;
    private User admin;

    @BeforeEach
    void setUp() {
        codPolicyService = new CodPolicyService(new CodProperties(), blacklistRepository, orderRepository);
        service = new AdminCodBlacklistService(blacklistRepository, codPolicyService, orderRepository, userRepository);

        admin = new User();
        ReflectionTestUtils.setField(admin, "id", 1L);
        admin.setEmail("admin@example.com");
        admin.setFullName("Admin OneShop");
        admin.setRole(new Role(RoleName.ADMIN));

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        admin.getEmail(),
                        "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        lenient().when(userRepository.findByEmail(admin.getEmail())).thenReturn(Optional.of(admin));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createCanonicalizesPhoneAndHashesAddressAndDetectsDuplicatesViaFindExact() {
        String rawPhone = "+84 912 345 678";
        String rawAddress = "  12  Võ  Văn Ngân , Phường Linh Chiểu, Thủ Đức ";
        String expectedPhone = "0912345678";
        String expectedHash = codPolicyService.addressHash(rawAddress);

        when(blacklistRepository.findExact(expectedPhone, expectedHash)).thenReturn(Optional.empty());
        when(blacklistRepository.saveAndFlush(any(CodBlacklist.class))).thenAnswer(inv -> {
            CodBlacklist saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 42L);
            return saved;
        });

        AdminCodBlacklistService.Entry created = service.create(rawPhone, rawAddress, "  Bom hàng nhiều lần  ");

        assertThat(created.id()).isEqualTo(42L);
        assertThat(created.phone()).isEqualTo(expectedPhone);
        assertThat(created.addressHash()).isEqualTo(expectedHash);
        assertThat(created.reason()).isEqualTo("Bom hàng nhiều lần");
        assertThat(created.createdByEmail()).isEqualTo("admin@example.com");

        ArgumentCaptor<CodBlacklist> captor = ArgumentCaptor.forClass(CodBlacklist.class);
        verify(blacklistRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getCreatedBy()).isSameAs(admin);

        // Equivalent phone/address variant must hit findExact and be rejected
        when(blacklistRepository.findExact(expectedPhone, expectedHash)).thenReturn(Optional.of(captor.getValue()));
        assertThatThrownBy(() -> service.create("0912345678", "12 vo van ngan, phuong linh chieu, thu duc", "Trùng"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("đã tồn tại");
    }

    @Test
    void invalidPhoneCannotCreateAnUnmatchableOrAddressOnlyEntry() {
        assertThatThrownBy(() -> service.create("abc", null, "Bom hàng"))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> assertThat(ex.getField()).isEqualTo("phone"))
                .hasMessageContaining("Số điện thoại không hợp lệ");
        assertThatThrownBy(() -> service.create("+84", "12 Võ Văn Ngân", "Bom hàng"))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> assertThat(ex.getField()).isEqualTo("phone"))
                .hasMessageContaining("Số điện thoại không hợp lệ");
        verify(blacklistRepository, never()).saveAndFlush(any());
    }

    @Test
    void blankPhoneAllowsAddressOnlyEntry() {
        when(blacklistRepository.saveAndFlush(any(CodBlacklist.class))).thenAnswer(inv -> inv.getArgument(0));
        AdminCodBlacklistService.Entry entry = service.create("   ", "12 Võ Văn Ngân", "Bom hàng");
        assertThat(entry.phone()).isNull();
        assertThat(entry.addressHash()).isEqualTo(codPolicyService.addressHash("12 Võ Văn Ngân"));
    }

    @Test
    void createValidatesPresenceAndReasonLength() {
        assertThatThrownBy(() -> service.create("   ", "   ", "Bom hàng"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create("0912345678", null, "   "))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create("0912345678", null, "x".repeat(501)))
                .isInstanceOf(BadRequestException.class);
        verify(blacklistRepository, never()).saveAndFlush(any());
    }

    @Test
    void createFromOrderCanonicalizesOrderPhoneAndAddressAndRespectsScope() {
        Order order = new Order();
        ReflectionTestUtils.setField(order, "id", 101L);
        order.setFulfillmentType(FulfillmentType.DELIVERY);
        order.setReceiverPhone("+84 988 777 666");
        order.setShippingAddress("12 Võ Văn Ngân, Phường Linh Chiểu, TP. Thủ Đức");
        when(orderRepository.findById(101L)).thenReturn(Optional.of(order));

        String expectedHash = codPolicyService.addressHash(order.getShippingAddress());
        when(blacklistRepository.findExact("0988777666", expectedHash)).thenReturn(Optional.empty());
        when(blacklistRepository.saveAndFlush(any(CodBlacklist.class))).thenAnswer(inv -> {
            CodBlacklist saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 7L);
            return saved;
        });

        AdminCodBlacklistService.Entry entry = service.createFromOrder(101L, "Khách từ chối nhận");
        assertThat(entry.phone()).isEqualTo("0988777666");
        assertThat(entry.addressHash()).isEqualTo(expectedHash);
        assertThat(entry.createdByEmail()).isEqualTo("admin@example.com");

        // Pickup order without shippingAddress falls back to phone-only for BOTH, and rejects ADDRESS scope
        Order pickup = new Order();
        ReflectionTestUtils.setField(pickup, "id", 102L);
        pickup.setFulfillmentType(FulfillmentType.STORE_PICKUP);
        pickup.setReceiverPhone("0909111222");
        pickup.setShippingAddress(null);
        when(orderRepository.findById(102L)).thenReturn(Optional.of(pickup));

        assertThatThrownBy(() -> service.createFromOrder(102L, AdminCodBlacklistService.TargetScope.ADDRESS, "Lý do"))
                .isInstanceOf(BadRequestException.class);

        when(blacklistRepository.findExact("0909111222", null)).thenReturn(Optional.empty());
        AdminCodBlacklistService.Entry pickupEntry = service.createFromOrder(102L, "Bom đơn pickup");
        assertThat(pickupEntry.phone()).isEqualTo("0909111222");
        assertThat(pickupEntry.addressHash()).isNull();

        when(orderRepository.findById(999L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createFromOrder(999L, "Không tồn tại"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void listEscapesSearchPatternAndRemoveDeletesExistingEntry() {
        when(blacklistRepository.searchAdmin(eq(""), any(Pageable.class))).thenReturn(Page.empty());
        assertThat(service.list("   ", 0)).isEmpty();

        when(blacklistRepository.searchAdmin(eq("%091!_23!%45!!%"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));
        service.list(" 091_23%45! ", 0);
        verify(blacklistRepository).searchAdmin(eq("%091!_23!%45!!%"), any(Pageable.class));

        CodBlacklist row = new CodBlacklist();
        ReflectionTestUtils.setField(row, "id", 55L);
        when(blacklistRepository.findById(55L)).thenReturn(Optional.of(row));
        service.remove(55L);
        verify(blacklistRepository).delete(row);
        verify(blacklistRepository).flush();

        when(blacklistRepository.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.remove(99L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void addingEntryBlocksCodCheckoutPolicyAndRemovingRestoresIt() {
        Map<Long, CodBlacklist> store = new LinkedHashMap<>();
        AtomicLong seq = new AtomicLong(1);
        when(blacklistRepository.findExact(any(), any())).thenAnswer(inv -> {
            String p = inv.getArgument(0);
            String h = inv.getArgument(1);
            return store.values().stream()
                    .filter(b -> Objects.equals(b.getPhone(), p) && Objects.equals(b.getAddressHash(), h))
                    .findFirst();
        });
        when(blacklistRepository.saveAndFlush(any(CodBlacklist.class))).thenAnswer(inv -> {
            CodBlacklist b = inv.getArgument(0);
            long id = seq.getAndIncrement();
            ReflectionTestUtils.setField(b, "id", id);
            store.put(id, b);
            return b;
        });
        when(blacklistRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.<Long>getArgument(0))));
        org.mockito.Mockito.doAnswer(inv -> {
            CodBlacklist b = inv.getArgument(0);
            store.remove(b.getId());
            return null;
        }).when(blacklistRepository).delete(any(CodBlacklist.class));
        when(blacklistRepository.isBlacklisted(any(), any())).thenAnswer(inv -> {
            String p = inv.getArgument(0);
            String h = inv.getArgument(1);
            return store.values().stream().anyMatch(b ->
                    (p != null && Objects.equals(b.getPhone(), p) && b.getAddressHash() == null)
                            || (h != null && b.getPhone() == null && Objects.equals(b.getAddressHash(), h))
                            || (p != null && h != null && Objects.equals(b.getPhone(), p) && Objects.equals(b.getAddressHash(), h)));
        });

        // Initially COD is allowed
        codPolicyService.requireCodAllowed(PaymentMethod.COD, "+84 988 777 666", "12 Võ Văn Ngân", new BigDecimal("200000"));

        // Admin adds phone-only entry with +84 formatting
        AdminCodBlacklistService.Entry added = service.create("+84 988 777 666", null, "Bom hàng COD");

        // Checkout COD with 0988777666 is now blocked; ONLINE remains allowed
        assertThatThrownBy(() -> codPolicyService.requireCodAllowed(
                PaymentMethod.COD, "0988777666", "12 Võ Văn Ngân", new BigDecimal("200000")))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("paymentMethod");
                    assertThat(ex.getMessage()).contains("COD");
                });
        codPolicyService.requireCodAllowed(PaymentMethod.ONLINE, "0988777666", "12 Võ Văn Ngân", new BigDecimal("200000"));

        // Duplicate blocked
        assertThatThrownBy(() -> service.create("0988777666", null, "Lần 2"))
                .isInstanceOf(BadRequestException.class);

        // Removing restores COD eligibility
        service.remove(added.id());
        codPolicyService.requireCodAllowed(PaymentMethod.COD, "0988777666", "12 Võ Văn Ngân", new BigDecimal("200000"));
    }
}
