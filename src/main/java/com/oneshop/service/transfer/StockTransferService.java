package com.oneshop.service.transfer;

import com.oneshop.dto.request.StockThresholdRequest;
import com.oneshop.dto.request.StockTransferCreateRequest;
import com.oneshop.dto.request.StockTransferItemRequest;
import com.oneshop.dto.response.LowStockAlertResponse;
import com.oneshop.dto.response.StockTransferItemResponse;
import com.oneshop.dto.response.StockTransferResponse;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.InventoryMovement;
import com.oneshop.entity.InventoryMovementType;
import com.oneshop.entity.Product;
import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.StockTransfer;
import com.oneshop.entity.StockTransferItem;
import com.oneshop.entity.StockTransferStatus;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreProductBatch;
import com.oneshop.entity.StoreType;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.InventoryMovementRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StockTransferRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.StaffStoreScopeService;
import com.oneshop.service.inventory.batch.BatchAllocation;
import com.oneshop.service.inventory.batch.BatchInventoryService;
import com.oneshop.service.query.Paging;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Lifecycle service for internal {@link StockTransfer}s between the central {@code WAREHOUSE} and
 * {@code RETAIL_STORE} branches (D3). Enforces branch pairing, store assignment scope, four-eyes
 * approval ({@code creator != approver}), and balanced {@link InventoryMovement} ledger rows.
 */
@Service
@Validated
@Transactional(readOnly = true)
public class StockTransferService {

    private static final int PRODUCT_OPTION_PAGE_SIZE = 500;
    private static final int OWN_STOCK_PAGE_SIZE = 200;
    private static final String TRANSFER_OUT_PREFIX = "Xuất điều chuyển #";
    private static final String TRANSFER_OUT_TO = " tới ";

    private final StockTransferRepository transfers;
    private final StoreRepository stores;
    private final ProductRepository products;
    private final StoreProductRepository storeProducts;
    private final InventoryMovementRepository movements;
    private final UserRepository users;
    private final StaffStoreScopeService scope;
    private final BatchInventoryService batches;
    private final Clock clock;

    public StockTransferService(StockTransferRepository transfers, StoreRepository stores,
                                ProductRepository products, StoreProductRepository storeProducts,
                                InventoryMovementRepository movements, UserRepository users,
                                StaffStoreScopeService scope, BatchInventoryService batches, Clock clock) {
        this.transfers = transfers;
        this.stores = stores;
        this.products = products;
        this.storeProducts = storeProducts;
        this.movements = movements;
        this.users = users;
        this.scope = scope;
        this.batches = batches;
        this.clock = clock;
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF')")
    public Page<StockTransferResponse> listTransfers(StockTransferStatus status, int page) {
        List<Long> storeIds = scope.getAssignedStoreIds();
        return transfers.findForStores(storeIds, status, Paging.page(page, 20)).map(this::toResponse);
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'STORE_MANAGER')")
    public List<LowStockAlertResponse> getLowStockAlerts() {
        List<Long> storeIds = scope.getAssignedStoreIds();
        return storeProducts.findLowStockAlerts(storeIds).stream()
                .map(StockTransferService::toAlertResponse)
                .toList();
    }

    @PreAuthorize("hasRole('WAREHOUSE_MANAGER')")
    public List<LowStockAlertResponse> getBranchLowStockAlertsForWarehouse() {
        scope.getAssignedStoreIds();
        return storeProducts.findRetailLowStockAlerts().stream()
                .map(StockTransferService::toAlertResponse)
                .toList();
    }

    @Transactional
    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'STORE_MANAGER')")
    public LowStockAlertResponse updateThresholds(@NotNull @Valid StockThresholdRequest request) {
        scope.getAssignedStoreIds();
        if (request.maxStock() != null && request.maxStock() < request.minStock()) {
            throw new BadRequestException("maxStock", "Tồn tối đa phải lớn hơn hoặc bằng tồn tối thiểu.");
        }
        return storeProducts.findByIdForUpdate(request.storeProductId())
                .map(sp -> {
                    scope.requireAssignedStore(sp.getStore().getId());
                    sp.setMinStock(request.minStock());
                    sp.setMaxStock(request.maxStock());
                    storeProducts.flush();
                    return toAlertResponse(sp);
                })
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm tại chi nhánh."));
    }

    public record StoreOption(Long id, String code, String name, StoreType storeType) { }

    public record ProductOption(Long id, String sku, String name) { }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF')")
    public List<StoreOption> listCounterpartStores(StoreType targetType) {
        scope.getAssignedStoreIds();
        return stores.findByStatusAndStoreTypeOrderByProvinceCityAscAreaAscNameAsc(ActiveStatus.ACTIVE, targetType)
                .stream().map(s -> new StoreOption(s.getId(), s.getCode(), s.getName(), s.getStoreType())).toList();
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF')")
    public Page<ProductOption> listProductOptions(int page) {
        scope.getAssignedStoreIds();
        return products.findByStatus(ProductStatus.ACTIVE,
                Paging.page(page, PRODUCT_OPTION_PAGE_SIZE).withSort(Sort.by("name", "id")))
                .map(p -> new ProductOption(p.getId(), p.getSku(), p.getName()));
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF')")
    public List<ProductOption> listProductOptions() {
        return listProductOptions(0).getContent();
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'STORE_MANAGER')")
    public Page<LowStockAlertResponse> listOwnStoreProducts(int page) {
        List<Long> storeIds = scope.getAssignedStoreIds();
        return storeProducts.findByStoreIdInOrderByStoreNameAscProductNameAscIdAsc(
                storeIds, Paging.page(page, OWN_STOCK_PAGE_SIZE))
                .map(StockTransferService::toAlertResponse);
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'STORE_MANAGER')")
    public List<LowStockAlertResponse> listOwnStoreProducts() {
        return listOwnStoreProducts(0).getContent();
    }

    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF')")
    public StockTransferResponse getTransfer(Long transferId) {
        List<Long> storeIds = scope.getAssignedStoreIds();
        if (transferId == null) {
            throw notFound(null);
        }
        StockTransfer transfer = transfers.findWithDetailsById(transferId)
                .orElseThrow(() -> notFound(transferId));
        requireEitherSide(storeIds, transfer);
        return toResponse(transfer);
    }

    @Transactional
    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'STORE_MANAGER')")
    public StockTransferResponse create(@NotNull @Valid StockTransferCreateRequest request, String actorEmail) {
        List<Long> assignedIds = scope.getAssignedStoreIds();
        User actor = requireActiveManager(actorEmail);
        if (request.fromStoreId().equals(request.toStoreId())) {
            throw new BadRequestException("toStoreId", "Nơi xuất và nơi nhận phải khác nhau.");
        }
        Store fromStore = stores.findByIdAndStatus(request.fromStoreId(), ActiveStatus.ACTIVE)
                .orElseThrow(() -> new BadRequestException("fromStoreId", "Nơi xuất không tồn tại hoặc đang ngừng hoạt động."));
        Store toStore = stores.findByIdAndStatus(request.toStoreId(), ActiveStatus.ACTIVE)
                .orElseThrow(() -> new BadRequestException("toStoreId", "Nơi nhận không tồn tại hoặc đang ngừng hoạt động."));
        requireWarehouseToRetailPairing(fromStore, toStore);

        if (!assignedIds.contains(fromStore.getId()) && !assignedIds.contains(toStore.getId())) {
            throw new AccessDeniedException("Bạn chỉ được tạo phiếu điều chuyển liên quan đến chi nhánh/kho được phân công.");
        }

        StockTransfer transfer = new StockTransfer();
        transfer.setFromStore(fromStore);
        transfer.setToStore(toStore);
        transfer.setStatus(StockTransferStatus.DRAFT);
        transfer.setCreatedBy(actor);
        transfer.setNote(cleanNote(request.note()));

        Set<Long> seenProducts = new HashSet<>();
        for (StockTransferItemRequest line : request.items()) {
            if (!seenProducts.add(line.productId())) {
                throw new BadRequestException("items", "Mỗi sản phẩm chỉ được xuất hiện 1 dòng trong cùng phiếu.");
            }
            Product product = products.findById(line.productId())
                    .orElseThrow(() -> new BadRequestException("items", "Sản phẩm #" + line.productId() + " không tồn tại."));
            StockTransferItem item = new StockTransferItem();
            item.setProduct(product);
            item.setQuantity(line.quantity());
            storeProducts.findByStoreIdAndProductId(fromStore.getId(), product.getId())
                    .ifPresent(item::setStoreProduct);
            transfer.addItem(item);
        }

        StockTransfer saved = transfers.saveAndFlush(transfer);
        return toResponse(saved);
    }

    @Transactional
    @PreAuthorize("hasRole('WAREHOUSE_MANAGER')")
    public StockTransferResponse approve(Long transferId, String actorEmail) {
        List<Long> assignedIds = scope.getAssignedStoreIds();
        User actor = requireActiveUser(actorEmail);
        if (actor.getRole().getName() != RoleName.WAREHOUSE_MANAGER) {
            throw new AccessDeniedException("Chỉ quản lý kho được duyệt phiếu điều chuyển.");
        }
        StockTransfer transfer = lockTransfer(transferId);
        requireEitherSide(assignedIds, transfer);

        if (transfer.getStatus() != StockTransferStatus.DRAFT || transfer.getApprovedBy() != null) {
            throw new BadRequestException("Phiếu điều chuyển không ở trạng thái chờ duyệt.");
        }
        if (actor.getId().equals(transfer.getCreatedBy().getId())) {
            throw new BadRequestException("approvedBy", "Quy tắc 4 mắt: người duyệt phải khác người tạo phiếu.");
        }

        transfer.setApprovedBy(actor);
        transfer.setApprovedAt(now());
        transfers.flush();
        return toResponse(transfer);
    }

    @Transactional
    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER')")
    public StockTransferResponse ship(Long transferId, String actorEmail) {
        scope.getAssignedStoreIds();
        User actor = requireActiveUser(actorEmail);
        StockTransfer transfer = lockTransfer(transferId);
        scope.requireAssignedStore(transfer.getFromStore().getId());

        if (transfer.getStatus() != StockTransferStatus.DRAFT || transfer.getApprovedBy() == null) {
            throw new BadRequestException("Phiếu điều chuyển cần được duyệt trước khi xuất kho.");
        }

        List<StockTransferItem> items = sortedItems(transfer);
        List<Long> productIds = items.stream().map(i -> i.getProduct().getId()).toList();
        Map<Long, StoreProduct> lockedByProduct = storeProducts
                .findByStoreIdAndProductIdInForUpdate(transfer.getFromStore().getId(), productIds)
                .stream().collect(Collectors.toMap(sp -> sp.getProduct().getId(), Function.identity()));

        for (StockTransferItem item : items) {
            StoreProduct source = lockedByProduct.get(item.getProduct().getId());
            if (source == null) {
                throw new BadRequestException("Nơi xuất chưa có SKU " + item.getProduct().getSku() + " trong tồn kho.");
            }
            if (source.getAvailableQuantity() < item.getQuantity()) {
                throw new BadRequestException("Tồn khả dụng tại nơi xuất không đủ cho SKU " + item.getProduct().getSku()
                        + " (khả dụng: " + source.getAvailableQuantity() + ", cần: " + item.getQuantity() + ").");
            }
            String note = outNote(transfer);
            int before = source.getQuantity();
            if (batches.isBatchManaged(source.getId())) {
                int running = before;
                for (BatchAllocation pick : batches.pickFefo(source.getId(), item.getQuantity())) {
                    int after = running - pick.quantity();
                    source.setQuantity(after);
                    recordMovement(source, pick.batch(), InventoryMovementType.TRANSFER_OUT, -pick.quantity(), running,
                            after, actor, note);
                    running = after;
                }
            } else {
                int after = before - item.getQuantity();
                source.setQuantity(after);
                recordMovement(source, null, InventoryMovementType.TRANSFER_OUT, -item.getQuantity(), before, after,
                        actor, note);
            }
        }

        transfer.setStatus(StockTransferStatus.IN_TRANSIT);
        transfer.setShippedAt(now());
        transfers.flush();
        return toResponse(transfer);
    }

    @Transactional
    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER')")
    public StockTransferResponse receive(Long transferId, String actorEmail) {
        scope.getAssignedStoreIds();
        User actor = requireActiveUser(actorEmail);
        StockTransfer transfer = lockTransfer(transferId);
        scope.requireAssignedStore(transfer.getToStore().getId());
        RoleName role = actor.getRole().getName();
        if (transfer.getToStore().getStoreType() == StoreType.RETAIL_STORE && role != RoleName.STORE_MANAGER) {
            throw new AccessDeniedException("Chỉ quản lý cửa hàng được xác nhận nhận hàng tại chi nhánh.");
        }
        if (transfer.getToStore().getStoreType() == StoreType.WAREHOUSE
                && role != RoleName.WAREHOUSE_MANAGER && role != RoleName.WAREHOUSE_STAFF) {
            throw new AccessDeniedException("Chỉ nhân sự kho được xác nhận nhận hàng tại kho tổng.");
        }

        if (transfer.getStatus() != StockTransferStatus.IN_TRANSIT) {
            throw new BadRequestException("Chỉ có thể nhận hàng khi phiếu đang ở trạng thái Đang vận chuyển.");
        }

        List<StockTransferItem> items = sortedItems(transfer);
        List<Long> productIds = items.stream().map(i -> i.getProduct().getId()).toList();
        Long toStoreId = transfer.getToStore().getId();

        // Ensure every SKU has a StoreProduct row at destination before acquiring ascending PESSIMISTIC_WRITE locks.
        Set<Long> existingProductIds = new HashSet<>();
        for (StoreProduct sp : storeProducts.findByStoreIdAndProductIdInForUpdate(toStoreId, productIds)) {
            existingProductIds.add(sp.getProduct().getId());
        }
        for (StockTransferItem item : items) {
            if (!existingProductIds.contains(item.getProduct().getId())) {
                StoreProduct created = new StoreProduct();
                created.setStore(transfer.getToStore());
                created.setProduct(item.getProduct());
                created.setQuantity(0);
                created.setReservedQuantity(0);
                created.setMinStock(5);
                created.setStatus(ActiveStatus.ACTIVE);
                storeProducts.saveAndFlush(created);
                existingProductIds.add(item.getProduct().getId());
            }
        }

        Map<Long, StoreProduct> lockedByProduct = storeProducts
                .findByStoreIdAndProductIdInForUpdate(toStoreId, productIds)
                .stream().collect(Collectors.toMap(sp -> sp.getProduct().getId(), Function.identity()));

        LocalDate cutoff = batches.minimumSellableExpiryDate();
        for (StockTransferItem item : items) {
            StoreProduct target = lockedByProduct.get(item.getProduct().getId());
            String note = inNote(transfer);
            List<InventoryMovement> shippedLots = shippedBatchMovements(sourceStoreProductId(transfer, item),
                    transfer.getId());
            if (!shippedLots.isEmpty()) {
                if (!batches.isBatchManaged(target.getId()) && target.getQuantity() > 0) {
                    throw new BadRequestException("Tồn tại nơi nhận cho SKU " + item.getProduct().getSku()
                            + " đang không quản lý theo lô; không thể nhập lô điều chuyển.");
                }
                int running = sellableQuantity(target.getId());
                for (InventoryMovement shipped : shippedLots) {
                    StoreProductBatch sourceBatch = shipped.getBatch();
                    int quantity = -shipped.getQuantityChange();
                    int sellableDelta = sellableDelta(sourceBatch, quantity, cutoff);
                    StoreProductBatch received = batches.addBatch(target.getId(), sourceBatch.getLotNo(),
                            sourceBatch.getExpiryDate(), quantity, BatchCondition.SEALED);
                    int after = target.getQuantity();
                    if ((long) after != (long) running + sellableDelta) {
                        throw new BadRequestException("Không thể nhập lô " + sourceBatch.getLotNo() + " cho SKU "
                                + item.getProduct().getSku() + " theo FEFO.");
                    }
                    if (sellableDelta > 0) {
                        recordMovement(target, received, InventoryMovementType.TRANSFER_IN, sellableDelta, running,
                                after, actor, note);
                    }
                    running = after;
                }
            } else if (batches.isBatchManaged(target.getId())) {
                int before = sellableQuantity(target.getId());
                int after;
                try {
                    after = Math.addExact(before, item.getQuantity());
                } catch (ArithmeticException ex) {
                    throw new BadRequestException("Tồn kho nơi nhận vượt giới hạn cho phép.");
                }
                StoreProductBatch destBatch = batches.addToSellableBatch(target.getId(), item.getQuantity());
                target.setQuantity(after);
                recordMovement(target, destBatch, InventoryMovementType.TRANSFER_IN, item.getQuantity(), before, after,
                        actor, note);
            } else {
                int before = target.getQuantity();
                int after;
                try {
                    after = Math.addExact(before, item.getQuantity());
                } catch (ArithmeticException ex) {
                    throw new BadRequestException("Tồn kho nơi nhận vượt giới hạn cho phép.");
                }
                target.setQuantity(after);
                recordMovement(target, null, InventoryMovementType.TRANSFER_IN, item.getQuantity(), before, after,
                        actor, note);
            }
        }

        transfer.setStatus(StockTransferStatus.RECEIVED);
        transfer.setReceivedBy(actor);
        transfer.setReceivedAt(now());
        transfers.flush();
        return toResponse(transfer);
    }

    @Transactional
    @PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'STORE_MANAGER')")
    public StockTransferResponse cancel(Long transferId, String reason, String actorEmail) {
        List<Long> assignedIds = scope.getAssignedStoreIds();
        User actor = requireActiveManager(actorEmail);
        StockTransfer transfer = lockTransfer(transferId);
        requireEitherSide(assignedIds, transfer);

        if (transfer.getStatus() == StockTransferStatus.RECEIVED || transfer.getStatus() == StockTransferStatus.CANCELLED) {
            throw new BadRequestException("Không thể hủy phiếu điều chuyển đã nhận hàng hoặc đã hủy.");
        }

        if (transfer.getStatus() == StockTransferStatus.IN_TRANSIT) {
            List<StockTransferItem> items = sortedItems(transfer);
            List<Long> productIds = items.stream().map(i -> i.getProduct().getId()).toList();
            Map<Long, StoreProduct> lockedByProduct = storeProducts
                    .findByStoreIdAndProductIdInForUpdate(transfer.getFromStore().getId(), productIds)
                    .stream().collect(Collectors.toMap(sp -> sp.getProduct().getId(), Function.identity()));
            for (StockTransferItem item : items) {
                StoreProduct source = lockedByProduct.get(item.getProduct().getId());
                if (source == null) {
                    throw new IllegalStateException("Missing source StoreProduct for transfer #" + transfer.getId());
                }
                String note = cancelInNote(transfer);
                List<InventoryMovement> shippedLots = shippedBatchMovements(source.getId(), transfer.getId());
                if (!shippedLots.isEmpty()) {
                    int running = sellableQuantity(source.getId());
                    LocalDate cutoff = batches.minimumSellableExpiryDate();
                    for (InventoryMovement shipped : shippedLots) {
                        StoreProductBatch sourceBatch = shipped.getBatch();
                        int quantity = -shipped.getQuantityChange();
                        int sellableDelta = sellableDelta(sourceBatch, quantity, cutoff);
                        StoreProductBatch restored = batches.addBatch(source.getId(), sourceBatch.getLotNo(),
                                sourceBatch.getExpiryDate(), quantity, BatchCondition.SEALED);
                        int after = source.getQuantity();
                        if ((long) after != (long) running + sellableDelta) {
                            throw new BadRequestException("Không thể hoàn lô " + sourceBatch.getLotNo()
                                    + " về nơi xuất theo FEFO.");
                        }
                        if (sellableDelta > 0) {
                            recordMovement(source, restored, InventoryMovementType.TRANSFER_IN, sellableDelta,
                                    running, after, actor, note);
                        }
                        running = after;
                    }
                } else {
                    int before = source.getQuantity();
                    int after;
                    try {
                        after = Math.addExact(before, item.getQuantity());
                    } catch (ArithmeticException ex) {
                        throw new BadRequestException("Tồn kho hoàn trả vượt giới hạn cho phép.");
                    }
                    source.setQuantity(after);
                    recordMovement(source, null, InventoryMovementType.TRANSFER_IN, item.getQuantity(), before, after,
                            actor, note);
                }
            }
        }

        String cleanReason = cleanNote(reason);
        if (cleanReason != null) {
            String combined = transfer.getNote() == null ? "Lý do hủy: " + cleanReason
                    : transfer.getNote() + " | Lý do hủy: " + cleanReason;
            transfer.setNote(combined.length() > 500 ? combined.substring(0, 500) : combined);
        }
        transfer.setStatus(StockTransferStatus.CANCELLED);
        transfer.setCancelledBy(actor);
        transfer.setCancelledAt(now());
        transfers.flush();
        return toResponse(transfer);
    }

    /** Sellable part of a lot: units whose expiry is below the shelf-life cutoff are not credited to stock. */
    private static int sellableDelta(StoreProductBatch batch, int quantity, LocalDate cutoff) {
        return batch.getExpiryDate().isBefore(cutoff) ? 0 : quantity;
    }

    private int sellableQuantity(Long storeProductId) {
        long sellable = batches.sellableTotal(storeProductId);
        if (sellable > Integer.MAX_VALUE) {
            throw new BadRequestException("quantity", "Tồn khả dụng vượt giới hạn cho phép.");
        }
        return (int) sellable;
    }

    private void recordMovement(StoreProduct storeProduct, StoreProductBatch batch, InventoryMovementType type,
                                int change, int before, int after, User staff, String note) {
        InventoryMovement movement = new InventoryMovement();
        movement.setStoreProduct(storeProduct);
        movement.setBatch(batch);
        movement.setType(type);
        movement.setQuantityChange(change);
        movement.setQuantityBefore(before);
        movement.setQuantityAfter(after);
        movement.setStaff(staff);
        movement.setNote(note.length() > 500 ? note.substring(0, 500) : note);
        movements.save(movement);
    }

    private static String outNote(StockTransfer transfer) {
        return TRANSFER_OUT_PREFIX + transfer.getId() + TRANSFER_OUT_TO + transfer.getToStore().getName();
    }

    private static String inNote(StockTransfer transfer) {
        return "Nhập điều chuyển #" + transfer.getId() + " từ " + transfer.getFromStore().getName();
    }

    private static String cancelInNote(StockTransfer transfer) {
        return "Hoàn tồn do hủy điều chuyển #" + transfer.getId();
    }

    private Long sourceStoreProductId(StockTransfer transfer, StockTransferItem item) {
        if (item.getStoreProduct() != null) {
            return item.getStoreProduct().getId();
        }
        return storeProducts.findByStoreIdAndProductId(transfer.getFromStore().getId(), item.getProduct().getId())
                .map(StoreProduct::getId).orElse(null);
    }

    /** {@code TRANSFER_OUT} batch rows written when this transfer was shipped, in allocation order. */
    private List<InventoryMovement> shippedBatchMovements(Long sourceStoreProductId, Long transferId) {
        if (sourceStoreProductId == null || transferId == null) {
            return List.of();
        }
        String prefix = TRANSFER_OUT_PREFIX + transferId + TRANSFER_OUT_TO;
        return movements.findByStoreProductIdOrderByCreatedAtDesc(sourceStoreProductId, Pageable.unpaged())
                .getContent().stream()
                .filter(m -> m.getType() == InventoryMovementType.TRANSFER_OUT && m.getBatch() != null
                        && m.getNote() != null && m.getNote().startsWith(prefix))
                .sorted(Comparator.comparing(InventoryMovement::getId))
                .toList();
    }

    private StockTransfer lockTransfer(Long transferId) {
        if (transferId == null) {
            throw notFound(null);
        }
        return transfers.findByIdForUpdate(transferId).orElseThrow(() -> notFound(transferId));
    }

    private static List<StockTransferItem> sortedItems(StockTransfer transfer) {
        return transfer.getItems().stream()
                .sorted(Comparator.comparing(item -> item.getProduct().getId()))
                .toList();
    }

    private static void requireWarehouseToRetailPairing(Store fromStore, Store toStore) {
        boolean valid = (fromStore.getStoreType() == StoreType.WAREHOUSE && toStore.getStoreType() == StoreType.RETAIL_STORE)
                || (fromStore.getStoreType() == StoreType.RETAIL_STORE && toStore.getStoreType() == StoreType.WAREHOUSE);
        if (!valid) {
            throw new BadRequestException("toStoreId", "Điều chuyển chỉ thực hiện giữa Kho tổng và Chi nhánh bán lẻ.");
        }
    }

    private static void requireEitherSide(List<Long> assignedIds, StockTransfer transfer) {
        if (!assignedIds.contains(transfer.getFromStore().getId())
                && !assignedIds.contains(transfer.getToStore().getId())) {
            throw new AccessDeniedException("Bạn không được phân công xử lý phiếu điều chuyển này.");
        }
    }

    private User requireActiveManager(String email) {
        User user = requireActiveUser(email);
        RoleName role = user.getRole().getName();
        if (role != RoleName.WAREHOUSE_MANAGER && role != RoleName.STORE_MANAGER) {
            throw new AccessDeniedException("Chỉ quản lý kho hoặc quản lý cửa hàng được thực hiện thao tác này.");
        }
        return user;
    }

    private User requireActiveUser(String email) {
        return users.findByEmail(email)
                .filter(u -> u.isActive() && u.getRole().getName() != null && u.getRole().getName().isStaff())
                .orElseThrow(() -> new AccessDeniedException("Tài khoản nhân viên không hợp lệ hoặc đã ngừng hoạt động."));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).withNano(0);
    }

    private static String cleanNote(String note) {
        return StringUtils.hasText(note) ? note.trim() : null;
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException(id == null ? "Không tìm thấy phiếu điều chuyển." : "Không tìm thấy phiếu điều chuyển #" + id);
    }

    private static LowStockAlertResponse toAlertResponse(StoreProduct sp) {
        int qty = sp.getQuantity();
        int min = sp.getMinStock();
        Integer max = sp.getMaxStock();
        int suggested = max != null
                ? Math.max(0, max - qty)
                : Math.max(1, min - qty);
        return new LowStockAlertResponse(
                sp.getId(),
                sp.getStore().getId(),
                sp.getStore().getName(),
                sp.getStore().getStoreType(),
                sp.getProduct().getId(),
                sp.getProduct().getSku(),
                sp.getProduct().getName(),
                qty,
                sp.getReservedQuantity(),
                sp.getAvailableQuantity(),
                min,
                max,
                suggested);
    }

    private StockTransferResponse toResponse(StockTransfer t) {
        return new StockTransferResponse(
                t.getId(),
                t.getFromStore().getId(),
                t.getFromStore().getCode(),
                t.getFromStore().getName(),
                t.getFromStore().getStoreType(),
                t.getToStore().getId(),
                t.getToStore().getCode(),
                t.getToStore().getName(),
                t.getToStore().getStoreType(),
                t.getStatus(),
                t.getApprovedBy() != null,
                t.getNote(),
                t.getCreatedBy().getId(),
                t.getCreatedBy().getFullName(),
                t.getCreatedBy().getEmail(),
                t.getApprovedBy() == null ? null : t.getApprovedBy().getId(),
                t.getApprovedBy() == null ? null : t.getApprovedBy().getFullName(),
                t.getApprovedBy() == null ? null : t.getApprovedBy().getEmail(),
                t.getReceivedBy() == null ? null : t.getReceivedBy().getId(),
                t.getReceivedBy() == null ? null : t.getReceivedBy().getFullName(),
                t.getCancelledBy() == null ? null : t.getCancelledBy().getId(),
                t.getCancelledBy() == null ? null : t.getCancelledBy().getFullName(),
                t.getCreatedAt(),
                t.getApprovedAt(),
                t.getShippedAt(),
                t.getReceivedAt(),
                t.getCancelledAt(),
                t.getItems().stream().map(i -> new StockTransferItemResponse(
                        i.getId(),
                        i.getProduct().getId(),
                        i.getProduct().getSku(),
                        i.getProduct().getName(),
                        i.getStoreProduct() == null ? null : i.getStoreProduct().getId(),
                        i.getQuantity())).toList());
    }
}
