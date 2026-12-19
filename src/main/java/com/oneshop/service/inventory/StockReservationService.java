package com.oneshop.service.inventory;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.StockReservation;
import com.oneshop.entity.StoreProduct;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.StockReservationRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.inventory.batch.BatchInventoryServiceImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.oneshop.entity.StockReservation.Status.*;

/** Order lock first, then stock in ascending id order. Only physical changes go into InventoryMovement. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class StockReservationService {
    private static final Logger log = LoggerFactory.getLogger(StockReservationService.class);
    private final StockReservationRepository reservations;
    private final StoreProductRepository stocks;
    private final InventoryService inventory;
    private final BatchInventoryServiceImpl batches;

    public StockReservationService(StockReservationRepository reservations, StoreProductRepository stocks,
                                   InventoryService inventory, BatchInventoryServiceImpl batches) {
        this.batches = batches;
        this.reservations = reservations;
        this.stocks = stocks;
        this.inventory = inventory;
    }

    /** The scan is only a hint: serialize with hold writers before reading the current total. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reconcileStock(long stockId) {
        StoreProduct stock = stocks.findByIdForUpdate(stockId).orElse(null);
        if (stock == null) {
            return;
        }
        long active = reservations.sumActiveQuantity(stockId);
        if (active > stock.getQuantity()) {
            log.error("Stock #{} has {} ACTIVE units exceeding physical quantity {}; repair skipped",
                    stockId, active, stock.getQuantity());
        } else if (active != stock.getReservedQuantity()) {
            log.warn("Repairing stock #{} reserved quantity from {} to {}", stockId, stock.getReservedQuantity(), active);
            stock.setReservedQuantity((int) active);
        }
    }

    public void reserve(Order order, StoreProduct lockedStock, int quantity, LocalDateTime deadline) {
        if (quantity <= 0 || quantity > lockedStock.getAvailableQuantity()
                || !batches.canPickForReservation(lockedStock.getId(), lockedStock.getReservedQuantity() + quantity)) {
            throw new BadRequestException("quantity", "Chi nhánh không đủ hàng cho số lượng đã chọn.");
        }
        lockedStock.setReservedQuantity(lockedStock.getReservedQuantity() + quantity);
        reservations.save(new StockReservation(order, lockedStock, quantity, deadline));
    }

    /** All lines share the original deadline, even after a configuration change. */
    public LocalDateTime deadline(Order order, LocalDateTime fallback) {
        var lines = reservations.findByOrderIdOrderByStoreProductId(order.getId());
        return lines.isEmpty() ? fallback : lines.getFirst().getExpiresAt();
    }

    /** False means stock was physically deducted (offline, legacy or already paid). */
    public boolean release(Order order, boolean expired) {
        var lines = reservations.findByOrderIdOrderByStoreProductId(order.getId());
        if (lines.isEmpty() || lines.getFirst().getStatus() == CONSUMED) {
            return false;
        }
        var active = lines.stream().filter(line -> line.getStatus() == ACTIVE).toList();
        if (!active.isEmpty()) {
            var locked = lock(active);
            for (var line : active) {
                unhold(locked.get(line.getStoreProductId()), line);
                line.setStatus(expired ? EXPIRED : RELEASED);
            }
        }
        if (!expired) {
            // A definitive decline after UNKNOWN must not remain eligible for timeout recovery.
            lines.stream().filter(l -> l.getStatus() == EXPIRED).forEach(l -> l.setStatus(RELEASED));
        }
        return true;
    }

    public enum Result { LEGACY, CONSUMED_STOCK, UNAVAILABLE }

    /** Check the whole basket before deducting any line; an expired hold has no priority over other orders. */
    public Result consume(Order order) {
        return consume(order, () -> true);
    }

    public Result consume(Order order, BooleanSupplier beforeDeduction) {
        var lines = reservations.findByOrderIdOrderByStoreProductId(order.getId());
        if (lines.isEmpty()) {
            return Result.LEGACY;
        }
        if (order.getOrderStatus() == OrderStatus.CANCELLED && lines.stream().anyMatch(l -> l.getStatus() != EXPIRED)) {
            return Result.UNAVAILABLE;
        }
        var locked = lock(lines);
        for (var line : lines) {
            if (line.getStatus() != ACTIVE && line.getStatus() != EXPIRED) {
                return Result.UNAVAILABLE;
            }
            var stock = locked.get(line.getStoreProductId());
            // A sweep cannot lower physical quantity below holds. Recheck actual lots before
            // restoring promotions or consuming any line; expired holds must yield to active ones.
            boolean expired = line.getStatus() == EXPIRED;
            if ((expired && stock.getAvailableQuantity() < line.getQuantity())
                    || !batches.canPickForReservation(stock.getId(),
                            line.getQuantity() + (expired ? stock.getReservedQuantity() : 0))) {
                return Result.UNAVAILABLE;
            }
        }
        if (!beforeDeduction.getAsBoolean()) {
            return Result.UNAVAILABLE;
        }
        for (var line : lines) {
            StoreProduct stock = locked.get(line.getStoreProductId());
            if (line.getStatus() == ACTIVE) {
                unhold(stock, line);
            }
            line.setStatus(CONSUMED);
            inventory.deductForOrder(stock, line.getQuantity(), order);
        }
        return Result.CONSUMED_STOCK;
    }

    private Map<Long, StoreProduct> lock(List<StockReservation> lines) {
        return stocks.findAllByIdForUpdate(lines.stream().map(StockReservation::getStoreProductId).toList())
                .stream().collect(Collectors.toMap(StoreProduct::getId, Function.identity()));
    }

    private static void unhold(StoreProduct stock, StockReservation line) {
        if (stock.getReservedQuantity() < line.getQuantity()) {
            throw new IllegalStateException("Reservation mismatch for stock #" + stock.getId());
        }
        stock.setReservedQuantity(stock.getReservedQuantity() - line.getQuantity());
    }
}
