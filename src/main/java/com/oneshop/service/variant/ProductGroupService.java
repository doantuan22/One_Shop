package com.oneshop.service.variant;

import com.oneshop.dto.request.ProductGroupRequest;
import com.oneshop.dto.request.ProductRequest;
import com.oneshop.dto.response.ProductGroupResponse;
import com.oneshop.dto.response.ProductGroupResponse.*;
import com.oneshop.entity.*;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.*;
import com.oneshop.service.ProductService;
import com.oneshop.service.search.TextSearch;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class ProductGroupService {
    private final ProductGroupRepository groups;
    private final ProductRepository products;
    private final ProductOptionRepository options;
    private final ProductOptionValueRepository values;
    private final ProductVariantValueRepository selections;
    private final CategoryRepository categories;
    private final BrandRepository brands;
    private final ProductService catalog;

    public ProductGroupService(ProductGroupRepository groups, ProductRepository products,
                               ProductOptionRepository options, ProductOptionValueRepository values,
                               ProductVariantValueRepository selections, CategoryRepository categories,
                               BrandRepository brands, ProductService catalog) {
        this.groups = groups;
        this.products = products;
        this.options = options;
        this.values = values;
        this.selections = selections;
        this.categories = categories;
        this.brands = brands;
        this.catalog = catalog;
    }

    public Page<Summary> list(String keyword, Pageable page) {
        var words = TextSearch.words(keyword);
        var index = groups.variantIndex().stream().collect(Collectors.groupingBy(ProductGroupRepository.SearchRow::getGroupId));
        List<Summary> result = new ArrayList<>();
        for (ProductGroup group : groups.orderedGroups()) {
            var rows = index.getOrDefault(group.getId(), List.of());
            if (words.isEmpty() || TextSearch.matchesAll(words, group.getName()) || rows.stream()
                    .anyMatch(row -> TextSearch.matchesAll(words, group.getName(), row.getSku(), row.getName()))) {
                result.add(new Summary(group.getId(), group.getName(), group.getCategory().getName(),
                        group.getBrand().getName(), rows.size()));
            }
        }
        return TextSearch.slice(result, page);
    }

    public Map<Long, Membership> memberships(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return groups.groupedProducts(ids).stream().collect(Collectors.toMap(Product::getId,
                p -> new Membership(p.getGroup().getId(), p.getGroup().getName(), p.getVariantLabel())));
    }

    public ProductGroupResponse detail(Long id) {
        ProductGroup group = groups.findById(id).orElseThrow(() -> missing("dòng sản phẩm", id));
        var byOption = values.findByGroupId(id).stream().collect(Collectors.groupingBy(v -> v.getOption().getId(),
                Collectors.mapping(v -> new Value(v.getId(), v.getLabel(), v.getColorHex(), v.getSortOrder()), Collectors.toList())));
        var dimensions = options.findByGroupIdOrderBySortOrderAscIdAsc(id).stream()
                .map(o -> new Option(o.getId(), o.getName(), o.getDisplayType(), o.getSortOrder(),
                        byOption.getOrDefault(o.getId(), List.of()))).toList();
        var members = products.findByGroupIdOrderByIdAsc(id);
        var ids = members.stream().map(Product::getId).toList();
        var images = catalog.getPrimaryImageUrls(ids);
        var selected = rows(ids).stream().collect(Collectors.groupingBy(r -> r.getProduct().getId(),
                Collectors.mapping(r -> r.getValue().getId(), Collectors.toList())));
        var variants = members.stream().map(p -> new Variant(p.getId(), p.getSku(), p.getName(), p.getVariantLabel(),
                selected.getOrDefault(p.getId(), List.of()), images.get(p.getId()), p.getPrice(), p.getStatus())).toList();
        Long category = group.getCategory().getId(), brand = group.getBrand().getId();
        var candidates = groups.candidates(category, brand).stream()
                .map(p -> new Candidate(p.getId(), p.getSku(), p.getName())).toList();
        return new ProductGroupResponse(id, group.getName(), category, brand, group.getDescription(),
                dimensions, variants, candidates);
    }

    @Transactional
    public Long create(ProductGroupRequest form) {
        return save(new ProductGroup(), form);
    }

    @Transactional
    public void update(Long id, ProductGroupRequest form) {
        ProductGroup group = lock(id);
        boolean propagate = !group.getCategory().getId().equals(form.categoryId())
                || !group.getBrand().getId().equals(form.brandId());
        save(group, form);
        if (propagate) {
            for (Product p : lockMembers(id)) {
                p.setCategory(group.getCategory());
                p.setBrand(group.getBrand());
            }
        }
    }

    private Long save(ProductGroup group, ProductGroupRequest form) {
        String name = text("name", form.name(), 255, "Tên dòng sản phẩm");
        if (form.categoryId() == null) throw new BadRequestException("categoryId", "Vui lòng chọn danh mục.");
        if (form.brandId() == null) throw new BadRequestException("brandId", "Vui lòng chọn thương hiệu.");
        var category = categories.findById(form.categoryId())
                .orElseThrow(() -> new BadRequestException("categoryId", "Danh mục không tồn tại."));
        var brand = brands.findById(form.brandId())
                .orElseThrow(() -> new BadRequestException("brandId", "Thương hiệu không tồn tại."));
        group.setCategory(category);
        group.setBrand(brand);
        group.setName(name);
        group.setDescription(optional(form.description()));
        try {
            return groups.saveAndFlush(group).getId();
        } catch (DataIntegrityViolationException ex) {
            throw duplicate(ex, "UQ_product_groups_name", "name", "Tên dòng sản phẩm đã tồn tại.");
        }
    }

    @Transactional
    public Long saveOption(Long id, Long optionId, ProductGroupRequest.Option form) {
        ProductGroup group = lock(id);
        var dimensions = options.findByGroupIdOrderBySortOrderAscIdAsc(id);
        if (optionId == null && dimensions.size() >= 3) {
            throw new BadRequestException("name", "Mỗi dòng sản phẩm có tối đa 3 phân loại.");
        }
        ProductOption option = optionId == null ? new ProductOption() : option(id, optionId);
        String name = text("name", form.name(), 50, "Tên phân loại");
        if (form.displayType() == null) throw new BadRequestException("displayType", "Vui lòng chọn kiểu hiển thị.");
        var members = lockMembers(id);
        String initial = optionId == null ? optional(form.initialValue()) : null;
        if (optionId == null && (!members.isEmpty() || initial != null)) {
            initial = text("initialValue", initial, 80, "Giá trị ban đầu");
        }
        option.setGroup(group);
        option.setName(name);
        option.setDisplayType(form.displayType());
        option.setSortOrder(Objects.requireNonNullElse(form.sortOrder(), 0));
        try {
            options.saveAndFlush(option);
        } catch (DataIntegrityViolationException ex) {
            throw duplicate(ex, "UQ_product_options_group_name", "name", "Tên phân loại đã tồn tại trong dòng này.");
        }
        if (initial != null) {
            ProductOptionValue value = new ProductOptionValue();
            value.setOption(option);
            value.setLabel(initial);
            values.save(value);
            members.forEach(p -> select(p, value));
        }
        relabel(group, members, null);
        return option.getId();
    }

    @Transactional
    public void removeOption(Long id, Long optionId) {
        ProductGroup group = lock(id);
        ProductOption option = option(id, optionId);
        var members = lockMembers(id);
        if (!members.isEmpty() && options.findByGroupIdOrderBySortOrderAscIdAsc(id).size() == 1) {
            throw new BadRequestException("optionId", "Dòng có biến thể phải giữ ít nhất một phân loại.");
        }
        relabel(group, members, optionId);
        values.deleteAll(values.findByGroupId(id).stream().filter(v -> v.getOption().getId().equals(optionId)).toList());
        values.flush();
        options.delete(option);
    }

    @Transactional
    public Long saveValue(Long id, Long optionId, Long valueId, ProductGroupRequest.Value form) {
        ProductGroup group = lock(id);
        ProductOption option = option(id, optionId);
        ProductOptionValue value = valueId == null ? new ProductOptionValue() : value(optionId, valueId);
        String label = text("label", form.label(), 80, "Giá trị");
        String color = optional(form.colorHex());
        if (color != null && !color.matches("#[0-9a-fA-F]{6}")) {
            throw new BadRequestException("colorHex", "Mã màu phải có dạng #RRGGBB.");
        }
        var members = valueId == null ? List.<Product>of() : lockMembers(id);
        value.setOption(option);
        value.setLabel(label);
        value.setColorHex(color);
        value.setSortOrder(Objects.requireNonNullElse(form.sortOrder(), 0));
        try {
            values.saveAndFlush(value);
        } catch (DataIntegrityViolationException ex) {
            throw duplicate(ex, "UQ_product_option_values_label", "label", "Giá trị đã tồn tại trong phân loại này.");
        }
        relabel(group, members, null);
        return value.getId();
    }

    @Transactional
    public void removeValue(Long id, Long optionId, Long valueId) {
        lock(id);
        option(id, optionId);
        var value = value(optionId, valueId);
        if (selections.existsByValueId(valueId)) {
            throw new BadRequestException("valueId", "Không thể xóa giá trị đang được biến thể sử dụng.");
        }
        values.delete(value);
    }

    @Transactional
    public void attach(Long id, Long productId, ProductGroupRequest.Variant form) {
        var group = lock(id);
        var product = lockProduct(productId);
        if (product.getGroup() != null) throw new BadRequestException("productId", "SKU đã thuộc một dòng sản phẩm.");
        if (!product.getCategory().getId().equals(group.getCategory().getId())
                || !product.getBrand().getId().equals(group.getBrand().getId())) {
            throw new BadRequestException("productId", "SKU phải cùng danh mục và thương hiệu với dòng sản phẩm.");
        }
        assign(group, product, form);
    }

    @Transactional
    public void changeValues(Long id, Long productId, ProductGroupRequest.Variant form) {
        var group = lock(id);
        assign(group, member(id, productId), form);
    }

    private void assign(ProductGroup group, Product product, ProductGroupRequest.Variant form) {
        var combination = combination(group.getId(), product.getId(), form.valueIds());
        String name = uniqueName(group.getId(), product.getId(), form.name());
        if (product.getGroup() != null) clear(List.of(product.getId()));
        product.setName(name);
        join(group, product, combination);
    }

    @Transactional
    public Long createVariant(Long id, ProductGroupRequest.Variant form) {
        var group = lock(id);
        var combination = combination(id, 0, form.valueIds());
        String name = StringUtils.hasText(form.name()) ? form.name() : group.getName() + " " + combination.label(" ");
        if (name.trim().length() > 255) {
            throw new BadRequestException("name", "Tên vượt quá 255 ký tự. Vui lòng nhập tên sản phẩm ngắn hơn.");
        }
        ProductRequest request = new ProductRequest();
        request.setName(uniqueName(id, 0, name));
        request.setSku(text("sku", form.sku(), 50, "Mã SKU"));
        request.setBrandId(group.getBrand().getId());
        request.setCategoryId(group.getCategory().getId());
        request.setPrice(form.price());
        request.setOriginalPrice(form.originalPrice());
        if (form.status() == null) throw new BadRequestException("status", "Vui lòng chọn trạng thái.");
        request.setStatus(form.status());
        Long productId;
        try {
            productId = catalog.createProduct(request).id();
        } catch (DataIntegrityViolationException ex) {
            throw duplicate(ex, "UQ_products_sku", "sku", "Mã SKU đã tồn tại.");
        }
        join(group, lockProduct(productId), combination);
        return productId;
    }

    @Transactional
    public void detach(Long id, Long productId) {
        lock(id);
        Product product = member(id, productId);
        clear(List.of(productId));
        product.leaveGroup();
    }

    @Transactional
    public void dissolve(Long id) {
        ProductGroup group = lock(id);
        var members = lockMembers(id);
        clear(members.stream().map(Product::getId).toList());
        members.forEach(Product::leaveGroup);
        products.flush();
        values.deleteAll(values.findByGroupId(id));
        values.flush();
        options.deleteAll(options.findByGroupIdOrderBySortOrderAscIdAsc(id));
        options.flush();
        groups.delete(group);
    }

    // Both source queries return values in display order; identity is independent of that order.
    private record Combination(List<ProductOptionValue> choices) {
        String key() {
            return choices.stream().sorted(Comparator.comparing(v -> v.getOption().getId()))
                    .map(v -> v.getId().toString()).collect(Collectors.joining("-"));
        }

        String label(String separator) {
            return choices.stream().map(ProductOptionValue::getLabel).collect(Collectors.joining(separator));
        }
    }

    private Combination combination(Long id, long exceptId, List<Long> ids) {
        int count = options.findByGroupIdOrderBySortOrderAscIdAsc(id).size();
        var choices = values.findByGroupId(id).stream().filter(v -> ids != null && ids.contains(v.getId())).toList();
        if (count == 0 || ids == null || ids.size() != count
                || choices.stream().map(v -> v.getOption().getId()).distinct().count() != count) {
            throw new BadRequestException("valueIds", "Vui lòng chọn đúng một giá trị cho mỗi phân loại.");
        }
        var result = new Combination(choices);
        String key = result.key();
        if (products.findByGroupIdOrderByIdAsc(id).stream()
                .anyMatch(p -> p.getId() != exceptId && key.equals(p.getVariantKey()))) {
            throw new BadRequestException("valueIds", "Tổ hợp phân loại này đã có biến thể.");
        }
        return result;
    }

    private void join(ProductGroup group, Product product, Combination combination) {
        product.joinGroup(group, combination.key(), combination.label(" / "));
        try {
            products.flush();
        } catch (DataIntegrityViolationException ex) {
            throw duplicate(ex, "UQ_products_group_variant", "valueIds", "Tổ hợp phân loại này đã có biến thể.");
        }
        combination.choices().forEach(v -> select(product, v));
    }

    private void select(Product product, ProductOptionValue value) {
        ProductVariantValue row = new ProductVariantValue();
        row.setProduct(product);
        row.setOption(value.getOption());
        row.setValue(value);
        selections.save(row);
    }

    private void relabel(ProductGroup group, List<Product> members, Long removing) {
        if (members.isEmpty()) return;
        var all = rows(members.stream().map(Product::getId).toList());
        var remaining = all.stream().filter(r -> !r.getOption().getId().equals(removing))
                .collect(Collectors.groupingBy(r -> r.getProduct().getId(),
                        Collectors.mapping(ProductVariantValue::getValue, Collectors.toList())));
        Set<String> keys = new HashSet<>();
        Map<Product, Combination> updated = new LinkedHashMap<>();
        for (Product product : members) {
            var combination = new Combination(remaining.get(product.getId()));
            if (!keys.add(combination.key())) {
                throw new BadRequestException("optionId", "Xóa phân loại này sẽ tạo biến thể trùng nhau.");
            }
            updated.put(product, combination);
        }
        if (removing != null) {
            selections.deleteAll(all.stream().filter(r -> r.getOption().getId().equals(removing)).toList());
            selections.flush();
        }
        updated.forEach((p, c) -> p.joinGroup(group, c.key(), c.label(" / ")));
    }

    private List<ProductVariantValue> rows(List<Long> ids) {
        return ids.isEmpty() ? List.of() : selections.findByProductIds(ids);
    }

    private void clear(List<Long> ids) {
        selections.deleteAll(rows(ids));
        selections.flush();
    }

    private String uniqueName(Long id, long exceptId, String input) {
        String name = text("name", input, 255, "Tên sản phẩm");
        if (groups.siblingNamed(id, name, exceptId).isPresent()) {
            throw new BadRequestException("name", "Tên sản phẩm đã được dùng trong dòng này.");
        }
        return name;
    }

    private ProductGroup lock(Long id) {
        return groups.findByIdForUpdate(id).orElseThrow(() -> missing("dòng sản phẩm", id));
    }

    private List<Product> lockMembers(Long id) {
        return groups.variantIds(id).stream().map(this::lockProduct).toList();
    }

    private Product lockProduct(Long id) {
        if (id == null) throw new BadRequestException("productId", "Vui lòng chọn SKU.");
        return products.findByIdForUpdate(id).orElseThrow(() -> missing("sản phẩm", id));
    }

    private Product member(Long id, Long productId) {
        Product product = lockProduct(productId);
        if (product.getGroup() == null || !product.getGroup().getId().equals(id)) throw missing("biến thể", productId);
        return product;
    }

    private ProductOption option(Long id, Long optionId) {
        return options.findById(optionId).filter(o -> id.equals(o.getGroup().getId()))
                .orElseThrow(() -> missing("phân loại", optionId));
    }

    private ProductOptionValue value(Long optionId, Long valueId) {
        return values.findById(valueId).filter(v -> optionId.equals(v.getOption().getId()))
                .orElseThrow(() -> missing("giá trị", valueId));
    }

    private static ResourceNotFoundException missing(String type, Long id) {
        return new ResourceNotFoundException("Không tìm thấy " + type + " #" + id);
    }

    private static String optional(String input) {
        return StringUtils.hasText(input) ? input.trim() : null;
    }

    private static String text(String field, String input, int max, String title) {
        String value = optional(input);
        if (value == null || value.length() > max) {
            throw new BadRequestException(field, title + " không được để trống và tối đa " + max + " ký tự.");
        }
        return value;
    }

    private static RuntimeException duplicate(DataIntegrityViolationException ex, String key, String field, String message) {
        return String.valueOf(ex.getMostSpecificCause().getMessage()).contains(key)
                ? new BadRequestException(field, message) : ex;
    }
}
