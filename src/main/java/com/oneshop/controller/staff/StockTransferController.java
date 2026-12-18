package com.oneshop.controller.staff;

import com.oneshop.dto.request.StockThresholdRequest;
import com.oneshop.dto.request.StockTransferCreateRequest;
import com.oneshop.dto.request.StockTransferItemRequest;
import com.oneshop.dto.response.LowStockAlertResponse;
import com.oneshop.dto.response.StockTransferResponse;
import com.oneshop.dto.response.StoreResponse;
import com.oneshop.entity.StockTransferStatus;
import com.oneshop.entity.StoreType;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.transfer.StockTransferService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Internal stock transfer and replenishment alert screens under {@code /warehouse/transfers} and
 * {@code /store/transfers}. Role partitions and four-eyes rules are enforced by both {@code SecurityConfig} and
 * {@link StockTransferService}.
 */
@Controller
public class StockTransferController {

    private static final String TRANSFERS = "/{area:warehouse|store}/transfers";
    private static final String TRANSFER = TRANSFERS + "/{id:\\d+}";

    private final StockTransferService transferService;

    public StockTransferController(StockTransferService transferService) {
        this.transferService = transferService;
    }

    @GetMapping({TRANSFERS, TRANSFERS + "/"})
    public String list(@RequestParam(required = false) StockTransferStatus status,
                       @RequestParam(defaultValue = "0") int page,
                       @RequestParam(defaultValue = "0") int productPage,
                       @RequestParam(defaultValue = "0") int stockPage,
                       @RequestAttribute(value = "assignedStores", required = false) List<StoreResponse> assignedStores,
                       Authentication authentication, HttpServletRequest request, Model model) {
        String base = transferBase(request);
        boolean warehouseArea = "/warehouse/transfers".equals(base);
        boolean warehouseManager = hasRole(authentication, "ROLE_WAREHOUSE_MANAGER");
        boolean storeManager = hasRole(authentication, "ROLE_STORE_MANAGER");
        boolean manager = warehouseManager || storeManager;

        model.addAttribute("transferBase", base);
        model.addAttribute("warehouseArea", warehouseArea);
        model.addAttribute("isManager", manager);
        model.addAttribute("isWarehouseManager", warehouseManager);
        model.addAttribute("isStoreManager", storeManager);
        model.addAttribute("selectedStatus", status);
        model.addAttribute("statuses", StockTransferStatus.values());
        model.addAttribute("transfers", transferService.listTransfers(status, page));
        model.addAttribute("assignedStores", assignedStores == null ? List.of() : assignedStores);

        if (manager) {
            Page<StockTransferService.ProductOption> productPageData = Objects.requireNonNullElse(
                    transferService.listProductOptions(productPage), Page.empty());
            Page<LowStockAlertResponse> stockPageData = Objects.requireNonNullElse(
                    transferService.listOwnStoreProducts(stockPage), Page.empty());
            model.addAttribute("alerts", transferService.getLowStockAlerts());
            model.addAttribute("branchAlerts", warehouseManager
                    ? transferService.getBranchLowStockAlertsForWarehouse() : List.of());
            model.addAttribute("counterpartStores", transferService.listCounterpartStores(
                    warehouseArea ? StoreType.RETAIL_STORE : StoreType.WAREHOUSE));
            model.addAttribute("productPage", productPageData);
            model.addAttribute("products", productPageData.getContent());
            model.addAttribute("ownStockPage", stockPageData);
            model.addAttribute("ownStocks", stockPageData.getContent());
        } else {
            model.addAttribute("alerts", List.of());
            model.addAttribute("branchAlerts", List.of());
            model.addAttribute("counterpartStores", List.of());
            model.addAttribute("productPage", Page.empty());
            model.addAttribute("products", List.of());
            model.addAttribute("ownStockPage", Page.empty());
            model.addAttribute("ownStocks", List.of());
        }
        return "staff/transfers/index";
    }

    @GetMapping(TRANSFER)
    public String detail(@PathVariable Long id,
                         @RequestAttribute(value = "assignedStores", required = false) List<StoreResponse> assignedStores,
                         Authentication authentication, HttpServletRequest request, Model model) {
        String base = transferBase(request);
        StockTransferResponse transfer = transferService.getTransfer(id);
        Set<Long> assignedIds = assignedStores == null ? Set.of()
                : assignedStores.stream().map(StoreResponse::id).collect(java.util.stream.Collectors.toSet());
        boolean warehouseManager = hasRole(authentication, "ROLE_WAREHOUSE_MANAGER");
        boolean storeManager = hasRole(authentication, "ROLE_STORE_MANAGER");
        boolean manager = warehouseManager || storeManager;
        String email = authentication == null ? "" : authentication.getName();
        boolean fromAssigned = assignedIds.contains(transfer.fromStoreId());
        boolean toAssigned = assignedIds.contains(transfer.toStoreId());

        model.addAttribute("transferBase", base);
        model.addAttribute("transfer", transfer);
        model.addAttribute("isWarehouseManager", warehouseManager);
        model.addAttribute("canApprove", warehouseManager && transfer.status() == StockTransferStatus.DRAFT
                && !transfer.approved() && !email.equalsIgnoreCase(transfer.createdByEmail()));
        model.addAttribute("canShip", fromAssigned && transfer.status() == StockTransferStatus.DRAFT
                && transfer.approved() && (warehouseManager || storeManager || hasRole(authentication, "ROLE_WAREHOUSE_STAFF")));
        boolean canReceive = toAssigned && transfer.status() == StockTransferStatus.IN_TRANSIT
                && (transfer.toStoreType() == StoreType.RETAIL_STORE
                ? storeManager
                : (warehouseManager || hasRole(authentication, "ROLE_WAREHOUSE_STAFF")));
        model.addAttribute("canReceive", canReceive);
        model.addAttribute("canCancel", manager && (transfer.status() == StockTransferStatus.DRAFT
                || transfer.status() == StockTransferStatus.IN_TRANSIT));
        return "staff/transfers/detail";
    }

    @PostMapping({TRANSFERS, TRANSFERS + "/"})
    public String create(@RequestParam Long fromStoreId,
                         @RequestParam Long toStoreId,
                         @RequestParam(required = false) String note,
                         @RequestParam(name = "productId") List<Long> productIds,
                         @RequestParam(name = "quantity") List<Integer> quantities,
                         Principal principal, HttpServletRequest request) {
        String base = transferBase(request);
        if (productIds == null || quantities == null || productIds.isEmpty() || productIds.size() != quantities.size()) {
            throw new BadRequestException("items", "Danh sách sản phẩm điều chuyển không hợp lệ.");
        }
        List<StockTransferItemRequest> items = new ArrayList<>();
        for (int i = 0; i < productIds.size(); i++) {
            Long pid = productIds.get(i);
            Integer qty = quantities.get(i);
            if (pid == null || qty == null || qty < 1) {
                throw new BadRequestException("items", "Mỗi dòng sản phẩm cần chọn SKU và số lượng >= 1.");
            }
            items.add(new StockTransferItemRequest(pid, qty));
        }
        var created = transferService.create(new StockTransferCreateRequest(fromStoreId, toStoreId, note, items),
                principal.getName());
        return "redirect:" + base + "/" + created.id() + "?result=created";
    }

    @PostMapping("/warehouse/transfers/{id:\\d+}/approve")
    public String approve(@PathVariable Long id, Principal principal) {
        transferService.approve(id, principal.getName());
        return "redirect:/warehouse/transfers/" + id + "?result=approved";
    }

    @PostMapping(TRANSFER + "/ship")
    public String ship(@PathVariable Long id, Principal principal, HttpServletRequest request) {
        transferService.ship(id, principal.getName());
        return "redirect:" + transferBase(request) + "/" + id + "?result=shipped";
    }

    @PostMapping(TRANSFER + "/receive")
    public String receive(@PathVariable Long id, Principal principal, HttpServletRequest request) {
        transferService.receive(id, principal.getName());
        return "redirect:" + transferBase(request) + "/" + id + "?result=received";
    }

    @PostMapping(TRANSFER + "/cancel")
    public String cancel(@PathVariable Long id, @RequestParam(required = false) String reason,
                         Principal principal, HttpServletRequest request) {
        transferService.cancel(id, reason, principal.getName());
        return "redirect:" + transferBase(request) + "/" + id + "?result=cancelled";
    }

    @PostMapping(TRANSFERS + "/thresholds")
    public String updateThresholds(@RequestParam Long storeProductId,
                                   @RequestParam int minStock,
                                   @RequestParam(required = false) Integer maxStock,
                                   HttpServletRequest request) {
        transferService.updateThresholds(new StockThresholdRequest(storeProductId, minStock, maxStock));
        return "redirect:" + transferBase(request) + "?result=thresholds";
    }

    private static String transferBase(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/warehouse") ? "/warehouse/transfers" : "/store/transfers";
    }

    private static boolean hasRole(Authentication auth, String authority) {
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ModelAndView denied(AccessDeniedException ex) {
        return error(HttpStatus.FORBIDDEN, ex.getMessage());
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ModelAndView validation(ConstraintViolationException ex) {
        return error(HttpStatus.BAD_REQUEST, "Dữ liệu nhập không hợp lệ.");
    }

    @ExceptionHandler(DataAccessException.class)
    public ModelAndView database(DataAccessException ex) {
        return error(HttpStatus.CONFLICT, "Phiếu điều chuyển hoặc tồn kho vừa thay đổi. Vui lòng tải lại trang và thử lại.");
    }

    private static ModelAndView error(HttpStatus status, String message) {
        var view = new ModelAndView("error-message");
        view.setStatus(status);
        view.addObject("status", status.value());
        view.addObject("error", status.getReasonPhrase());
        view.addObject("message", message);
        return view;
    }
}
