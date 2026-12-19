package com.oneshop;

import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.CustomerOrderService;
import com.oneshop.service.PaymentService;
import com.oneshop.entity.PaymentProvider;
import com.oneshop.exception.PaymentConflictException;
import com.oneshop.service.payment.PaymentReconciliationService.SimulatedResult;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.oneshop.service.payment.ManualRefundService;
import com.oneshop.service.payment.PaymentOutcome;
import com.oneshop.service.payment.PaymentReconciliationService;
import com.oneshop.service.payment.RefundSimulator;
import com.oneshop.service.payment.payos.PayosApi;
import com.oneshop.service.payment.payos.PayosPaymentFlow;
import com.oneshop.service.payment.payos.PayosWebhookService;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static com.oneshop.FulfillmentFixtures.ALICE;
import static com.oneshop.FulfillmentFixtures.SERUM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * payOS on the real MySQL (a {@code oneshop*_test} database only): real checkout, real locks, real constraints;
 * only the payOS HTTP API is replaced by an in-memory fake that behaves like payOS (links, payments, errors).
 *
 * <p>These tests commit; {@link SeedGuardV3} puts the test database back.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payos.enabled=true",
        "oneshop.payment.momo-mock-enabled=true",
        "oneshop.payment.vnpay-mock-enabled=true",
        "oneshop.payos.client-id=test-client",
        "oneshop.payos.api-key=test-key",
        "oneshop.payos.checksum-key=test-checksum",
        "oneshop.payos.public-base-url=https://shop.example.com"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class PayosDatabaseIntegrationTest {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter BANK = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String ADMIN = "admin@example.com";

    @MockitoBean PayosApi api;
    @MockitoSpyBean RefundSimulator simulator;
    @Autowired PayosPaymentFlow flow;
    @Autowired PayosWebhookService webhooks;
    @Autowired PaymentReconciliationService reconciliation;
    @Autowired ManualRefundService manualRefunds;
    @Autowired CustomerOrderService customerOrders;
    @Autowired PaymentService paymentService;
    @Autowired CartService cartService;
    @Autowired CheckoutService checkoutService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired ProductRepository productRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired com.oneshop.config.PaymentProperties paymentProperties;
    @Autowired com.oneshop.service.inventory.batch.BatchInventoryService batchInventory;
    @Autowired JdbcTemplate jdbc;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private boolean remembered;
    private Fake payos;

    @BeforeEach
    void setUp() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run against a oneshop*_test database");
        guard.remember();
        remembered = true;
        data = new FulfillmentFixtures(jdbc, cartService, checkoutService, cartRepository, cartItemRepository,
                productRepository, storeRepository, storeProductRepository);
        reset(api);
        payos = new Fake();
        when(api.createLink(any())).thenAnswer(i -> payos.create(i.getArgument(0)));
        when(api.getLink(anyLong())).thenAnswer(i -> payos.get(i.getArgument(0)));
        when(api.cancelLink(anyLong(), any())).thenAnswer(i -> payos.cancel(i.getArgument(0)));
    }

    @AfterEach
    void restore() {
        if (remembered) {
            guard.restore();
        }
    }

    /** A payOS that remembers links, can be paid at a chosen BANK time, and can be switched off. */
    final class Fake {
        final Map<Long, PayosApi.LinkRequest> requests = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<Long, String> status = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<Long, Long> paid = new java.util.concurrent.ConcurrentHashMap<>();
        final Map<Long, String> bankTime = new java.util.concurrent.ConcurrentHashMap<>();
        final AtomicInteger creates = new AtomicInteger();
        volatile boolean down;

        PayosApi.LinkCreated create(PayosApi.LinkRequest request) {
            if (down) {
                throw new com.oneshop.service.payment.payos.PayosException.Unavailable("down", null);
            }
            if (requests.containsKey(request.orderCode())) {
                throw new com.oneshop.service.payment.payos.PayosException.Rejected("order code exists", null);
            }
            creates.incrementAndGet();
            requests.put(request.orderCode(), request);
            status.put(request.orderCode(), "PENDING");
            return new PayosApi.LinkCreated("link-" + request.orderCode(), "https://pay.payos.vn/web/link-" + request.orderCode(),
                    request.orderCode(), request.amount(), "PENDING");
        }

        PayosApi.LinkInfo get(long code) {
            if (down) {
                throw new com.oneshop.service.payment.payos.PayosException.Unavailable("down", null);
            }
            PayosApi.LinkRequest request = requests.get(code);
            if (request == null) {
                throw new com.oneshop.service.payment.payos.PayosException.NotFound("none", null);
            }
            long amountPaid = paid.getOrDefault(code, 0L);
            List<PayosApi.Transaction> tx = amountPaid > 0
                    ? List.of(new PayosApi.Transaction("FT" + code, amountPaid, bankTime.get(code))) : List.of();
            return new PayosApi.LinkInfo("link-" + code, code, request.amount(), amountPaid, request.amount() - amountPaid,
                    status.get(code), tx);
        }

        PayosApi.LinkInfo cancel(long code) {
            if (paid.getOrDefault(code, 0L) > 0) {
                throw new com.oneshop.service.payment.payos.PayosException.Rejected("already paid", null);
            }
            status.put(code, "CANCELLED");
            return get(code);
        }

        /** The customer's bank transfer reaches payOS at {@code serverTime} (stored in the server zone). */
        void pay(long code, long amount, LocalDateTime serverTime) {
            long total = paid.merge(code, amount, Long::sum);
            bankTime.put(code, serverTime.atZone(ZoneId.systemDefault()).withZoneSameInstant(VN).format(BANK));
            status.put(code, total == requests.get(code).amount() ? "PAID" : total > requests.get(code).amount() ? "PAID" : "UNDERPAID");
        }
    }

    // ------------------------------------------------------------------ helpers

    private long order() {
        return data.onlinePickup("OS-THUDUC", SERUM, 2);
    }

    private Map<String, Object> row(long orderId) {
        return jdbc.queryForList("select * from payments where order_id = ? and provider = 'PAYOS' order by payment_id desc", orderId).get(0);
    }

    private long code(long orderId) {
        return ((Number) row(orderId).get("provider_order_code")).longValue();
    }

    private long total(long orderId) {
        return jdbc.queryForObject("select total_amount from orders where order_id = ?", java.math.BigDecimal.class, orderId).longValueExact();
    }

    private LocalDateTime created(long orderId) {
        return jdbc.queryForObject("select created_at from orders where order_id = ?", LocalDateTime.class, orderId);
    }

    private String start(long orderId) {
        return flow.start(ALICE, orderId).checkoutUrl();
    }

    private PayosApi.WebhookEvent webhookFor(long orderId, long amount, String ref, LocalDateTime serverTime) {
        return new PayosApi.WebhookEvent(true, "00", code(orderId), amount, "VND", "link-" + code(orderId), ref,
                serverTime.atZone(ZoneId.systemDefault()).withZoneSameInstant(VN).format(BANK), "00");
    }

    private PayosWebhookService.Result deliver(String raw, PayosApi.WebhookEvent event) {
        when(api.verifyWebhook(raw)).thenReturn(event);
        return webhooks.handle(raw);
    }

    private int events(long orderId) {
        return jdbc.queryForObject("select count(*) from payment_provider_events e join payments p on p.payment_id = e.payment_id "
                + "where p.order_id = ?", Integer.class, orderId);
    }

    private int ledger(long orderId) {
        return jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, orderId);
    }

    private <T> T asAdmin(java.util.function.Supplier<T> action) {
        return data.asRole(ADMIN, "ROLE_ADMIN", action);
    }

    // ================================================================== link creation and reuse

    @Test
    void realAndSimulatedProvidersAreIsolatedAndOnlyMocksSimulateRefunds() {
        long real = order();
        start(real);
        assertThatThrownBy(() -> reconciliation.simulate(ALICE, real, data.attemptId(real), SimulatedResult.SUCCESS))
                .isInstanceOf(PaymentConflictException.class);
        long momo = order();
        var attempt = paymentService.createOnlinePaymentAttempt(ALICE, momo, PaymentProvider.MOMO_MOCK);
        assertThat(attempt.providerOrderCode()).isPositive();
        assertThat(attempt.expiresAt()).isEqualTo(created(momo).plusMinutes(15));
        assertThat(paymentService.createOnlinePaymentAttempt(ALICE, momo, PaymentProvider.MOMO_MOCK).paymentId())
                .isEqualTo(attempt.paymentId());
        assertThatThrownBy(() -> start(momo)).isInstanceOf(PaymentConflictException.class);
        assertThatThrownBy(() -> paymentService.createOnlinePaymentAttempt(ALICE, momo, PaymentProvider.VNPAY_MOCK))
                .isInstanceOf(PaymentConflictException.class);
        reconciliation.simulate(ALICE, momo, attempt.paymentId(), SimulatedResult.SUCCESS);
        assertThat(data.orderStatus(momo)).isEqualTo("CONFIRMED");
        data.asRole(ALICE, "ROLE_CUSTOMER", () -> customerOrders.cancelOrder(ALICE, momo));
        assertThat(data.paymentStatus(momo)).isEqualTo("REFUNDED");
        verify(simulator).simulate(any());

        long vnpay = order();
        var failed = paymentService.createOnlinePaymentAttempt(ALICE, vnpay, PaymentProvider.VNPAY_MOCK);
        reconciliation.simulate(ALICE, vnpay, failed.paymentId(), SimulatedResult.FAILED);
        assertThat(data.paymentStatus(vnpay)).isEqualTo("FAILED");
        assertThat(data.orderStatus(real)).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void anExpiredQrCannotBeCapturedOrExtended() {
        long order = order();
        var attempt = paymentService.createOnlinePaymentAttempt(ALICE, order, PaymentProvider.VNPAY_MOCK);
        jdbc.update("update payments set expires_at = now() - interval 1 minute where payment_id = ?", attempt.paymentId());
        assertThatThrownBy(() -> reconciliation.simulate(ALICE, order, attempt.paymentId(), SimulatedResult.SUCCESS))
                .isInstanceOf(PaymentConflictException.class);
        assertThat(data.paymentStatus(order)).isEqualTo("UNPAID");
    }

    @Test
    void providerCodesAreScopedButPendingUniquenessIsOrderWide() {
        long real = order();
        start(real);
        long mock = order();
        String insert = "insert into payments(order_id,method,amount,status,provider,provider_order_code) "
                + "values (?, 'ONLINE', ?, 'PENDING', ?, ?)";
        assertThatThrownBy(() -> jdbc.update(insert, real, total(real), "MOMO_MOCK", code(real)))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(insert, mock, total(mock), "VNPAY_MOCK", null))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(insert, mock, total(mock), "PAYOS", code(real)))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        jdbc.update(insert, mock, total(mock), "MOMO_MOCK", code(real));
        deliver("scoped-code", webhookFor(real, total(real), "FT-SCOPED", LocalDateTime.now()));
        assertThat(data.paymentStatus(real)).isEqualTo("PAID");
        assertThat(data.paymentStatus(mock)).isEqualTo("UNPAID");
    }

    @Test
    @DisplayName("PAYOS-01 a link is created from the database total, stored with its unique orderCode, expiring at the order deadline")
    void linkIsCreatedAndStored() {
        long order = order();
        assertThat(jdbc.queryForObject("select count(*) from payments where order_id = ?", Integer.class, order))
                .isZero(); // checkout made no (mock) attempt: the link is made when the customer presses pay

        String url = start(order);

        Map<String, Object> row = row(order);
        assertThat(url).startsWith("https://pay.payos.vn/web/");
        assertThat(row.get("provider")).isEqualTo("PAYOS");
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("checkout_url")).isEqualTo(url);
        assertThat(row.get("provider_link_id")).isEqualTo("link-" + code(order));
        assertThat(payos.requests.get(code(order)).amount()).isEqualTo(total(order));
        assertThat(row.get("expires_at"))
                .isEqualTo(created(order).plusMinutes(15));
        assertThat(payos.requests.get(code(order)).returnUrl())
                .isEqualTo("https://shop.example.com/orders/" + order + "/payments/payos/return");
    }

    @Test
    @DisplayName("PAYOS-02 repeated and concurrent clicks create exactly one link")
    void repeatedAndConcurrentClicksReuseOneLink() throws Exception {
        long order = order();
        String first = start(order);
        assertThat(start(order)).isEqualTo(first);

        long second = order();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit((Callable<String>) () -> start(second)));
            }
            for (Future<String> result : results) {
                assertThat(result.get()).isEqualTo(results.get(0).get());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from payments where order_id = ?", Integer.class, second)).isEqualTo(1);
        assertThat(payos.creates.get()).isEqualTo(2); // one link per order, not one per click
    }

    @Test
    @DisplayName("PAYOS-03 a crash after payOS created the link is recovered by the stored orderCode, not by a second request")
    void crashBeforeSavingTheLinkIsRecovered() {
        long order = order();
        payos.down = true;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> start(order))
                .isInstanceOf(com.oneshop.exception.PaymentConflictException.class);
        long stored = code(order);
        assertThat(row(order).get("provider_link_id")).isNull();

        // payOS had in fact created the link before the connection dropped
        payos.down = false;
        payos.requests.put(stored, new PayosApi.LinkRequest(stored, total(order), "OneShop", "x", "r", "c", 0));
        payos.status.put(stored, "PENDING");

        String url = start(order);

        assertThat(url).isEqualTo("https://pay.payos.vn/web/link-" + stored);
        assertThat(jdbc.queryForObject("select count(*) from payments where order_id = ?", Integer.class, order)).isEqualTo(1);
        assertThat(code(order)).isEqualTo(stored);
    }

    @Test
    void mismatchedAdoptionLeavesAttemptOpenForValidWebhook() {
        long order = order();
        doAnswer(i -> {
            payos.create(i.getArgument(0));
            throw new com.oneshop.service.payment.payos.PayosException.Unavailable("lost response", null);
        }).when(api).createLink(any());
        doAnswer(i -> new PayosApi.LinkInfo("wrong-link", i.getArgument(0), total(order) + 1,
                0, total(order) + 1, "PENDING", List.of())).when(api).getLink(anyLong());

        assertThatThrownBy(() -> start(order)).isInstanceOf(PaymentConflictException.class);
        assertThat(row(order).get("provider_link_id")).isNull();
        assertThat(row(order).get("last_synced_at")).isNull();
        verify(api, never()).cancelLink(anyLong(), any());

        deliver("valid-after-mismatch", webhookFor(order, total(order), "FT-valid", created(order).plusMinutes(1)));
        assertThat(row(order).get("provider_link_id")).isEqualTo("link-" + code(order));
        assertThat(data.paymentStatus(order)).isEqualTo("PAID");
    }

    @Test
    void fullTransferAfterPartialAcrossDeadlineUsesCumulativeBankEvidence() {
        long order = order();
        start(order);
        long code = code(order);
        long amount = total(order);
        LocalDateTime deadline = (LocalDateTime) row(order).get("expires_at");
        LocalDateTime early = deadline.minusMinutes(1);
        LocalDateTime late = deadline.plusMinutes(1);
        payos.pay(code, amount / 2, early);
        deliver("partial", webhookFor(order, amount / 2, "FT" + code, early));
        assertThat(((LocalDateTime) row(order).get("provider_paid_at")).withNano(0)).isEqualTo(early.withNano(0));

        var second = webhookFor(order, amount, "FT-late", late);
        doAnswer(i -> new PayosApi.LinkInfo("link-" + code, code, amount, amount + amount / 2, 0, "PAID",
                List.of(new PayosApi.Transaction(second.reference(), amount, second.transactionDateTime()),
                        new PayosApi.Transaction("FT" + code, amount / 2, payos.bankTime.get(code)))))
                .when(api).getLink(code);
        deliver("second", second);

        assertThat(((LocalDateTime) row(order).get("provider_paid_at")).withNano(0)).isEqualTo(late.withNano(0));
        assertThat(row(order).get("provider_reference")).isEqualTo(second.reference());
        assertThat(row(order).get("provider_amount_paid")).isEqualTo(amount + amount / 2);
        assertThat(data.paymentStatus(order)).isNotEqualTo("PAID");
    }

    // ================================================================== payment

    @Test
    @DisplayName("PAYOS-04 a signed full-payment webhook confirms the order once; duplicates and replays change nothing")
    void webhookConfirmsOnceAndDuplicatesAreHarmless() {
        long order = order();
        start(order);
        LocalDateTime paidAt = created(order).plusMinutes(3);
        payos.pay(code(order), total(order), paidAt);
        int stock = data.quantityAt(SERUM, "OS-THUDUC");

        assertThat(deliver("raw-1", webhookFor(order, total(order), "FT-1", paidAt))).isEqualTo(PayosWebhookService.Result.ACCEPTED);
        assertThat(deliver("raw-1", webhookFor(order, total(order), "FT-1", paidAt))).isEqualTo(PayosWebhookService.Result.DUPLICATE);
        assertThat(deliver("raw-1", webhookFor(order, total(order), "FT-1", paidAt))).isEqualTo(PayosWebhookService.Result.DUPLICATE);

        assertThat(data.orderStatus(order)).isEqualTo("CONFIRMED");
        assertThat(data.paymentStatus(order)).isEqualTo("PAID");
        Map<String, Object> row = row(order);
        assertThat(row.get("status")).isEqualTo("SUCCESS");
        assertThat(row.get("paid_at")).isEqualTo(paidAt.withNano(0)); // the bank's time
        assertThat(row.get("provider_status")).isEqualTo("PAID");
        assertThat(events(order)).isEqualTo(1);
        assertThat(data.quantityAt(SERUM, "OS-THUDUC")).isEqualTo(stock - 2);
        assertThat(ledger(order)).isZero();
    }

    @Test
    @DisplayName("PAYOS-05 a partial amount, an unknown orderCode (payOS's sample) and a missed webhook")
    void partialUnknownAndMissedWebhooks() {
        long order = order();
        start(order);
        LocalDateTime paidAt = created(order).plusMinutes(2);

        // payOS's own sample on URL confirmation: unknown orderCode, signed but meaningless to us
        assertThat(deliver("sample", new PayosApi.WebhookEvent(true, "00", 123L, 3000L, "VND", "124c3329", "TF" + System.nanoTime(),
                "2023-02-04 18:25:00", "00"))).isEqualTo(PayosWebhookService.Result.ACCEPTED);
        assertThat(data.orderStatus(order)).isEqualTo("PENDING_PAYMENT");

        // a short transfer: the webhook cannot confirm anything; payOS says UNDERPAID
        payos.pay(code(order), total(order) / 2, paidAt);
        deliver("raw-short", webhookFor(order, total(order) / 2, "FT-S", paidAt));
        assertThat(data.orderStatus(order)).isEqualTo("PENDING_PAYMENT");
        assertThat(data.paymentStatus(order)).isEqualTo("UNPAID");
        assertThat(row(order).get("provider_status")).isEqualTo("UNDERPAID");

        // the rest arrives but NO webhook is delivered: the return page's query recovers it
        payos.pay(code(order), total(order) - total(order) / 2, paidAt.plusSeconds(30));
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.CUSTOMER_RETURN)).isEqualTo(PaymentOutcome.CONFIRMED);
        assertThat(data.orderStatus(order)).isEqualTo("CONFIRMED");
    }

    @Test
    @DisplayName("PAYOS-06 payOS unreachable at the deadline: nothing is cancelled on stale evidence")
    void unreachablePayosCancelsNothing() {
        long order = order();
        start(order);
        data.ageOrder(order, 20);
        payos.down = true;

        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.TIMEOUT_SCAN)).isEqualTo(PaymentOutcome.RECONCILING);

        assertThat(data.orderStatus(order)).isEqualTo("PENDING_PAYMENT");
        assertThat(data.cancelRestores(order)).isZero();
    }

    // ================================================================== late and cancelled

    private void expireAndSellOut(long order) {
        data.ageOrder(order, 20);
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.TIMEOUT_SCAN)).isEqualTo(PaymentOutcome.CANCELLED_TIMEOUT);
        jdbc.update("update store_products set quantity=0 where store_product_id=?", data.storeProduct(SERUM, "OS-THUDUC"));
        payos.status.put(code(order), "PENDING");
    }

    @Test
    @DisplayName("PAYOS-07 payment after expiry without stock: REAL refund requested once")
    void latePaymentWithoutStockRequestsARealRefund() {
        long order = order();
        start(order);
        LocalDateTime paidAt = created(order).plusMinutes(16);
        expireAndSellOut(order);
        payos.pay(code(order), total(order), LocalDateTime.now().minusMinutes(2)); // 18 min after creation: after 15
        int before = data.quantityAt(SERUM, "OS-THUDUC");

        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.CUSTOMER_RETURN))
                .isEqualTo(PaymentOutcome.LATE_PAYMENT_REFUNDED);
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.CUSTOMER_RETURN))
                .isIn(PaymentOutcome.LATE_PAYMENT_REFUNDED, PaymentOutcome.ALREADY_CANCELLED);
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.TIMEOUT_SCAN))
                .isIn(PaymentOutcome.LATE_PAYMENT_REFUNDED, PaymentOutcome.ALREADY_CANCELLED);

        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.cancelRestores(order)).isZero();
        assertThat(data.quantityAt(SERUM, "OS-THUDUC")).isEqualTo(before);
        Map<String, Object> row = row(order);
        assertThat(row.get("status")).isEqualTo("SUCCESS");       // the money was collected: kept as evidence
        assertThat(row.get("refund_status")).isEqualTo("MANUAL_REQUESTED");
        assertThat(data.paymentStatus(order)).isEqualTo("PAID");  // not REFUNDED until a real refund is confirmed
        assertThat(ledger(order)).isEqualTo(1);
        verifyNoInteractions(simulator);
        assertThat(paidAt).isAfter(created(order)); // (the bank time above is after the 15-minute window)
    }

    @Test
    @DisplayName("PAYOS-08 money after timeout with stock reopens fulfillment once")
    void moneyAfterTimeoutReopensOrderWithStock() {
        long order = order();
        start(order);
        data.ageOrder(order, 20);
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.TIMEOUT_SCAN)).isEqualTo(PaymentOutcome.CANCELLED_TIMEOUT);
        assertThat(data.cancelRestores(order)).isZero();
        verify(api).cancelLink(anyLong(), anyString()); // the link is closed; that is not a refund and proves nothing
        assertThat(row(order).get("status")).isEqualTo("FAILED");

        // the transfer lands anyway (it was already in flight when the link was closed)
        payos.status.put(code(order), "PENDING");
        payos.pay(code(order), total(order), LocalDateTime.now().minusMinutes(1));
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.PROVIDER_WEBHOOK)).isEqualTo(PaymentOutcome.CONFIRMED);
        assertThat(flow.sync(order, PaymentReconciliationService.Trigger.CUSTOMER_RETURN)).isEqualTo(PaymentOutcome.ALREADY_PAID);

        assertThat(data.orderStatus(order)).isEqualTo("CONFIRMED");
        assertThat(data.fulfillmentStatus(data.onlyFulfillment(order))).isEqualTo("CONFIRMED");
        assertThat(data.quantityAt(SERUM, "OS-THUDUC")).isEqualTo(20);
        assertThat(row(order).get("status")).isEqualTo("SUCCESS");
        assertThat(ledger(order)).isZero();
        verifyNoInteractions(simulator);
    }

    @Test
    @DisplayName("PAYOS-09 an administrator confirms the real refund with the bank code: only then REFUNDED, once")
    void adminConfirmsTheRealRefundWithEvidence() {
        long order = order();
        start(order);
        expireAndSellOut(order);
        payos.pay(code(order), total(order), LocalDateTime.now().minusMinutes(2));
        flow.sync(order, PaymentReconciliationService.Trigger.CUSTOMER_RETURN);
        long refundId = jdbc.queryForObject("select refund_id from payment_refunds where order_id = ?", Long.class, order);

        assertThat(manualRefunds.getClass()).isNotNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> manualRefunds.confirm(order, refundId, "FT1", null))
                .isInstanceOfAny(org.springframework.security.access.AccessDeniedException.class,
                        org.springframework.security.core.AuthenticationException.class); // not an administrator
        assertThat(data.paymentStatus(order)).isEqualTo("PAID");

        assertThat(asAdmin(() -> manualRefunds.confirm(order, refundId, "FT26300077", "chuyển khoản")))
                .isEqualTo(ManualRefundService.Result.CONFIRMED);
        assertThat(asAdmin(() -> manualRefunds.confirm(order, refundId, "FT26300077", null)))
                .isEqualTo(ManualRefundService.Result.ALREADY_CONFIRMED);

        Map<String, Object> refund = jdbc.queryForMap("select * from payment_refunds where refund_id = ?", refundId);
        assertThat(refund.get("status")).isEqualTo("REFUNDED");
        assertThat(refund.get("evidence_reference")).isEqualTo("FT26300077");
        assertThat(refund.get("processed_by_user_id")).isNotNull();
        assertThat(row(order).get("refund_status")).isEqualTo("REFUNDED");
        assertThat(data.paymentStatus(order)).isEqualTo("REFUNDED");
        verifyNoInteractions(simulator);
    }

    // ================================================================== cancel and concurrency

    @Test
    @DisplayName("PAYOS-10 a customer cancel checks payOS first: money already paid is confirmed, then refunded as a real request")
    void cancelSeesPaymentThatNobodyRecordedYet() {
        long order = order();
        start(order);
        payos.pay(code(order), total(order), LocalDateTime.now().minusSeconds(30));
        flow.refresh(order); // what the controller does before cancelling

        var result = data.asRole(ALICE, "ROLE_CUSTOMER", () -> customerOrders.cancelOrder(ALICE, order));

        assertThat(result).isEqualTo(com.oneshop.service.payment.CustomerOrderCancellationService.Result.CANCELLED_REFUND_REQUESTED);
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.cancelRestores(order)).isEqualTo(1);
        assertThat(row(order).get("refund_status")).isEqualTo("MANUAL_REQUESTED");
        assertThat(ledger(order)).isEqualTo(1);
        verifyNoInteractions(simulator);
    }

    @Test
    @DisplayName("PAYOS-11 a webhook and a cancel at the same instant never lose the money nor restock twice")
    void webhookAndCancelRace() throws Exception {
        for (int round = 0; round < 3; round++) {
            long order = order();
            start(order);
            LocalDateTime paidAt = LocalDateTime.now().minusSeconds(20);
            payos.pay(code(order), total(order), paidAt);
            payos.status.put(code(order), "PAID");
            flow.refresh(order); // the evidence is stored; the race is about applying it
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<?> hook = pool.submit(() -> deliver("raw-race-" + System.nanoTime(),
                        webhookFor(order, total(order), "FT-R" + System.nanoTime(), paidAt)));
                Future<?> cancel = pool.submit(() -> {
                    try {
                        data.asRole(ALICE, "ROLE_CUSTOMER", () -> customerOrders.cancelOrder(ALICE, order));
                    } catch (RuntimeException ignored) {
                        // a refused cancel is a legal outcome of the race
                    }
                });
                hook.get();
                cancel.get();
            } finally {
                pool.shutdownNow();
            }
            String status = data.orderStatus(order);
            assertThat(status).isIn("CONFIRMED", "CANCELLED");
            assertThat(data.cancelRestores(order)).isLessThanOrEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from payments where order_id = ? and status = 'SUCCESS'",
                    Integer.class, order)).isEqualTo(1); // collected exactly once
            if (status.equals("CANCELLED")) {
                assertThat(ledger(order)).isEqualTo(1);        // the money is owed back, once
                assertThat(data.cancelRestores(order)).isEqualTo(1);
            } else {
                assertThat(ledger(order)).isZero();
            }
            verify(simulator, never()).simulate(any());
        }
    }

    @Test
    @DisplayName("PAYOS-12 FEFO batch expiry after reservation cancels and requests real refund instead of rolling back")
    void expiredBatchAfterReservationCancelsAndRequestsRealRefund() {
        long spId = data.storeProduct(SERUM, "OS-THUDUC");
        // Ensure clean batch state on this StoreProduct and add a single unit expiring right at the sellable cutoff.
        jdbc.update("delete from store_product_batches where store_product_id = ?", spId);
        var cutoff = batchInventory.minimumSellableExpiryDate();
        batchInventory.addBatch(spId, "LAST-LOT", cutoff, 1);

        long order = data.onlinePickup("OS-THUDUC", SERUM, 1);
        start(order);

        // Simulate midnight passing: batch expiry is now 1 day below minimumSellableExpiryDate() while reserved=1.
        jdbc.update("update store_product_batches set expiry_date = ? where store_product_id = ? and lot_no = 'LAST-LOT'",
                cutoff.minusDays(1), spId);

        LocalDateTime paidAt = created(order).plusMinutes(5);
        payos.pay(code(order), total(order), paidAt);
        assertThat(deliver("raw-fefo-" + order, webhookFor(order, total(order), "FT-FEFO-" + order, paidAt)))
                .isEqualTo(PayosWebhookService.Result.ACCEPTED);

        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.paymentStatus(order)).isEqualTo("PAID");
        assertThat(row(order).get("status")).isEqualTo("SUCCESS");
        assertThat(row(order).get("refund_status")).isEqualTo("MANUAL_REQUESTED");
        assertThat(ledger(order)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from stock_reservations where order_id = ?", String.class, order))
                .isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("select reserved_quantity from store_products where store_product_id = ?",
                Integer.class, spId)).isZero();
    }

    @Test
    @DisplayName("PAYOS-13 checkout rejects ONLINE orders below payOS 2000 VND minimum before saving, while 0 VND succeeds")
    void checkoutRejectsSubMinimumWhenOnlyPayosAvailableWhileZeroVndSucceeds() {
        boolean prevMock = paymentProperties.isMockGatewayEnabled();
        boolean prevMomo = paymentProperties.isMomoMockEnabled();
        boolean prevVnpay = paymentProperties.isVnpayMockEnabled();
        paymentProperties.setMockGatewayEnabled(false);
        paymentProperties.setMomoMockEnabled(false);
        paymentProperties.setVnpayMockEnabled(false);
        try {
            data.isolate(SERUM, "OS-THUDUC", 5);
            long storeId = data.storeId("OS-THUDUC");
            long productId = data.productId(SERUM);
            java.math.BigDecimal price = productRepository.findById(productId).orElseThrow().getPrice();

            String subMinPromo = "SUBMIN" + System.nanoTime();
            jdbc.update("""
                    insert into promotions(code, name, discount_type, discount_value, min_order_amount,
                                           usage_limit, used_count, per_user_limit, status)
                    values (?, ?, 'FIXED', ?, 0, 10, 0, 10, 'ACTIVE')
                    """, subMinPromo, subMinPromo, price.subtract(new java.math.BigDecimal("1000")));

            long line = data.addToCart(ALICE, SERUM, 1);
            int ordersBefore = jdbc.queryForObject("select count(*) from orders", Integer.class);
            int resBefore = jdbc.queryForObject("select count(*) from stock_reservations", Integer.class);

            assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, new com.oneshop.dto.request.PlaceOrderRequest(
                    List.of(line), com.oneshop.entity.FulfillmentType.STORE_PICKUP,
                    com.oneshop.entity.PaymentMethod.ONLINE, "Customer", "0912345678", null, storeId,
                    null, null, subMinPromo)))
                    .isInstanceOf(com.oneshop.exception.BadRequestException.class)
                    .hasMessageContaining("2000");

            assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(ordersBefore);
            assertThat(jdbc.queryForObject("select count(*) from stock_reservations", Integer.class)).isEqualTo(resBefore);
            assertThat(jdbc.queryForObject("select used_count from promotions where code = ?", Integer.class, subMinPromo))
                    .isZero();
            assertThat(cartService.getCart(ALICE).items()).hasSize(1);

            // 0 VND order after full-discount voucher needs no gateway and succeeds immediately as CONFIRMED.
            String freePromo = "FREE" + System.nanoTime();
            jdbc.update("""
                    insert into promotions(code, name, discount_type, discount_value, min_order_amount,
                                           usage_limit, used_count, per_user_limit, status)
                    values (?, ?, 'FIXED', ?, 0, 10, 0, 10, 'ACTIVE')
                    """, freePromo, freePromo, price);
            var result = checkoutService.placeOrder(ALICE, new com.oneshop.dto.request.PlaceOrderRequest(
                    List.of(line), com.oneshop.entity.FulfillmentType.STORE_PICKUP,
                    com.oneshop.entity.PaymentMethod.ONLINE, "Customer", "0912345678", null, storeId,
                    null, null, freePromo));
            long freeOrderId = result.orders().getFirst().orderId();
            assertThat(data.orderStatus(freeOrderId)).isEqualTo("CONFIRMED");
            assertThat(data.paymentStatus(freeOrderId)).isEqualTo("PAID");
        } finally {
            paymentProperties.setMockGatewayEnabled(prevMock);
            paymentProperties.setMomoMockEnabled(prevMomo);
            paymentProperties.setVnpayMockEnabled(prevVnpay);
        }
    }
}
