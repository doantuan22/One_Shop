package com.oneshop.service.inventory.batch;

import com.oneshop.config.ShelfLifeProperties;
import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreProductBatch;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.StoreProductBatchRepository;
import com.oneshop.repository.StoreProductRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
@Transactional
public class BatchInventoryServiceImpl implements BatchInventoryService {

    private static final int MAX_LOT_NO_LENGTH = 80;

    private final StoreProductRepository storeProductRepository;
    private final StoreProductBatchRepository batchRepository;
    private final ShelfLifeProperties shelfLifeProperties;
    private final Clock clock;

    public BatchInventoryServiceImpl(StoreProductRepository storeProductRepository,
                                    StoreProductBatchRepository batchRepository,
                                    ShelfLifeProperties shelfLifeProperties, Clock clock) {
        this.storeProductRepository = storeProductRepository;
        this.batchRepository = batchRepository;
        this.shelfLifeProperties = shelfLifeProperties;
        this.clock = clock;
    }

    @Override
    public StoreProductBatch addBatch(Long storeProductId, String lotNo, LocalDate expiryDate, int quantity,
                                      BatchCondition condition) {
        if (quantity <= 0) {
            throw new BadRequestException("quantity", "Số lượng nhập lô phải lớn hơn 0.");
        }
        if (!StringUtils.hasText(lotNo) || lotNo.trim().length() > MAX_LOT_NO_LENGTH) {
            throw new BadRequestException("lotNo", "Mã lô không hợp lệ.");
        }
        if (expiryDate == null) {
            throw new BadRequestException("expiryDate", "Hạn sử dụng của lô là bắt buộc.");
        }
        if (condition == null) {
            throw new BadRequestException("condition", "Tình trạng lô là bắt buộc.");
        }
        String normalizedLot = lotNo.trim();
        StoreProduct storeProduct = storeProductRepository.findByIdForUpdate(storeProductId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Không tìm thấy sản phẩm tại chi nhánh #" + storeProductId));

        StoreProductBatch batch = batchRepository
                .findForUpdateByStoreProductIdAndLotNoAndCondition(storeProductId, normalizedLot, condition)
                .orElse(null);
        var existingLot = batch != null ? List.of(batch)
                : batchRepository.findByStoreProductIdAndLotNoOrderByConditionAscIdAsc(storeProductId, normalizedLot);
        if (existingLot.stream().anyMatch(row -> !expiryDate.equals(row.getExpiryDate()))) {
            throw new BadRequestException("expiryDate", "Hạn sử dụng không khớp với lô đã nhập.");
        }
        if (batch == null) {
            batch = new StoreProductBatch();
            batch.setStoreProduct(storeProduct);
            batch.setLotNo(normalizedLot);
            batch.setExpiryDate(expiryDate);
            batch.setQty(quantity);
            batch.setCondition(condition);
        } else {
            try {
                batch.setQty(Math.addExact(batch.getQty(), quantity));
            } catch (ArithmeticException ex) {
                throw new BadRequestException("quantity", "Số lượng lô vượt giới hạn cho phép.");
            }
        }
        StoreProductBatch saved = batchRepository.save(batch);
        syncQuantity(storeProduct);
        return saved;
    }

    /** Caller holds the stock lock. Use a current locking read, not a potentially older MySQL snapshot. */
    public boolean canPickForReservation(Long storeProductId, int quantity) {
        return !isBatchManaged(storeProductId)
                || available(batchRepository.findSellableForUpdate(storeProductId, minimumSellableExpiryDate())) >= quantity;
    }

    private static long available(List<StoreProductBatch> batches) {
        return batches.stream().filter(batch -> batch.getQty() > 0).mapToLong(StoreProductBatch::getQty).sum();
    }

    @Override
    public List<BatchAllocation> pickFefo(Long storeProductId, int quantity) {
        if (quantity <= 0) {
            throw new BadRequestException("quantity", "Số lượng xuất lô phải lớn hơn 0.");
        }
        List<StoreProductBatch> batches = batchRepository.findSellableForUpdate(storeProductId,
                minimumSellableExpiryDate());
        if (available(batches) < quantity) {
            throw new BadRequestException("quantity", "Không đủ tồn khả dụng theo lô (FEFO).");
        }
        List<BatchAllocation> allocations = new ArrayList<>();
        int remaining = quantity;
        for (StoreProductBatch batch : batches) {
            if (remaining == 0) {
                break;
            }
            if (batch.getQty() <= 0) {
                continue;
            }
            int take = Math.min(remaining, batch.getQty());
            batch.setQty(batch.getQty() - take);
            allocations.add(new BatchAllocation(batch, take));
            remaining -= take;
        }
        return allocations;
    }

    @Override
    public StoreProductBatch addToSellableBatch(Long storeProductId, int quantity) {
        if (quantity <= 0) {
            throw new BadRequestException("quantity", "Số lượng cộng lô phải lớn hơn 0.");
        }
        List<StoreProductBatch> batches = batchRepository.findSellableForUpdate(storeProductId,
                minimumSellableExpiryDate());
        if (batches.isEmpty()) {
            throw new BadRequestException("quantity", "Không có lô SEALED còn hạn sử dụng để cộng tồn.");
        }
        StoreProductBatch batch = batches.getFirst();
        try {
            batch.setQty(Math.addExact(batch.getQty(), quantity));
        } catch (ArithmeticException ex) {
            throw new BadRequestException("quantity", "Số lượng lô vượt giới hạn cho phép.");
        }
        return batch;
    }

    @Override
    @Transactional(readOnly = true)
    public long sellableTotal(Long storeProductId) {
        return batchRepository.sumSellable(storeProductId, minimumSellableExpiryDate());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isBatchManaged(Long storeProductId) {
        return batchRepository.existsByStoreProductId(storeProductId);
    }

    @Override
    public LocalDate minimumSellableExpiryDate() {
        return LocalDate.now(clock).plusDays(shelfLifeProperties.getMinShelfLifeDays());
    }

    @Override
    @Transactional(readOnly = true)
    public List<Long> findQuantityMismatches() {
        return batchRepository.findInconsistentQuantityStoreProductIds(minimumSellableExpiryDate());
    }

    /** Invariant: for a batch-managed StoreProduct, quantity equals the sellable SEALED batch total. */
    private void syncQuantity(StoreProduct lockedStoreProduct) {
        long sellable = batchRepository.sumSellable(lockedStoreProduct.getId(), minimumSellableExpiryDate());
        if (sellable > Integer.MAX_VALUE) {
            throw new BadRequestException("quantity", "Tồn khả dụng vượt giới hạn cho phép.");
        }
        if (sellable < lockedStoreProduct.getReservedQuantity()) {
            throw new BadRequestException("quantity", "Tồn bán được không được thấp hơn số lượng đã giữ chỗ.");
        }
        lockedStoreProduct.setQuantity((int) sellable);
    }
}
