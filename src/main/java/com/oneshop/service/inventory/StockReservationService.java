package com.oneshop.service.inventory;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.StockReservation;
import com.oneshop.entity.StoreProduct;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.StockReservationRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.service.InventoryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.oneshop.entity.StockReservation.Status.*;

/** Order lock first, then stock in ascending id order. Only physical changes go into InventoryMovement. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class StockReservationService {
    private final StockReservationRepository reservations;
    private final StoreProductRepository stocks;
    private final InventoryService inventory;

    public StockReservationService(StockReservationRepository reservations, StoreProductRepository stocks,
                                   InventoryService inventory) {
        this.reservations = reservations;
        this.stocks = stocks;
        this.inventory = inventory;
    }

    public void reserve(Order order, StoreProduct lockedStock, int quantity, LocalDateTime deadline) {
        if (quantity <= 0 || quantity > lockedStock.getAvailableQuantity()) {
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
            if (line.getStatus() == EXPIRED
                    && locked.get(line.getStoreProductId()).getAvailableQuantity() < line.getQuantity()) {
                return Result.UNAVAILABLE;
            }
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
