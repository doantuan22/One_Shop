package com.oneshop;

import com.oneshop.dto.response.CartResponse;
import com.oneshop.dto.response.ProductReviewsResponse;
import com.oneshop.service.AdminReviewService;
import com.oneshop.service.ReviewService;
import com.oneshop.repository.RoleRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import org.junit.jupiter.api.BeforeEach;
import com.oneshop.entity.User;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.ProductService;
import com.oneshop.service.StoreProductService;
import com.oneshop.service.StoreService;
import com.oneshop.service.StaffOperationsService;
import com.oneshop.dto.response.StaffDashboardResponse;
import com.oneshop.dto.response.StaffStoreDashboardResponse;
import org.springframework.data.domain.Page;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Runs the real embedded Tomcat (so SiteMesh and the security filter chain are active) with the
 * database-facing beans mocked: no MySQL is needed to run the tests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
abstract class AbstractIntegrationTest {

    @LocalServerPort
    protected int port;

    @MockitoBean
    protected StoreProductService storeProductService;

    @MockitoBean
    protected CartService cartService;

    @MockitoBean
    protected CheckoutService checkoutService;

    /** Unstubbed, every customer has an empty cart. */
    @BeforeEach
    void emptyCartByDefault() {
        when(cartService.getCart(any())).thenReturn(CartResponse.empty());
        when(reviewService.getProductReviews(any())).thenReturn(ProductReviewsResponse.empty());
    }

    /** Unstubbed, a Product has no reviews and nobody may review it. */
    @MockitoBean
    protected ReviewService reviewService;

    @MockitoBean
    protected ProductService productService;

    @MockitoBean
    protected com.oneshop.service.variant.ProductGroupService productGroups;

    @MockitoBean
    protected UserRepository userRepository;

    private static final AtomicLong USER_IDS = new AtomicLong(1000);
    private static final Map<String, Long> IDS_BY_EMAIL = new ConcurrentHashMap<>();

    /**
     * The JWT subject is the user_id, so a mocked account needs an id and must be loadable by it
     * (the JWT filter calls {@code findById}). Call after stubbing {@code findByEmail}. The id is stable per
     * e-mail, so a test that re-creates an account (changed role or status) keeps its already issued tokens.
     */
    protected void withId(User user) {
        ReflectionTestUtils.setField(user, "id",
                IDS_BY_EMAIL.computeIfAbsent(user.getEmail(), email -> USER_IDS.incrementAndGet()));
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
    }

    @MockitoBean
    protected RoleRepository roleRepository;

    /** There is no database here, so {@code @Transactional} services must not try to open a connection. */
    @MockitoBean
    protected PlatformTransactionManager transactionManager;

    /** Unstubbed, a Staff has no assigned Store (empty list). */
    @MockitoBean
    protected StoreService storeService;

    /** Layout/security tests stay independent of SQL; actual scope/data reads are covered by database tests. */
    @MockitoBean
    protected AdminReviewService adminReviewService;

    /** Layout/security tests stay independent of SQL; actual scope/data reads are covered by database tests. */
    @MockitoBean
    protected StaffOperationsService staffOperationsService;

    /** The Fulfillment queue (V3-BE-04) is a database reader like the services above; real reads are in DB tests. */
    @MockitoBean
    protected com.oneshop.service.fulfillment.StaffFulfillmentService staffFulfillmentService;

    @MockitoBean
    protected com.oneshop.service.StaffInventoryService staffInventoryService;

    /** Admin dashboard became a real reader in Phase 11; layout tests remain independent of SQL. */
    @MockitoBean
    protected com.oneshop.service.AdminOperationsService adminOperationsService;

    /** Read model of the refund ledger (OPEN-10.1): database tests cover it, web tests stay independent of SQL. */
    @MockitoBean
    protected com.oneshop.service.payment.OrderRefundViewService orderRefundViewService;

    /** Post-delivery return read model: database tests cover it; unstubbed, no Order has a return and none may start one. */
    @MockitoBean
    protected com.oneshop.service.returns.CustomerOrderReturnService customerOrderReturnService;

    @MockitoBean
    protected com.oneshop.service.transfer.StockTransferService stockTransferService;

    @MockitoBean
    protected com.oneshop.service.payment.OrderCancelRequestService orderCancelRequestService;

    @MockitoBean
    protected com.oneshop.service.StoreReconciliationService storeReconciliationService;

    @BeforeEach
    void staffReadModelsByDefault() {
        when(staffOperationsService.getDashboard()).thenAnswer(invocation -> new StaffDashboardResponse(
                storeService.getAssignedStores(SecurityContextHolder.getContext().getAuthentication().getName()).stream()
                        .map(s -> new StaffStoreDashboardResponse(s, 0, 0, 0, 0)).toList(), 5, java.util.List.of()));
        when(staffFulfillmentService.getQueue(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Page.empty());
        when(staffOperationsService.getOrders(org.mockito.ArgumentMatchers.anyInt())).thenReturn(Page.empty());
        when(staffOperationsService.getPickupQueue(org.mockito.ArgumentMatchers.anyInt())).thenReturn(Page.empty());
        when(staffInventoryService.getStock(org.mockito.ArgumentMatchers.anyInt())).thenReturn(Page.empty());
        when(staffInventoryService.getStock(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(Page.empty());
        when(staffInventoryService.stockStats()).thenReturn(new com.oneshop.service.StaffInventoryService.StockStats(0, 0, 0, 5));
        when(stockTransferService.listTransfers(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Page.empty());
        when(stockTransferService.getLowStockAlerts()).thenReturn(java.util.List.of());
        when(stockTransferService.getBranchLowStockAlertsForWarehouse()).thenReturn(java.util.List.of());
        when(stockTransferService.listCounterpartStores(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of());
        when(stockTransferService.listProductOptions()).thenReturn(java.util.List.of());
        when(stockTransferService.listOwnStoreProducts()).thenReturn(java.util.List.of());
        when(orderCancelRequestService.latestForCustomer(any(), any())).thenReturn(Optional.empty());
        when(orderCancelRequestService.canRequest(any(), any())).thenReturn(false);
        when(orderCancelRequestService.list(any(), any(Integer.class))).thenReturn(Page.empty());
        when(orderCancelRequestService.pendingCount()).thenReturn(0L);
        when(storeReconciliationService.forManager(any(), any(), any())).thenReturn(
                new com.oneshop.dto.response.StoreReconciliationResponse(java.time.LocalDate.now(),
                        java.util.List.of(), java.util.List.of(), 0, java.math.BigDecimal.ZERO));
    }

    /** Redirects are not followed so that tests can assert on them. */
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    protected HttpResponse<String> get(String path, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (headers.length > 0) {
            request.headers(headers);
        }
        return send(request);
    }

    protected HttpResponse<String> post(String path, String contentType, String body, String... headers)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return send(request);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
