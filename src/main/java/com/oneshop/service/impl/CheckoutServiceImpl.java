package com.oneshop.service.impl;

import com.oneshop.config.CheckoutProperties;
import com.oneshop.config.PaymentProperties;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.AllocationPlanResponse;
import com.oneshop.dto.response.CartItemResponse;
import com.oneshop.dto.response.CartResponse;
import com.oneshop.dto.response.CheckoutPreviewResponse;
import com.oneshop.dto.response.CheckoutResultResponse;
import com.oneshop.dto.response.FulfillmentSummaryResponse;
import com.oneshop.dto.response.OrderItemResponse;
import com.oneshop.dto.response.OrderSummaryResponse;
import com.oneshop.dto.response.PickupStoreOption;
import com.oneshop.entity.Cart;
import com.oneshop.entity.AddressCodes;
import com.oneshop.entity.CustomerAddress;
import com.oneshop.entity.CartItem;
import com.oneshop.entity.CheckoutSession;
import com.oneshop.entity.CheckoutStatus;
import com.oneshop.entity.DeliveryMode;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.IdempotencyKey;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderFulfillmentStatusHistory;
import com.oneshop.entity.OrderItem;
import com.oneshop.entity.OrderOtpVerification;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.OrderStatusHistory;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.Product;
import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.CheckoutConflictException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.CheckoutSessionRepository;
import com.oneshop.repository.CustomerAddressRepository;
import com.oneshop.repository.IdempotencyKeyRepository;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderFulfillmentStatusHistoryRepository;
import com.oneshop.repository.OrderItemRepository;
import com.oneshop.repository.OrderOtpVerificationRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderStatusHistoryRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.InventoryService;
import com.oneshop.service.PaymentDeadlinePolicy;
import com.oneshop.service.inventory.StockReservationService;
import com.oneshop.service.PaymentService;
import com.oneshop.service.StoreAllocationService;
import com.oneshop.service.allocation.AllocatedLine;
import com.oneshop.service.allocation.AddressCatalogue;
import com.oneshop.service.allocation.ShippingFeeCalculator.Quote;
import com.oneshop.service.allocation.AllocationDemand;
import com.oneshop.service.allocation.AllocationResult;
import com.oneshop.service.allocation.DeliveryServiceAreaPolicy;
import com.oneshop.service.allocation.ExpressDeliveryPolicy;
import com.oneshop.service.allocation.LockedAllocation;
import com.oneshop.service.allocation.ShippingAddressValidator;
import com.oneshop.service.allocation.ShippingFeeCalculator;
import com.oneshop.service.allocation.StoreAllocation;
import com.oneshop.service.cod.CodOtpService;
import com.oneshop.service.cod.CodPolicyService;
import com.oneshop.service.promotion.PromotionCalculator;
import com.oneshop.service.promotion.PromotionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * V3 checkout. See {@link CheckoutService} for the business rules; this class is the one transaction that applies
 * them. Lock order inside {@link #placeOrder}: the customer's Cart row, then every candidate StoreProduct of the
 * demanded SKUs in ascending id. Nothing is read from a Store, a price or a stock figure supplied by the request.
 */
@Service
@Transactional
public class CheckoutServiceImpl implements CheckoutService {

    private static final String CART_CHANGED =
            "Có sản phẩm đã chọn không còn trong giỏ hàng của bạn. Vui lòng kiểm tra lại giỏ hàng.";
    private static final String NOTE_CONFIRMED = "Hệ thống tự xác nhận đơn hợp lệ";
    private static final String NOTE_FULFILLMENT = "Phân bổ phần hàng cho chi nhánh khi tạo đơn";
    private static final String PHONE_PATTERN = PlaceOrderRequest.RECEIVER_PHONE_REGEX;

    private final CartService cartService;
    private final StoreAllocationService allocationService;
    private final PaymentService paymentService;
    private final InventoryService inventoryService;
    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final UserRepository userRepository;
    private final CustomerAddressRepository addressRepository;
    private final CheckoutSessionRepository checkoutSessionRepository;
    private final IdempotencyKeyRepository keys;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final OrderFulfillmentRepository fulfillmentRepository;
    private final OrderFulfillmentStatusHistoryRepository fulfillmentHistoryRepository;
    private final StoreRepository storeRepository;
    private final ShippingFeeCalculator shippingFees;
    private final AddressCatalogue catalogue;
    private final StoreProductRepository offers;
    private final DeliveryServiceAreaPolicy areaPolicy;
    private final ShippingAddressValidator addressValidator;
    private final CheckoutProperties checkoutProperties;
    private final PaymentProperties paymentProperties;
    private final PaymentDeadlinePolicy deadlines;
    private final StockReservationService reservations;
    private final PromotionService promotionService;
    private final CodPolicyService codPolicyService;
    private final ExpressDeliveryPolicy express;
    private static final String EXPRESS_UNAVAILABLE = "Giao nhanh 2 giờ không khả dụng cho đơn hàng này.";
    private final CodOtpService codOtpService;
    private final OrderOtpVerificationRepository otpVerifications;

    public CheckoutServiceImpl(CartService cartService, StoreAllocationService allocationService,
                               PaymentService paymentService, InventoryService inventoryService,
                               CartRepository cartRepository, CartItemRepository cartItemRepository,
                               UserRepository userRepository, CustomerAddressRepository addressRepository,
                               CheckoutSessionRepository checkoutSessionRepository, OrderRepository orderRepository,
                               OrderItemRepository orderItemRepository, OrderStatusHistoryRepository historyRepository,
                               OrderFulfillmentRepository fulfillmentRepository,
                               OrderFulfillmentStatusHistoryRepository fulfillmentHistoryRepository,
                               StoreRepository storeRepository, ShippingFeeCalculator shippingFees,
                               DeliveryServiceAreaPolicy areaPolicy, CheckoutProperties checkoutProperties,
                               PaymentProperties paymentProperties, PaymentDeadlinePolicy deadlines,
                               ShippingAddressValidator addressValidator, PromotionService promotionService,
                               StockReservationService reservations, IdempotencyKeyRepository keys,
                               AddressCatalogue catalogue, StoreProductRepository offers,
                               CodPolicyService codPolicyService, ExpressDeliveryPolicy express,
                               CodOtpService codOtpService, OrderOtpVerificationRepository otpVerifications) {
        this.express = express;
        this.catalogue = catalogue;
        this.offers = offers;
        this.keys = keys;
        this.reservations = reservations;
        this.cartService = cartService;
        this.allocationService = allocationService;
        this.paymentService = paymentService;
        this.inventoryService = inventoryService;
        this.cartRepository = cartRepository;
        this.cartItemRepository = cartItemRepository;
        this.userRepository = userRepository;
        this.addressRepository = addressRepository;
        this.checkoutSessionRepository = checkoutSessionRepository;
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.historyRepository = historyRepository;
        this.fulfillmentRepository = fulfillmentRepository;
        this.fulfillmentHistoryRepository = fulfillmentHistoryRepository;
        this.storeRepository = storeRepository;
        this.shippingFees = shippingFees;
        this.areaPolicy = areaPolicy;
        this.addressValidator = addressValidator;
        this.checkoutProperties = checkoutProperties;
        this.paymentProperties = paymentProperties;
        this.deadlines = deadlines;
        this.promotionService = promotionService;
        this.codPolicyService = codPolicyService;
        this.codOtpService = codOtpService;
        this.otpVerifications = otpVerifications;
    }

    // ------------------------------------------------------------------ checkout page

    @Override
    @Transactional(readOnly = true)
    public CheckoutPreviewResponse prepare(String customerEmail, Collection<Long> cartItemIds) {
        return preview(customerEmail, cartItemIds, FulfillmentType.DELIVERY, null, null, null, null);
    }

    @Override
    @Transactional(readOnly = true)
    public CheckoutPreviewResponse preview(String customerEmail, Collection<Long> cartItemIds,
                                           FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                                           Long pickupStoreId, String shippingAddress, String promotionCode) {
        return preview(customerEmail, cartItemIds, fulfillmentType, paymentMethod, pickupStoreId,
                shippingAddress, promotionCode, null, null);
    }

    private AddressCodes savedCodes(String email) {
        return addressRepository.findByUserEmailOrderByDefaultAddressDescCreatedAtDesc(email).stream()
                .findFirst().map(CustomerAddress::getCodes).orElse(null);
    }

    private String region(AddressCodes codes) {
        return catalogue.region(codes == null ? null : codes.provinceCode());
    }

    @Override
    @Transactional(readOnly = true)
    public Quote cartShipping(String email, BigDecimal goods) {
        return shippingFees.quote(FulfillmentType.DELIVERY, region(savedCodes(email)), goods).orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    public CheckoutPreviewResponse preview(String customerEmail, Collection<Long> cartItemIds,
                                           FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                                           Long pickupStoreId, String shippingAddress, String promotionCode,
                                           AddressCodes selected) {
        return preview(customerEmail, cartItemIds, fulfillmentType, paymentMethod, pickupStoreId,
                shippingAddress, promotionCode, selected, DeliveryMode.STANDARD, null);
    }

    @Override
    @Transactional(readOnly = true)
    public CheckoutPreviewResponse preview(String customerEmail, Collection<Long> cartItemIds,
                                           FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                                           Long pickupStoreId, String shippingAddress, String promotionCode,
                                           AddressCodes selected, DeliveryMode deliveryMode) {
        return preview(customerEmail, cartItemIds, fulfillmentType, paymentMethod, pickupStoreId,
                shippingAddress, promotionCode, selected, deliveryMode, null);
    }

    @Override
    @Transactional(readOnly = true)
    public CheckoutPreviewResponse preview(String customerEmail, Collection<Long> cartItemIds,
                                           FulfillmentType fulfillmentType, PaymentMethod paymentMethod,
                                           Long pickupStoreId, String shippingAddress, String promotionCode,
                                           AddressCodes selected, DeliveryMode deliveryMode,
                                           String receiverPhoneOverride) {
        CartResponse selection = cartService.getSelection(customerEmail, cartItemIds);
        User user = user(customerEmail);
        var address = addressRepository.findByUserEmailOrderByDefaultAddressDescCreatedAtDesc(customerEmail).stream()
                .findFirst();
        String receiverName = address.map(a -> a.getReceiverName()).orElse(user.getFullName());
        String receiverPhone = StringUtils.hasText(receiverPhoneOverride) ? receiverPhoneOverride.trim()
                : address.map(a -> a.getReceiverPhone()).orElse(user.getPhone());
        String suggestedAddress = StringUtils.hasText(shippingAddress) ? shippingAddress.trim()
                : address.map(a -> a.getAddressLine()).orElse(null);

        FulfillmentType type = fulfillmentType == null ? FulfillmentType.DELIVERY : fulfillmentType;
        PaymentMethod method = paymentMethod != null ? paymentMethod
                : type == FulfillmentType.DELIVERY ? PaymentMethod.COD : PaymentMethod.PAY_AT_STORE;

        List<AllocationDemand> demands = selection.items().stream()
                .map(item -> new AllocationDemand(item.productId(), item.quantity())).toList();
        boolean onlineEnabled = onlineOpen();
        AddressCodes codes = selected != null ? selected : address.map(CustomerAddress::getCodes).orElse(null);
        boolean fast = deliveryMode == DeliveryMode.EXPRESS_2H;
        if (fast && type != FulfillmentType.DELIVERY) throw new BadRequestException("deliveryMode", EXPRESS_UNAVAILABLE);
        Quote quote = fast ? express.quote() : shippingFees.quote(type, region(codes), selection.total()).orElse(null);
        String deliveryBlocked = deliveryBlockedReason();
        AllocationResult expressPlan = type == FulfillmentType.DELIVERY && deliveryBlocked == null
                && codes != null && codes.provinceCode() != null && express.beforeCutoff()
                ? allocationService.previewExpress(demands, codes.provinceCode()) : null;
        boolean expressAvailable = expressPlan != null && expressPlan.singleStore();
        if (fast && !expressAvailable) deliveryBlocked = EXPRESS_UNAVAILABLE;
        if (quote == null) deliveryBlocked = "Chưa có phí giao hàng cho vùng này.";
        var covering = allocationService.pickupStoresCovering(demands);
        List<PickupStoreOption> pickupStores = covering.stream()
                .map(store -> new PickupStoreOption(store.getId(), store.getName(), store.getAddress())).toList();

        AllocationPlanResponse plan = null;
        String problem = null;
        BigDecimal fee = quote == null ? null : quote.fee();
        PickupStoreOption suggestion = null;
        int orderCount = 1;
        BigDecimal grandTotal = null;
        PromotionService.Applied applied = null;
        String promotionProblem = null;
        List<PromotionService.Option> promotionOptions = List.of();
        BigDecimal discount = BigDecimal.ZERO;

        if (type == FulfillmentType.DELIVERY && deliveryBlocked != null) {
            problem = deliveryBlocked;
        } else if (type == FulfillmentType.DELIVERY && StringUtils.hasText(suggestedAddress)
                && addressProblem(suggestedAddress) != null) {
            problem = addressProblem(suggestedAddress);
        } else if (type == FulfillmentType.STORE_PICKUP && pickupStoreId == null) {
            problem = pickupStores.isEmpty()
                    ? "Hiện chưa có chi nhánh nào đủ toàn bộ sản phẩm để nhận tại cửa hàng."
                    : "Vui lòng chọn chi nhánh nhận hàng.";
        } else {
            AllocationResult result = fast ? expressPlan
                    : allocationService.preview(demands, type, pickupStoreId, suggestedAddress,
                            codes == null ? null : codes.provinceCode());
            if (!result.success()) {
                problem = failureMessage(result, productLabels(selection));
                if (type == FulfillmentType.DELIVERY && codes != null) {
                    suggestion = covering.stream().filter(s -> catalogue.matches(codes.provinceCode(), s.getProvinceCity()))
                            .map(s -> new PickupStoreOption(s.getId(), s.getName(), s.getAddress())).findFirst().orElse(null);
                }
            } else {
                plan = planOf(result, selection);
                // The promotion takes off the goods only; shipping fee is added after it.
                promotionOptions = promotionService.options(user.getId(), plan.itemsTotal());
                PromotionService.Check check = promotionService.check(user.getId(), promotionCode, plan.itemsTotal());
                applied = check.applied();
                promotionProblem = check.problem();
                discount = applied == null ? BigDecimal.ZERO : applied.discount();
                if (fee != null) {
                    grandTotal = plan.itemsTotal().subtract(discount).add(fee);
                }
                plan = new AllocationPlanResponse(contextSignature(user.getId(), type, method, deliveryMode, pickupStoreId,
                        signedAddress(suggestedAddress, codes), demands, result, fee, orderCount, grandTotal,
                        applied == null ? null : applied.code(), discount),
                        plan.fulfillmentCount(), plan.itemsTotal(), plan.parts());
            }
        }
        String previewDestination = type == FulfillmentType.DELIVERY
                ? previewDestination(suggestedAddress, codes) : null;
        CodPolicyService.Decision codDecision = type == FulfillmentType.DELIVERY
                ? codPolicyService.decide(PaymentMethod.COD, receiverPhone, previewDestination, grandTotal, user.getId())
                : null;
        String codBlockedReason = codDecision == CodPolicyService.Decision.BLOCKED
                ? codPolicyService.blockReason(PaymentMethod.COD, receiverPhone, previewDestination, grandTotal)
                : null;
        return new CheckoutPreviewResponse(selection, receiverName, receiverPhone, suggestedAddress, type, method,
                pickupStoreId, onlineEnabled, deliveryBlocked == null, deliveryBlocked, pickupStores, plan, problem,
                fee, orderCount, grandTotal, paymentProperties.getPendingTimeoutMinutes(), applied,
                promotionProblem, promotionOptions, discount, codes, quote,
                channelStock(selection, pickupStoreId, fast, expressAvailable ? expressPlan.stores().getFirst().storeId() : null),
                suggestion, codBlockedReason, codDecision, fast ? DeliveryMode.EXPRESS_2H : DeliveryMode.STANDARD,
                expressAvailable, express.quote().fee(), expressAvailable ? "Giao trong vòng 2 giờ" : null);
    }

    private String previewDestination(String suggestedAddress, AddressCodes codes) {
        if (!StringUtils.hasText(suggestedAddress)) {
            return null;
        }
        if (codes != null) {
            try {
                return catalogue.format(suggestedAddress, codes);
            } catch (BadRequestException ignored) {
                // Preview may run while province/district/ward dropdowns are still incomplete.
            }
        }
        return suggestedAddress.trim();
    }

    private String signedAddress(String street, AddressCodes codes) {
        return normalizedAddress(street) + "|" + codes;
    }

    private Map<Long, CheckoutPreviewResponse.Stock> channelStock(CartResponse selection, Long pickupId,
                                                                 boolean fast, Long expressStoreId) {
        var ids = selection.items().stream().map(CartItemResponse::productId).toList();
        Map<Long, Integer> delivery = new LinkedHashMap<>(), pickup = new LinkedHashMap<>();
        for (StoreProduct offer : offers.findCheckoutCandidatesByProductIds(ids)) {
            Store store = offer.getStore();
            Long id = offer.getProduct().getId();
            if (fast ? store.getId().equals(expressStoreId) : store.isWarehouse() && store.isDeliveryEnabled()) {
                delivery.merge(id, offer.getAvailableQuantity(), Math::max);
            }
            if (store.isRetailStore() && store.isPickupEnabled()
                    && (pickupId == null || pickupId.equals(store.getId()))) {
                pickup.merge(id, offer.getAvailableQuantity(), Math::max);
            }
        }
        return ids.stream().collect(Collectors.toMap(Function.identity(), id ->
                new CheckoutPreviewResponse.Stock(delivery.getOrDefault(id, 0), pickup.getOrDefault(id, 0))));
    }

    private AllocationPlanResponse planOf(AllocationResult result, CartResponse selection) {
        Map<Long, CartItemResponse> items = selection.items().stream()
                .collect(Collectors.toMap(CartItemResponse::productId, Function.identity(), (a, b) -> a));
        Map<Long, Store> stores = storeRepository.findAllById(result.stores().stream().map(StoreAllocation::storeId).toList())
                .stream().collect(Collectors.toMap(Store::getId, Function.identity()));
        BigDecimal total = BigDecimal.ZERO;
        List<AllocationPlanResponse.Part> parts = new ArrayList<>();
        for (StoreAllocation allocation : result.stores()) {
            BigDecimal subtotal = BigDecimal.ZERO;
            List<AllocationPlanResponse.Line> lines = new ArrayList<>();
            for (AllocatedLine line : allocation.lines()) {
                CartItemResponse item = items.get(line.productId());
                BigDecimal lineTotal = item.unitPrice().multiply(BigDecimal.valueOf(line.quantity()));
                subtotal = subtotal.add(lineTotal);
                lines.add(new AllocationPlanResponse.Line(line.productId(), item.productName(), line.quantity(),
                        item.unitPrice(), lineTotal));
            }
            Store store = stores.get(allocation.storeId());
            parts.add(new AllocationPlanResponse.Part(allocation.storeId(), store.getName(), store.getAddress(),
                    subtotal, lines));
            total = total.add(subtotal);
        }
        return new AllocationPlanResponse(result.signature(), result.fulfillmentCount(), total, parts);
    }

    /** Why DELIVERY is closed right now, or {@code null} when it is open. */
    private String deliveryBlockedReason() {
        if (!areaPolicy.isDecided()) {
            return "Giao hàng tận nơi tạm thời chưa mở (đang được tắt trong cấu hình hệ thống).";
        }
        if (checkoutProperties.getShippingFeePolicy() == CheckoutProperties.ShippingFeePolicy.UNDECIDED) {
            return "Giao hàng tận nơi tạm thời chưa mở (phí giao hàng đang được tắt trong cấu hình hệ thống).";
        }
        return null;
    }

    private static Map<Long, String> productLabels(CartResponse selection) {
        return selection.items().stream().collect(Collectors.toMap(CartItemResponse::productId,
                item -> item.productName() + " [" + item.sku() + "]", (a, b) -> a));
    }

    private static String failureMessage(AllocationResult result, Map<Long, String> labels) {
        if (!result.shortages().isEmpty()) {
            String details = result.shortages().stream()
                    .map(s -> "\"" + labels.getOrDefault(s.productId(), "#" + s.productId()) + "\" (cần "
                            + s.requested() + ", còn " + s.available() + ")")
                    .collect(Collectors.joining(", "));
            return switch (result.failure()) {
                case OUT_OF_STOCK -> "Nguồn hàng không đủ số lượng cho: " + details
                        + ". Vui lòng giảm số lượng hoặc điều chỉnh giỏ hàng.";
                case INSUFFICIENT_AT_PICKUP_STORE -> "Chi nhánh nhận hàng đã chọn không đủ: " + details
                        + ". Vui lòng chọn chi nhánh khác, điều chỉnh giỏ hàng hoặc chuyển sang giao hàng.";
                default -> "Hiện chưa có nguồn hàng phù hợp để phục vụ đơn này.";
            };
        }
        String which = result.unfulfilledProductIds().stream()
                .map(id -> "\"" + labels.getOrDefault(id, "#" + id) + "\"")
                .collect(Collectors.joining(", "));
        return switch (result.failure()) {
            case OUT_OF_STOCK -> "Nguồn hàng không đủ cho: " + which
                    + ". Vui lòng giảm số lượng hoặc điều chỉnh giỏ hàng.";
            case INSUFFICIENT_AT_PICKUP_STORE -> "Chi nhánh nhận hàng đã chọn không đủ: " + which
                    + ". Vui lòng chọn chi nhánh khác, điều chỉnh giỏ hàng hoặc chuyển sang giao hàng.";
            case NO_ELIGIBLE_STORE -> which.isEmpty()
                    ? "Hiện chưa có nguồn hàng phù hợp để phục vụ đơn này."
                    : "Hiện chưa có kho tổng hoặc chi nhánh phù hợp để phục vụ: " + which + ".";
            case NO_DEMAND -> "Vui lòng chọn ít nhất một sản phẩm để đặt hàng.";
        };
    }

    // ------------------------------------------------------------------ place the order

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CheckoutResultResponse placeOrder(String customerEmail, PlaceOrderRequest request) {
        User user = user(customerEmail);
        // Serialize this user's attempts; READ_COMMITTED sees the winner even after waiting on its cart lock.
        Cart cart = cartRepository.findByUserIdForUpdate(user.getId())
                .orElseThrow(() -> new BadRequestException("cartItemIds", CART_CHANGED));
        String key = request.idempotencyKey();
        if (key != null) {
            if (!key.matches("[!-~]{1,128}")) {
                throw new BadRequestException("idempotencyKey", "Khóa đặt hàng không hợp lệ.");
            }
            var previous = keys.findByUserIdAndRequestKey(user.getId(), key);
            if (previous.isPresent()) {
                return getCheckout(customerEmail, previous.get().getCheckoutId());
            }
        }
        Set<Long> wantedIds = new LinkedHashSet<>(request.cartItemIds() == null ? List.<Long>of() : request.cartItemIds());
        wantedIds.remove(null);
        if (wantedIds.isEmpty()) {
            throw new BadRequestException("cartItemIds", "Vui lòng chọn ít nhất một sản phẩm để đặt hàng.");
        }
        requireValidChoice(request);
        requireOpenFlow(request);
        FulfillmentType type = request.fulfillmentType();
        PaymentMethod method = request.paymentMethod();
        List<CartItem> lines = cartItemRepository.findByCartId(cart.getId()).stream()
                .filter(line -> wantedIds.contains(line.getId()))
                .toList();
        if (lines.size() != wantedIds.size()) {
            throw new BadRequestException("cartItemIds", CART_CHANGED);
        }

        // 2. SKUs and the single online price. The StoreProduct of a cart line, if any, is deliberately not read.
        Map<Long, CartItem> lineByProduct = new LinkedHashMap<>();
        for (CartItem line : lines) {
            Product product = line.getProduct();
            if (product.getStatus() != ProductStatus.ACTIVE || product.getPrice() == null
                    || product.getPrice().signum() <= 0) {
                throw new BadRequestException("cartItemIds", "\"" + product.getName() + "\" hiện không còn bán. "
                        + "Vui lòng bỏ sản phẩm này khỏi lựa chọn.");
            }
            lineByProduct.put(product.getId(), line);
        }
        List<AllocationDemand> demands = lineByProduct.entrySet().stream()
                .map(entry -> new AllocationDemand(entry.getKey(), entry.getValue().getQuantity())).toList();

        // 3. Allocation on StoreProduct rows locked in ascending id order, read under that lock.
        AddressCodes codes = type == FulfillmentType.STORE_PICKUP ? null : request.codes();
        if (type == FulfillmentType.DELIVERY && codes == null) codes = savedCodes(customerEmail);
        boolean fast = request.deliveryMode() == DeliveryMode.EXPRESS_2H;
        if (fast && (codes == null || codes.provinceCode() == null || !express.beforeCutoff())) {
            throw new CheckoutConflictException(CheckoutConflictException.CODE_NOT_ALLOCATABLE, EXPRESS_UNAVAILABLE);
        }
        LockedAllocation locked = fast ? allocationService.allocateExpressForUpdate(demands, codes.provinceCode())
                : allocationService.allocateForUpdate(demands, type, request.pickupStoreId(), request.shippingAddress(),
                        codes == null ? null : codes.provinceCode());
        AllocationResult plan = locked.result();
        if (fast && (!plan.singleStore() || !express.beforeCutoff())) {
            throw new CheckoutConflictException(CheckoutConflictException.CODE_NOT_ALLOCATABLE, EXPRESS_UNAVAILABLE);
        }
        if (!plan.success() || !plan.singleStore()) {
            Map<Long, String> labels = lineByProduct.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                    entry -> entry.getValue().getProduct().getName() + " [" + entry.getValue().getProduct().getSku() + "]"));
            throw new CheckoutConflictException(CheckoutConflictException.CODE_NOT_ALLOCATABLE,
                    plan.success() ? "Đơn hàng phải được xuất từ một nguồn cung ứng duy nhất."
                            : failureMessage(plan, labels));
        }

        // 4. What the customer confirmed must still be what will be created (always 1 Order, 1 Fulfillment, 1 fee).
        StoreAllocation allocation = plan.stores().getFirst();
        BigDecimal goodsTotal = BigDecimal.ZERO;
        for (AllocatedLine line : allocation.lines()) {
            BigDecimal unitPrice = lineByProduct.get(line.productId()).getProduct().getPrice();
            goodsTotal = goodsTotal.add(unitPrice.multiply(BigDecimal.valueOf(line.quantity())));
        }

        String destination = type == FulfillmentType.DELIVERY ? catalogue.format(request.shippingAddress(), codes) : null;
        Quote quote = fast ? express.quote()
                : shippingFees.quote(type, region(codes), goodsTotal).orElseThrow(this::deliveryPolicyPending);
        BigDecimal fee = quote.fee();
        // 4b. The ONE promotion code of this checkout: locked last, evaluated against the goods total.
        PromotionService.Evaluation promotion = promotionService.lockAndEvaluate(user, request.promotionCode(), goodsTotal);
        BigDecimal discount = promotion == null ? BigDecimal.ZERO : promotion.discount();
        BigDecimal sessionTotal = goodsTotal.subtract(discount).add(fee);
        if (request.expectedTotal() != null && request.expectedTotal().compareTo(sessionTotal) != 0) {
            throw new CheckoutConflictException(CheckoutConflictException.CODE_TOTAL_CHANGED,
                    "Tổng tiền đã thay đổi so với lúc bạn xem (giá hoặc phí cập nhật). Vui lòng kiểm tra và xác nhận lại.");
        }
        if (StringUtils.hasText(request.planSignature())) {
            String current = contextSignature(user.getId(), type, method, request.deliveryMode(), request.pickupStoreId(),
                    signedAddress(request.shippingAddress(), codes), demands, plan, fee, 1, sessionTotal,
                    promotion == null ? null : promotion.promotion().getCode(), discount);
            if (!current.equals(request.planSignature())) {
                throw new CheckoutConflictException(CheckoutConflictException.CODE_PLAN_CHANGED,
                        "Nguồn hàng, phí hoặc cách nhận của đơn đã thay đổi so với lúc bạn xem. "
                                + "Vui lòng kiểm tra và xác nhận lại.");
            }
        }
        CodPolicyService.Decision codDecision = codPolicyService.decide(method, request.receiverPhone(), destination,
                sessionTotal, user.getId());
        if (codDecision == CodPolicyService.Decision.BLOCKED) {
            throw new BadRequestException("paymentMethod",
                    codPolicyService.blockReason(method, request.receiverPhone(), destination, sessionTotal));
        }
        OrderOtpVerification verifiedCodOtp = codDecision == CodPolicyService.Decision.OTP_REQUIRED
                ? codOtpService.requireVerified(customerEmail, key, request.receiverPhone()) : null;
        if (method == PaymentMethod.ONLINE && sessionTotal.signum() > 0 && gateway != null) {
            gateway.validateOnlineAmount(sessionTotal);
        }

        CheckoutSession session = new CheckoutSession();
        session.setUser(user);
        session.setStatus(CheckoutStatus.CREATED);
        session.setTotalAmount(sessionTotal);
        checkoutSessionRepository.save(session);
        if (key != null) {
            keys.save(new IdempotencyKey(session.getId(), user.getId(), key));
        }
        if (codes != null && Boolean.TRUE.equals(request.saveAddress())) {
            saveDefaultAddress(user, request, codes);
        }

        if (promotion != null) {
            promotionService.commitUse(promotion, user, session);
        }
        Order createdOrder = createOrder(session, user, request, allocation, sessionTotal, quote, codes, destination,
                lineByProduct, locked, discount, promotion == null ? null : promotion.promotion().getCode());
        if (verifiedCodOtp != null) {
            verifiedCodOtp.setOrder(createdOrder);
            verifiedCodOtp.setCheckoutSession(session);
            otpVerifications.save(verifiedCodOtp);
        }

        // 6. Only the lines that were checked out leave the cart.
        cartItemRepository.deleteAll(lines);
        cartItemRepository.flush();

        return toResult(session);
    }

    private void saveDefaultAddress(User user, PlaceOrderRequest request, AddressCodes codes) {
        var saved = addressRepository.findByUserIdOrderByDefaultAddressDescCreatedAtDesc(user.getId());
        var address = saved.stream().filter(CustomerAddress::isDefaultAddress).findFirst()
                .orElseGet(CustomerAddress::new);
        address.setUser(user);
        address.setDefaultAddress(true);
        address.setReceiverName(request.receiverName().trim());
        address.setReceiverPhone(request.receiverPhone().trim());
        address.setAddressLine(request.shippingAddress().trim());
        address.setCodes(codes);
        addressRepository.save(address);
    }

    private Order createOrder(CheckoutSession session, User user, PlaceOrderRequest request,
                              StoreAllocation allocation, BigDecimal total, Quote quote, AddressCodes codes, String destination,
                              Map<Long, CartItem> lineByProduct, LockedAllocation locked, BigDecimal orderDiscount,
                              String promotionCode) {
        PaymentMethod method = request.paymentMethod();
        Store onlyStore = locked.lockedStoreProducts()
                .get(allocation.lines().get(0).storeProductId()).getStore();

        Order order = new Order();
        order.setCheckoutSession(session);
        order.setUser(user);
        order.setStore(onlyStore);
        order.setFulfillmentType(request.fulfillmentType());
        order.setDeliveryMode(request.deliveryMode());
        order.setPaymentMethod(method);
        boolean free = total.signum() == 0;
        boolean needsGateway = !free && method == PaymentMethod.ONLINE;
        // only ONLINE has nothing left to collect; COD and PAY_AT_STORE are still recorded (0 VND) at hand-over so fulfillment and cancellation keep working
        order.setPaymentStatus(free && method == PaymentMethod.ONLINE ? OrderPaymentStatus.PAID : OrderPaymentStatus.UNPAID);
        order.setOrderStatus(needsGateway ? OrderStatus.PENDING_PAYMENT : OrderStatus.CONFIRMED);
        order.setReceiverName(request.receiverName().trim());
        order.setReceiverPhone(request.receiverPhone().trim());
        order.setShippingAddress(destination);
        order.setCodes(codes);
        order.setFreeShippingThreshold(quote.threshold());
        order.setTotalAmount(total);
        order.setGoodsSubtotal(total.subtract(quote.fee()).add(orderDiscount).setScale(2));
        order.setShippingFee(quote.fee());
        order.setDiscountAmount(orderDiscount.setScale(2));
        order.setPromotionCode(promotionCode);
        orderRepository.save(order);

        // the Order discount is shared between its lines in proportion to their value, to the exact VND
        List<AllocatedLine> allLines = allocation.lines();
        List<BigDecimal> lineDiscounts = PromotionCalculator.allocate(orderDiscount, allLines.stream()
                .map(line -> lineByProduct.get(line.productId()).getProduct().getPrice()
                        .multiply(BigDecimal.valueOf(line.quantity()))).toList());
        if (lineDiscounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .compareTo(orderDiscount.setScale(2)) != 0) {
            throw new IllegalStateException("Order discount allocation does not sum to orders.discount_amount.");
        }
        int lineNo = 0;

        OrderFulfillment fulfillment = new OrderFulfillment();
        fulfillment.setOrder(order);
        fulfillment.setStore(onlyStore);
        fulfillment.setFulfillmentType(request.fulfillmentType());
        fulfillment.setDeliveryMode(request.deliveryMode());
        fulfillment.setStatus(OrderFulfillmentStatus.CONFIRMED);
        fulfillmentRepository.save(fulfillment);

        for (AllocatedLine line : allLines) {
            StoreProduct storeProduct = locked.lockedStoreProducts().get(line.storeProductId());
            Product product = lineByProduct.get(line.productId()).getProduct();
            OrderItem item = new OrderItem();
            item.setOrder(order);
            item.setFulfillment(fulfillment);
            item.setStoreProduct(storeProduct);
            item.setProductName(product.getName());
            item.setUnitPrice(product.getPrice());
            item.setQuantity(line.quantity());
            item.setSubtotal(product.getPrice().multiply(BigDecimal.valueOf(line.quantity())));
            item.setDiscountAmount(lineDiscounts.get(lineNo++));
            orderItemRepository.save(item);
            if (needsGateway) {
                reservations.reserve(order, storeProduct, line.quantity(), deadlines.paymentDeadline(order));
            } else {
                inventoryService.deductForOrder(storeProduct, line.quantity(), order);
            }
        }

        OrderFulfillmentStatusHistory fulfillmentEntry = new OrderFulfillmentStatusHistory();
        fulfillmentEntry.setFulfillment(fulfillment);
        fulfillmentEntry.setOldStatus(null);
        fulfillmentEntry.setNewStatus(OrderFulfillmentStatus.CONFIRMED);
        fulfillmentEntry.setChangedBy(null);
        fulfillmentEntry.setNote(NOTE_FULFILLMENT);
        fulfillmentHistoryRepository.save(fulfillmentEntry);

        OrderStatusHistory entry = new OrderStatusHistory();
        entry.setOrder(order);
        entry.setOldStatus(null);
        entry.setNewStatus(order.getOrderStatus());
        entry.setChangedBy(null);
        entry.setNote(needsGateway
                ? "Tạo đơn ONLINE; chờ thanh toán trong " + paymentProperties.getPendingTimeoutMinutes() + " phút"
                : NOTE_CONFIRMED);
        historyRepository.save(entry);

        if (needsGateway) {
            paymentService.initializeOnlineAttempt(order);
        }
        return order;
    }

    // ------------------------------------------------------------------ plan fingerprint

    /**
     * Fingerprint of everything the customer confirms: who (user), what (SKUs and quantities), from where (the
     * allocation, StoreProduct by StoreProduct), how (fulfillment type, payment method, pickup Store or delivery
     * address), how many Orders and how much (shipping fee per Order, total). The same method builds it for the
     * preview and for placing the order, so a change of any of them between the two is detected; it is recomputed
     * from the database and never taken from the browser.
     */
    private static String contextSignature(Long userId, FulfillmentType type, PaymentMethod method, DeliveryMode mode,
                                           Long pickupStoreId, String address, Collection<AllocationDemand> demands,
                                           AllocationResult result, BigDecimal fee, int orderCount, BigDecimal total,
                                           String promotionCode, BigDecimal discount) {
        StringBuilder plain = new StringBuilder("v1|u=").append(userId)
                .append("|f=").append(type).append("|m=").append(method)
                .append("|p=").append(type == FulfillmentType.STORE_PICKUP ? String.valueOf(pickupStoreId) : "-")
                .append("|a=").append(type == FulfillmentType.DELIVERY ? normalizedAddress(address) : "-")
                .append("|d=");
        demands.stream().sorted(Comparator.comparing(AllocationDemand::productId))
                .forEach(d -> plain.append(d.productId()).append('x').append(d.quantity()).append(','));
        plain.append("|r=").append(result.signature())
                .append("|fee=").append(money(fee)).append("|n=").append(orderCount).append("|t=").append(money(total))
                .append("|promo=").append(promotionCode == null ? "-" : promotionCode)
                .append("|disc=").append(money(discount == null ? BigDecimal.ZERO : discount));
        if (mode == DeliveryMode.EXPRESS_2H) plain.append("|mode=").append(mode);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(plain.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? "-" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String normalizedAddress(String address) {
        return address == null ? "" : address.trim().replaceAll("\\s+", " ");
    }

    /** The reason a typed address cannot be used, or {@code null}. */
    private String addressProblem(String address) {
        try {
            addressValidator.requireValid(address);
            return null;
        } catch (BadRequestException ex) {
            return ex.getMessage();
        }
    }

    // ------------------------------------------------------------------ checks

    private void requireValidChoice(PlaceOrderRequest request) {
        FulfillmentType fulfillment = request.fulfillmentType();
        if (request.deliveryMode() == DeliveryMode.EXPRESS_2H && fulfillment != FulfillmentType.DELIVERY) {
            throw new BadRequestException("deliveryMode", EXPRESS_UNAVAILABLE);
        }
        PaymentMethod payment = request.paymentMethod();
        if (fulfillment == null) {
            throw new BadRequestException("fulfillmentType", "Vui lòng chọn cách nhận hàng.");
        }
        if (payment == null) {
            throw new BadRequestException("paymentMethod", "Vui lòng chọn phương thức thanh toán.");
        }
        // Roadmap V2 6.4: DELIVERY pays by COD or ONLINE, STORE_PICKUP by PAY_AT_STORE or ONLINE
        boolean allowed = fulfillment == FulfillmentType.DELIVERY
                ? payment == PaymentMethod.COD || payment == PaymentMethod.ONLINE
                : payment == PaymentMethod.PAY_AT_STORE || payment == PaymentMethod.ONLINE;
        if (!allowed) {
            throw new BadRequestException("paymentMethod", fulfillment == FulfillmentType.DELIVERY
                    ? "Đơn giao hàng chỉ thanh toán khi nhận hàng (COD) hoặc trực tuyến."
                    : "Đơn nhận tại cửa hàng chỉ thanh toán tại cửa hàng hoặc trực tuyến.");
        }
        if (!StringUtils.hasText(request.receiverName()) || request.receiverName().trim().length() > 150) {
            throw new BadRequestException("receiverName", "Vui lòng nhập tên người nhận (tối đa 150 ký tự).");
        }
        if (request.receiverPhone() == null || !request.receiverPhone().trim().matches(PHONE_PATTERN)) {
            throw new BadRequestException("receiverPhone", "Số điện thoại người nhận không hợp lệ.");
        }
        if (fulfillment == FulfillmentType.DELIVERY) {
            addressValidator.requireValid(request.shippingAddress());
        }
        if (fulfillment == FulfillmentType.STORE_PICKUP && request.pickupStoreId() == null) {
            throw new BadRequestException("pickupStoreId", "Vui lòng chọn chi nhánh nhận hàng.");
        }
    }

    /** Flows that stay closed until their business decision / dependency exists (fail closed). */
    private void requireOpenFlow(PlaceOrderRequest request) {
        if (request.paymentMethod() == PaymentMethod.ONLINE && !onlineOpen()) {
            throw new CheckoutConflictException(CheckoutConflictException.CODE_ONLINE_CHECKOUT_DISABLED,
                    "Thanh toán trực tuyến tạm thời chưa mở. Vui lòng chọn phương thức thanh toán khác.");
        }
        if (request.fulfillmentType() == FulfillmentType.DELIVERY && deliveryBlockedReason() != null) {
            throw deliveryPolicyPending();
        }
    }

    /**
     * ONLINE requires the checkout switch and at least one available provider.
     */
    private boolean onlineOpen() {
        boolean gatewayOpen = gateway != null ? gateway.onlineAvailable() : paymentProperties.isMockGatewayEnabled();
        return checkoutProperties.isOnlineEnabled() && gatewayOpen;
    }

    private com.oneshop.service.payment.PaymentGatewayRegistry gateway;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGateway(com.oneshop.service.payment.PaymentGatewayRegistry gateway) {
        this.gateway = gateway;
    }

    private CheckoutConflictException deliveryPolicyPending() {
        return new CheckoutConflictException(CheckoutConflictException.CODE_DELIVERY_POLICY_PENDING,
                deliveryBlockedReason() != null ? deliveryBlockedReason()
                        : "Giao hàng tận nơi tạm thời chưa mở.");
    }

    // ------------------------------------------------------------------ read a checkout

    @Override
    @Transactional(readOnly = true)
    public CheckoutResultResponse getCheckout(String customerEmail, Long checkoutId) {
        return toResult(checkoutSessionRepository.findByIdAndUserEmail(checkoutId, customerEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lần đặt hàng này.")));
    }

    private CheckoutResultResponse toResult(CheckoutSession session) {
        List<Order> orders = orderRepository.findByCheckoutSessionIdOrderByIdAsc(session.getId());
        List<Long> orderIds = orders.stream().map(Order::getId).toList();
        List<OrderItem> allItems = orders.isEmpty() ? List.of()
                : orderItemRepository.findByOrderIdInOrderByIdAsc(orderIds);
        List<OrderFulfillment> allFulfillments = orders.isEmpty() ? List.of()
                : fulfillmentRepository.findByOrderIdInOrderByIdAsc(orderIds);

        List<OrderSummaryResponse> summaries = new ArrayList<>();
        for (Order order : orders) {
            List<OrderItemResponse> items = allItems.stream()
                    .filter(item -> item.getOrder().getId().equals(order.getId()))
                    .map(CheckoutServiceImpl::itemOf).toList();
            List<OrderFulfillment> fulfillments = allFulfillments.stream()
                    .filter(f -> f.getOrder().getId().equals(order.getId())).toList();
            List<FulfillmentSummaryResponse> parts = fulfillments.stream().map(f -> new FulfillmentSummaryResponse(
                    f.getId(), f.getStore().getId(), f.getStore().getName(), f.getStore().getAddress(),
                    f.getFulfillmentType(), f.getStatus(),
                    allItems.stream().filter(item -> item.getFulfillment().getId().equals(f.getId()))
                            .map(CheckoutServiceImpl::itemOf).toList(), f.getTrackingCode(), null, f.getReadyAt(),
                    f.getCompletedAt(), f.getDeliveryMode(), f.getDeliveryAttempts(),
                    f.getMaxDeliveryAttempts())).toList();
            Store single = fulfillments.size() == 1 ? fulfillments.get(0).getStore() : null;
            summaries.add(new OrderSummaryResponse(order.getId(), single == null ? null : single.getId(),
                    single != null ? single.getName() : "Nhiều chi nhánh (" + fulfillments.size() + ")",
                    single == null ? null : single.getAddress(), order.getFulfillmentType(), order.getPaymentMethod(),
                    order.getPaymentStatus(), order.getOrderStatus(), order.getReceiverName(),
                    order.getReceiverPhone(), order.getShippingAddress(), order.getTotalAmount(), items, parts,
                    deadlines.paymentDeadline(order), order.getShippingFee()));
        }
        return new CheckoutResultResponse(session.getId(), session.getStatus(), session.getTotalAmount(),
                session.getCreatedAt(), summaries);
    }

    private static OrderItemResponse itemOf(OrderItem item) {
        return new OrderItemResponse(item.getProductName(), item.getUnitPrice(), item.getQuantity(),
                item.getSubtotal());
    }

    private User user(String customerEmail) {
        return userRepository.findByEmail(customerEmail)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + customerEmail));
    }
}
