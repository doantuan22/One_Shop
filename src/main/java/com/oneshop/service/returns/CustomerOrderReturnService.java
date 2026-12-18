package com.oneshop.service.returns;

import com.oneshop.dto.response.OrderReturnResponse;
import com.oneshop.dto.response.ReturnEligibilityResponse;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderItem;
import com.oneshop.entity.OrderReturn;
import com.oneshop.entity.OrderReturnImage;
import com.oneshop.entity.OrderReturnItem;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.Payment;
import com.oneshop.entity.PaymentStatus;
import com.oneshop.entity.Promotion;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderItemRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderReturnImageRepository;
import com.oneshop.repository.OrderReturnItemRepository;
import com.oneshop.repository.OrderReturnRepository;
import com.oneshop.repository.PaymentRefundRepository;
import com.oneshop.repository.PaymentRepository;
import com.oneshop.repository.PromotionRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.image.ImageTransactionCoordinator;
import com.oneshop.service.notification.OrderNotificationPublisher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Customer side of a post-delivery return: selected delivered quantities, within {@link #RETURN_WINDOW}
 * of the moment its latest Fulfillment was completed, with a reason and photos. Nothing moves yet: the request waits
 * for an Administrator ({@link AdminOrderReturnService}). The Order and Fulfillment statuses are never changed.
 *
 * <p>Only the lines of COMPLETED Fulfillments are returned (a part confirmed undeliverable was refunded earlier and
 * never reached the Customer). Full fault-based returns include shipping.
 */
@Service
@Transactional(readOnly = true)
public class CustomerOrderReturnService {

    /** Time the Customer has, counted from the completion of the latest Fulfillment. */
    public static final Duration RETURN_WINDOW = Duration.ofDays(7);
    public static final int MIN_REASON = 5;
    public static final int MAX_REASON = 500;
    public static final int MAX_IMAGES = 3;
    static final String IMAGE_FOLDER = "returns";

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    /** What a request would return, computed from the current data. */
    private record Plan(ReturnEligibilityResponse eligibility, List<OrderItem> lines, BigDecimal remaining) {
    }

    private final OrderRepository orders;
    private final UserRepository users;
    private final OrderFulfillmentRepository fulfillments;
    private final OrderItemRepository orderItems;
    private final PaymentRepository payments;
    private final PaymentRefundRepository refunds;
    private final OrderReturnRepository returns;
    private final OrderReturnItemRepository returnItems;
    private final OrderReturnImageRepository returnImages;
    private final PromotionRepository promotions;
    private final ImageTransactionCoordinator imageCoordinator;
    private final Clock clock;
    private final int maxReturnsPerMonth;

    public CustomerOrderReturnService(OrderRepository orders, UserRepository users,
                                      OrderFulfillmentRepository fulfillments, OrderItemRepository orderItems,
                                      PaymentRepository payments, PaymentRefundRepository refunds,
                                      OrderReturnRepository returns, OrderReturnItemRepository returnItems,
                                      OrderReturnImageRepository returnImages, PromotionRepository promotions,
                                      ImageTransactionCoordinator imageCoordinator, Clock clock,
                                      @Value("${oneshop.returns.max-per-customer-per-month:3}") int maxReturnsPerMonth) {
        this.orders = orders;
        this.users = users;
        this.fulfillments = fulfillments;
        this.orderItems = orderItems;
        this.payments = payments;
        this.refunds = refunds;
        this.returns = returns;
        this.returnItems = returnItems;
        this.returnImages = returnImages;
        this.promotions = promotions;
        this.imageCoordinator = imageCoordinator;
        this.clock = clock;
        this.maxReturnsPerMonth = maxReturnsPerMonth;
    }

    private OrderNotificationPublisher notifications;

    @Autowired(required = false)
    void setOrderNotificationPublisher(OrderNotificationPublisher notifications) {
        this.notifications = notifications;
    }

    /** The Customer's own return of one Order, if any. Another Customer's Order is "not found". */
    @PreAuthorize("hasRole('CUSTOMER') and #email == authentication.name")
    public Optional<OrderReturnResponse> find(String email, Long orderId) {
        User customer = requireCustomer(email);
        return returns.findByOrderIdAndUserId(orderId, customer.getId()).map(r -> OrderReturnMapper.toResponse(r,
                returnItems.findByOrderReturnIdOrderByIdAsc(r.getId()),
                returnImages.findByOrderReturnIdOrderBySortOrderAscIdAsc(r.getId()), false));
    }

    /** May this Customer ask to return this Order right now? Read only; the request itself re-checks under the lock. */
    @PreAuthorize("hasRole('CUSTOMER') and #email == authentication.name")
    public ReturnEligibilityResponse eligibility(String email, Long orderId) {
        User customer = requireCustomer(email);
        Order order = orders.findByIdAndUserEmail(orderId, email)
                .filter(o -> o.getUser().getId().equals(customer.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng của bạn."));
        return plan(order).eligibility();
    }

    /**
     * Records the request. Under the Order write lock (the lock every payment / fulfillment / return writer takes
     * first) the rules are checked again, the lines of the completed parts are copied and the photos are stored.
     *
     * @throws BadRequestException when the reason or the photos are invalid, or the Order cannot be returned now
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreAuthorize("hasRole('CUSTOMER') and #email == authentication.name")
    public OrderReturnResponse request(String email, Long orderId, String reason, List<MultipartFile> files) {
        return request(email, orderId, reason, files, OrderReturnReason.CHANGED_MIND, null, null, null, null);
    }

    /** A null selection means all delivered units. The web form always supplies explicit quantities. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreAuthorize("hasRole('CUSTOMER') and #email == authentication.name")
    public OrderReturnResponse request(String email, Long orderId, String reason, List<MultipartFile> files,
                                       OrderReturnReason reasonCode, Map<Long, Integer> quantities) {
        return request(email, orderId, reason, files, reasonCode, quantities, null, null, null);
    }

    /**
     * D7/D8: the full request. A manual refund (COD or payOS) must carry the bank account the customer wants to be
     * refunded to; a simulated refund ignores the bank arguments.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreAuthorize("hasRole('CUSTOMER') and #email == authentication.name")
    public OrderReturnResponse request(String email, Long orderId, String reason, List<MultipartFile> files,
                                       OrderReturnReason reasonCode, Map<Long, Integer> quantities,
                                       String refundBankName, String refundAccountNumber, String refundAccountHolder) {
        User customer = requireCustomer(email);
        String cleanReason = cleanReason(reason);
        List<MultipartFile> photos = photos(files);
        if (reasonCode == null) {
            throw new BadRequestException("reason", "Vui lòng chọn lý do trả hàng.");
        }

        // Lock the customer row before counting monthly returns and before locking the Order so concurrent requests
        // for different orders of the same customer serialize; READ_COMMITTED ensures the waiter sees committed rows.
        User lockedCustomer = users.findByIdForUpdate(customer.getId())
                .filter(u -> u.isActive() && u.getRole().getName() == RoleName.CUSTOMER)
                .orElseThrow(() -> new AccessDeniedException("Tài khoản khách hàng không hợp lệ."));
        Order order = orders.findByIdForUpdate(orderId)
                .filter(o -> o.getUser().getId().equals(lockedCustomer.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng của bạn."));
        Plan plan = plan(order);
        if (!plan.eligibility().allowed()) {
            throw new BadRequestException(plan.eligibility().message());
        }

        String bankName = trimToNull(refundBankName);
        String accountNumber = trimToNull(refundAccountNumber);
        accountNumber = accountNumber == null ? null : accountNumber.replaceAll("\\s+", "");
        String accountHolder = trimToNull(refundAccountHolder);
        if (plan.eligibility().requiresBankAccount()) {
            if (bankName == null || bankName.length() < 2 || bankName.length() > 100) {
                throw new BadRequestException("refundBankName",
                        "Vui lòng nhập tên ngân hàng nhận hoàn tiền (từ 2 đến 100 ký tự).");
            }
            if (accountNumber == null || !accountNumber.matches("[0-9A-Za-z]{4,50}")) {
                throw new BadRequestException("refundAccountNumber",
                        "Số tài khoản nhận hoàn tiền phải từ 4 đến 50 chữ số hoặc chữ cái.");
            }
            if (accountHolder == null || accountHolder.length() < 2 || accountHolder.length() > 150) {
                throw new BadRequestException("refundAccountHolder",
                        "Vui lòng nhập tên chủ tài khoản nhận hoàn tiền (từ 2 đến 150 ký tự).");
            }
        } else {
            bankName = null;
            accountNumber = null;
            accountHolder = null;
        }

        OrderReturn request = new OrderReturn();
        request.setOrder(order);
        request.setUser(lockedCustomer);
        request.setReason(cleanReason);
        request.setReasonCode(reasonCode);
        request.setReceivedAt(plan.eligibility().receivedAt());
        request.setRequestedAt(LocalDateTime.now(clock).withNano(0));
        request.setRefundBankName(bankName);
        request.setRefundAccountNumber(accountNumber);
        request.setRefundAccountHolder(accountHolder);

        if (quantities != null && !plan.lines().stream().map(OrderItem::getId).toList().containsAll(quantities.keySet())) {
            throw new BadRequestException("items", "Sản phẩm không thuộc đơn hàng đã giao.");
        }
        boolean full = quantities == null || plan.lines().stream()
                .allMatch(line -> Integer.valueOf(line.getQuantity()).equals(quantities.get(line.getId())));
        BigDecimal shipping = full && reasonCode != OrderReturnReason.CHANGED_MIND
                ? order.getShippingFee() : BigDecimal.ZERO;
        List<OrderReturnItem> items = new ArrayList<>();
        for (OrderItem line : plan.lines()) {
            Integer quantity = quantities == null ? Integer.valueOf(line.getQuantity()) : quantities.getOrDefault(line.getId(), 0);
            if (quantity == null || quantity < 0 || quantity > line.getQuantity()) {
                throw new BadRequestException("items", "Số lượng trả không hợp lệ.");
            }
            if (quantity == 0) {
                continue;
            }
            OrderReturnItem item = new OrderReturnItem();
            item.setOrderReturn(request);
            item.setOrderItem(line);
            item.setFulfillment(line.getFulfillment());
            item.setStore(line.getFulfillment().getStore());
            item.setStoreProduct(line.getStoreProduct());
            item.setProductName(line.getProductName());
            item.setQuantity(quantity);
            item.setUnitPrice(line.getUnitPrice());
            item.setSubtotal(line.getUnitPrice().multiply(BigDecimal.valueOf(quantity)));
            BigDecimal net = line.getNetSubtotal().multiply(BigDecimal.valueOf(quantity))
                    .divide(BigDecimal.valueOf(line.getQuantity()), 2, RoundingMode.HALF_UP);
            // Attribute the single order fee once, to the first line in stable order-item ID order.
            item.price(net, items.isEmpty() ? shipping : BigDecimal.ZERO);
            items.add(item);
        }
        BigDecimal beforeClawback = items.stream().map(OrderReturnItem::getNetRefundAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean clawedBack = reasonCode == OrderReturnReason.CHANGED_MIND
                && applyVoucherClawback(order, plan, items);
        BigDecimal amount = items.stream().map(OrderReturnItem::getNetRefundAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (amount.signum() <= 0) {
            if (clawedBack && beforeClawback.signum() > 0) {
                throw new BadRequestException("items",
                        "Giá trị hoàn tiền bằng 0 sau khi khấu trừ phần chênh lệch mã khuyến mãi (voucher) do phần hàng giữ lại dưới ngưỡng áp dụng.");
            }
            throw new BadRequestException("items", "Vui lòng chọn sản phẩm có giá trị hoàn tiền.");
        }
        if (amount.compareTo(plan.remaining()) > 0) {
            throw new BadRequestException("items", "Vui lòng chọn sản phẩm có giá trị hoàn tiền.");
        }
        request.setRefundAmount(amount);
        returns.saveAndFlush(request);
        returnItems.saveAll(items);
        List<OrderReturnImage> images = new ArrayList<>();
        int order0 = 0;
        for (MultipartFile photo : photos) {
            var uploaded = imageCoordinator.upload(photo, IMAGE_FOLDER);
            OrderReturnImage image = new OrderReturnImage();
            image.setOrderReturn(request);
            image.setImageUrl(uploaded.url());
            image.setPublicId(uploaded.publicId());
            image.setSortOrder(order0++);
            images.add(returnImages.save(image));
        }
        returnItems.flush();
        if (notifications != null) {
            notifications.publishReturnStatus(order, request.getId(), OrderReturnStatus.REQUESTED);
        }
        return OrderReturnMapper.toResponse(request, items, images, false);
    }

    // ------------------------------------------------------------------ rules

    /**
     * D7: when a changed-mind partial return leaves goods below the promotion's {@code min_order_amount}, the voucher
     * no longer applies to what is kept and the discount still granted on the kept part is taken off the refund.
     */
    private boolean applyVoucherClawback(Order order, Plan plan, List<OrderReturnItem> items) {
        if (order.getPromotionCode() == null || items.isEmpty()) {
            return false;
        }
        Optional<Promotion> promotion = promotions.findByCodeIgnoreCase(order.getPromotionCode());
        if (promotion.isEmpty() || promotion.get().getMinOrderAmount().signum() <= 0) {
            return false;
        }
        BigDecimal deliveredGross = plan.lines().stream().map(OrderItem::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal returnedGross = items.stream().map(OrderReturnItem::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (deliveredGross.subtract(returnedGross).compareTo(promotion.get().getMinOrderAmount()) >= 0) {
            return false;
        }
        BigDecimal deliveredDiscount = plan.lines().stream().map(OrderItem::getDiscountAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal returnedDiscount = items.stream().map(OrderReturnItem::getDiscountAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal clawback = deliveredDiscount.subtract(returnedDiscount);
        if (clawback.signum() <= 0) {
            return false;
        }
        boolean deducted = false;
        for (int i = items.size() - 1; i >= 0 && clawback.signum() > 0; i--) {
            OrderReturnItem item = items.get(i);
            BigDecimal netGoods = item.getNetRefundAmount().subtract(item.getShippingRefund());
            BigDecimal take = netGoods.min(clawback);
            if (take.signum() > 0) {
                item.price(netGoods.subtract(take), item.getShippingRefund());
                clawback = clawback.subtract(take);
                deducted = true;
            }
        }
        return deducted;
    }

    private Plan plan(Order order) {
        if (returns.existsByOrderId(order.getId())) {
            return blocked("Đơn hàng này đã có yêu cầu trả hàng.");
        }
        if (order.getOrderStatus() != OrderStatus.COMPLETED) {
            return blocked("Chỉ đơn hàng đã hoàn tất (đã nhận hàng) mới được trả hàng.");
        }
        List<OrderFulfillment> parts = fulfillments.findByOrderIdOrderByAssignedAtAscIdAsc(order.getId());
        if (parts.stream().anyMatch(p -> p.getStatus() != OrderFulfillmentStatus.COMPLETED
                && p.getStatus() != OrderFulfillmentStatus.CANCELLED)) {
            return blocked("Đơn hàng còn phần giao chưa hoàn tất nên chưa thể trả hàng.");
        }
        List<OrderFulfillment> delivered = parts.stream().filter(p -> p.getStatus() == OrderFulfillmentStatus.COMPLETED)
                .toList();
        if (delivered.isEmpty() || delivered.stream().anyMatch(p -> p.getCompletedAt() == null)) {
            return blocked("Chưa xác định được thời điểm nhận hàng của đơn hàng này.");
        }
        LocalDateTime receivedAt = delivered.stream().map(OrderFulfillment::getCompletedAt)
                .max(Comparator.naturalOrder()).orElseThrow();
        LocalDateTime deadline = receivedAt.plus(RETURN_WINDOW);
        if (LocalDateTime.now(clock).isAfter(deadline)) {
            // receivedAt / deadline are kept so the order page can still explain why the window is closed
            return blocked("Đã quá " + RETURN_WINDOW.toDays()
                    + " ngày kể từ khi bạn nhận hàng (hạn trả hàng là " + deadline.format(WHEN) + ").",
                    receivedAt, deadline);
        }
        if (maxReturnsPerMonth > 0) {
            LocalDateTime now = LocalDateTime.now(clock);
            LocalDateTime monthStart = now.withDayOfMonth(1).toLocalDate().atStartOfDay();
            long used = returns.countByUserIdAndRequestedAtBetween(order.getUser().getId(), monthStart,
                    monthStart.plusMonths(1));
            if (used >= maxReturnsPerMonth) {
                return blocked("Bạn đã đạt giới hạn " + maxReturnsPerMonth + " yêu cầu trả hàng trong tháng này.",
                        receivedAt, deadline);
            }
        }
        List<OrderItem> lines = orderItems.findByOrderId(order.getId()).stream()
                .filter(i -> i.getFulfillment() != null && i.getFulfillment().getStatus() == OrderFulfillmentStatus.COMPLETED)
                .sorted(Comparator.comparing(OrderItem::getId)).toList();
        BigDecimal amount = lines.stream().map(OrderItem::getNetSubtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (lines.isEmpty()) {
            return blocked("Đơn hàng không có sản phẩm nào đã nhận để trả.", receivedAt, deadline);
        }
        if (amount.signum() <= 0 && order.getShippingFee().signum() <= 0) {
            return blocked("Tiền hàng của đơn đã được khuyến mãi giảm hết nên không có khoản nào để hoàn lại.",
                    receivedAt, deadline);
        }
        List<Payment> collected = payments.findByOrderIdOrderByIdAsc(order.getId()).stream()
                .filter(p -> p.getStatus() == PaymentStatus.SUCCESS).toList();
        if (collected.size() != 1) {
            return blocked("Đơn hàng chưa có khoản thanh toán thành công để hoàn tiền.", receivedAt, deadline);
        }
        Payment payment = collected.get(0);
        BigDecimal remaining = payment.getAmount().subtract(refunds.sumCommitted(payment.getId()));
        if (remaining.signum() <= 0) {
            return blocked("Số tiền còn có thể hoàn của đơn hàng không đủ để trả hàng.", receivedAt, deadline);
        }
        var choices = lines.stream().map(i -> new ReturnEligibilityResponse.Line(i.getId(), i.getProductName(),
                i.getQuantity(), i.getNetSubtotal())).toList();
        return new Plan(new ReturnEligibilityResponse(true, null, receivedAt, deadline, amount.min(remaining), choices,
                payment.requiresManualRefund()), lines, remaining);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static Plan blocked(String message) {
        return new Plan(ReturnEligibilityResponse.blocked(message), List.of(), null);
    }

    private static Plan blocked(String message, LocalDateTime receivedAt, LocalDateTime deadline) {
        return new Plan(ReturnEligibilityResponse.blocked(message, receivedAt, deadline), List.of(), null);
    }

    private static String cleanReason(String reason) {
        String clean = reason == null ? "" : reason.trim();
        if (clean.length() < MIN_REASON || clean.length() > MAX_REASON) {
            throw new BadRequestException("reason", "Vui lòng nhập lý do trả hàng từ " + MIN_REASON + " đến "
                    + MAX_REASON + " ký tự.");
        }
        return clean;
    }

    private static List<MultipartFile> photos(List<MultipartFile> files) {
        List<MultipartFile> given = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        if (given.isEmpty() || given.size() > MAX_IMAGES) {
            throw new BadRequestException("images", "Vui lòng đính kèm từ 1 đến " + MAX_IMAGES + " hình ảnh.");
        }
        return given;
    }

    private User requireCustomer(String email) {
        return users.findByEmail(email).filter(u -> u.isActive() && u.getRole().getName() == RoleName.CUSTOMER)
                .orElseThrow(() -> new AccessDeniedException("Tài khoản khách hàng không hợp lệ."));
    }
}
