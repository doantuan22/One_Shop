package com.oneshop.service.impl;

import com.oneshop.dto.request.StoreRequest;
import com.oneshop.dto.response.StoreResponse;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreType;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.mapper.StoreMapper;
import com.oneshop.repository.StaffStoreAssignmentRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.StoreService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class StoreServiceImpl implements StoreService {

    private final StoreRepository storeRepository;
    private final StaffStoreAssignmentRepository assignmentRepository;
    private final StoreMapper storeMapper;

    public StoreServiceImpl(StoreRepository storeRepository, StaffStoreAssignmentRepository assignmentRepository,
                            StoreMapper storeMapper) {
        this.storeRepository = storeRepository;
        this.assignmentRepository = assignmentRepository;
        this.storeMapper = storeMapper;
    }

    @Override
    public List<StoreResponse> getActiveStores() {
        return storeRepository.findByStatusAndStoreTypeOrderByProvinceCityAscAreaAscNameAsc(
                        ActiveStatus.ACTIVE, StoreType.RETAIL_STORE).stream()
                .map(storeMapper::toResponse)
                .toList();
    }

    @Override
    public StoreResponse getStore(Long id) {
        return storeMapper.toResponse(store(id));
    }

    // ------------------------------------------------------------------ Client

    @Override
    public List<StoreResponse> findStores(String provinceCity, String area) {
        // Customer Store Finder shows retail branches only, never central warehouses.
        return storeRepository.findByStoreTypeOrderByProvinceCityAscAreaAscNameAsc(StoreType.RETAIL_STORE).stream()
                .filter(store -> matches(provinceCity, store.getProvinceCity()))
                .filter(store -> matches(area, store.getArea()))
                .map(storeMapper::toResponse)
                .toList();
    }

    @Override
    public List<String> getProvinceCities() {
        return storeRepository.findByStoreTypeOrderByProvinceCityAscAreaAscNameAsc(StoreType.RETAIL_STORE).stream()
                .map(Store::getProvinceCity).distinct().toList();
    }

    @Override
    public List<String> getAreas(String provinceCity) {
        return storeRepository.findByStoreTypeOrderByProvinceCityAscAreaAscNameAsc(StoreType.RETAIL_STORE).stream()
                .filter(store -> matches(provinceCity, store.getProvinceCity()))
                .map(Store::getArea).distinct().toList();
    }

    private static boolean matches(String filter, String value) {
        return !StringUtils.hasText(filter) || filter.trim().equalsIgnoreCase(value);
    }

    @Override
    public Optional<StoreResponse> findSelectableStore(Long storeId) {
        if (storeId == null) {
            return Optional.empty();
        }
        return storeRepository.findByIdAndStatusAndStoreType(storeId, ActiveStatus.ACTIVE, StoreType.RETAIL_STORE)
                .map(storeMapper::toResponse);
    }

    @Override
    public StoreResponse requireSelectableStore(Long storeId) {
        return findSelectableStore(storeId)
                .orElseThrow(() -> new BadRequestException("storeId", "Chi nhánh không tồn tại hoặc đã ngừng hoạt động"));
    }

    // ------------------------------------------------------------------ Admin

    @Override
    public List<StoreResponse> getAllStores() {
        return storeRepository.findAllByOrderByProvinceCityAscAreaAscNameAsc().stream()
                .map(storeMapper::toResponse)
                .toList();
    }

    @Override
    public org.springframework.data.domain.Page<StoreResponse> searchStores(String q, String area,
                                                                            ActiveStatus status, int page) {
        var words = com.oneshop.service.search.TextSearch.words(q);
        var areaText = area == null ? "" : area.trim();
        var pageable = com.oneshop.service.query.Paging.page(page, 20);
        if (!words.isEmpty()) {
            var matched = storeRepository
                    .searchAdmin("", areaText, status, org.springframework.data.domain.Pageable.unpaged())
                    .getContent().stream()
                    .filter(s -> com.oneshop.service.search.TextSearch.matchesAll(words, s.getCode(), s.getName(), s.getAddress(), s.getArea(),
                            s.getProvinceCity()))
                    .toList();
            return com.oneshop.service.search.TextSearch.slice(matched, pageable)
                    .map(storeMapper::toResponse);
        }
        var like = containsLike(q);
        return storeRepository
                .searchAdmin(like, areaText, status, pageable)
                .map(storeMapper::toResponse);
    }

    /** lower-case contains pattern with ! as the escape character (same rule as the other admin searches). */
    private static String containsLike(String q) {
        var text = q == null ? "" : q.trim().toLowerCase();
        if (text.isEmpty()) {
            return "";
        }
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    @Override
    @Transactional
    public StoreResponse createStore(StoreRequest request) {
        String code = request.getCode().trim();
        if (storeRepository.existsByCode(code)) {
            throw new BadRequestException("code", "Mã chi nhánh đã tồn tại");
        }
        Store store = new Store();
        apply(store, code, request);
        return storeMapper.toResponse(storeRepository.save(store));
    }

    @Override
    @Transactional
    public StoreResponse updateStore(Long id, StoreRequest request) {
        Store store = store(id);
        String code = request.getCode().trim();
        if (storeRepository.existsByCodeAndIdNot(code, id)) {
            throw new BadRequestException("code", "Mã chi nhánh đã tồn tại");
        }
        apply(store, code, request);
        return storeMapper.toResponse(store);
    }

    private static void apply(Store store, String code, StoreRequest request) {
        store.setCode(code);
        store.setName(request.getName().trim());
        store.setAddress(request.getAddress().trim());
        store.setProvinceCity(request.getProvinceCity().trim());
        store.setArea(request.getArea().trim());
        store.setPhone(StringUtils.hasText(request.getPhone()) ? request.getPhone().trim() : null);
        store.setOpeningHours(StringUtils.hasText(request.getOpeningHours()) ? request.getOpeningHours().trim() : null);
        StoreType storeType = request.getStoreType() == null ? StoreType.RETAIL_STORE : request.getStoreType();
        store.setStoreType(storeType);
        store.setShippingRegion(StringUtils.hasText(request.getShippingRegion()) ? request.getShippingRegion().trim() : null);
        if (storeType == StoreType.WAREHOUSE) {
            // Central warehouses only ship online delivery orders and never accept walk-in pickup.
            store.setDeliveryEnabled(true);
            store.setPickupEnabled(false);
        } else {
            store.setDeliveryEnabled(request.isDeliveryEnabled());
            store.setPickupEnabled(request.isPickupEnabled());
        }
        store.setStatus(request.getStatus());
    }

    private Store store(Long id) {
        return storeRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy chi nhánh #" + id));
    }

    // ------------------------------------------------------------------ Staff Store scope

    @Override
    public List<StoreResponse> getAssignedStores(String staffEmail) {
        if (staffEmail == null) {
            return List.of();
        }
        return assignmentRepository.findActiveStoresByStaffEmail(staffEmail).stream()
                .map(storeMapper::toResponse)
                .toList();
    }

    @Override
    public StoreResponse requireAssignedStore(String staffEmail, Long storeId) {
        // Same answer whether the Store does not exist or belongs to someone else: nothing leaks about other Stores.
        return getAssignedStores(staffEmail).stream()
                .filter(store -> store.id().equals(storeId))
                .findFirst()
                .orElseThrow(() -> new AccessDeniedException("Bạn không được phân công tại chi nhánh này"));
    }
}
