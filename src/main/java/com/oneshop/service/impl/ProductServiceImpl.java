package com.oneshop.service.impl;

import com.oneshop.dto.request.BrandRequest;
import com.oneshop.dto.request.CategoryRequest;
import com.oneshop.dto.request.ProductRequest;
import com.oneshop.dto.request.ProductSearchCriteria;
import com.oneshop.dto.response.AdminProductResponse;
import com.oneshop.dto.response.BrandResponse;
import com.oneshop.dto.response.CategoryResponse;
import com.oneshop.dto.response.ImageUploadResult;
import com.oneshop.dto.response.ProductImageResponse;
import com.oneshop.dto.response.ProductResponse;
import com.oneshop.entity.Brand;
import com.oneshop.entity.Category;
import com.oneshop.entity.Product;
import com.oneshop.entity.ProductImage;
import com.oneshop.entity.ProductStatus;
import com.oneshop.entity.VisibilityStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.mapper.CatalogMapper;
import com.oneshop.mapper.ProductMapper;
import com.oneshop.repository.BrandRepository;
import com.oneshop.repository.CategoryRepository;
import com.oneshop.repository.ProductImageRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.ProductGroupRepository;
import com.oneshop.service.image.ImageTransactionCoordinator;
import com.oneshop.service.ProductService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class ProductServiceImpl implements ProductService {

    private static final Logger log = LoggerFactory.getLogger(ProductServiceImpl.class);

    private static final String PRODUCT_FOLDER = "products";
    private static final String BRAND_FOLDER = "brands";
    private static final String CATEGORY_FOLDER = "categories";

    private final ProductRepository productRepository;
    private final ProductGroupRepository groups;
    private final ProductImageRepository productImageRepository;
    private final CategoryRepository categoryRepository;
    private final BrandRepository brandRepository;
    private final ImageTransactionCoordinator images;
    private final ProductMapper productMapper;
    private final CatalogMapper catalogMapper;

    public ProductServiceImpl(ProductRepository productRepository, ProductImageRepository productImageRepository,
                              CategoryRepository categoryRepository, BrandRepository brandRepository,
                              ImageTransactionCoordinator images, ProductMapper productMapper,
                              CatalogMapper catalogMapper, ProductGroupRepository groups) {
        this.groups = groups;
        this.productRepository = productRepository;
        this.productImageRepository = productImageRepository;
        this.categoryRepository = categoryRepository;
        this.brandRepository = brandRepository;
        this.images = images;
        this.productMapper = productMapper;
        this.catalogMapper = catalogMapper;
    }

    // ------------------------------------------------------------------ Client

    @Override
    public Page<ProductResponse> searchProducts(ProductSearchCriteria criteria, Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        var words = com.oneshop.service.search.TextSearch.words(criteria.keyword());
        Page<Product> page = words.isEmpty()
                ? productRepository.searchVisible(criteria.likePattern(), criteria.categoryId(),
                        criteria.brandId(), pageable)
                : com.oneshop.service.search.TextSearch.slice(
                        productRepository.searchVisible("%", criteria.categoryId(), criteria.brandId(),
                                        Pageable.unpaged(pageable.getSort())).getContent().stream()
                                .filter(p -> com.oneshop.service.search.TextSearch.matchesAll(words, p.getSku(), p.getName()))
                                .toList(), pageable);
        Map<Long, String> primaryImages = getPrimaryImageUrls(page.getContent().stream().map(Product::getId).toList());
        return page.map(product -> productMapper.toResponse(product, primaryImages.get(product.getId())));
    }

    @Override
    public Page<ProductResponse> getActiveProducts(Pageable pageable) {
        return searchProducts(ProductSearchCriteria.none(), pageable);
    }

    @Override
    public ProductResponse getProduct(Long id) {
        Product product = productRepository.findVisibleById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm #" + id));
        return productMapper.toResponse(product, getPrimaryImageUrls(List.of(id)).get(id));
    }

    @Override
    public List<ProductImageResponse> getProductImages(Long productId) {
        return productImageRepository.findByProductIdOrderByPrimaryDescSortOrderAscIdAsc(productId).stream()
                .map(catalogMapper::toResponse)
                .toList();
    }

    @Override
    public Map<Long, String> getPrimaryImageUrls(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return productImageRepository.findByProductIdInAndPrimaryTrue(productIds).stream()
                .collect(Collectors.toMap(image -> image.getProduct().getId(), ProductImage::getImageUrl,
                        (first, second) -> first));
    }

    @Override
    public Map<Long, Long> countVisibleProductsByBrand() {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : productRepository.countVisibleByBrand()) {
            counts.put((Long) row[0], (Long) row[1]);
        }
        return counts;
    }

    @Override
    public List<CategoryResponse> getActiveCategories() {
        return categoryRepository.findByStatusOrderByName(VisibilityStatus.ACTIVE).stream()
                .map(catalogMapper::toResponse).toList();
    }

    @Override
    public List<BrandResponse> getActiveBrands() {
        return brandRepository.findByStatusOrderByName(VisibilityStatus.ACTIVE).stream()
                .map(catalogMapper::toResponse).toList();
    }

    // ------------------------------------------------------------------ Admin: Category

    @Override
    public List<CategoryResponse> getAllCategories() {
        return categoryRepository.findAllByOrderByName().stream().map(catalogMapper::toResponse).toList();
    }

    @Override
    public CategoryResponse getCategory(Long id) {
        return catalogMapper.toResponse(category(id));
    }

    @Override
    @Transactional
    public CategoryResponse createCategory(CategoryRequest request) {
        return createCategory(request, null);
    }

    @Override
    @Transactional
    public CategoryResponse createCategory(CategoryRequest request, MultipartFile file) {
        String name = request.getName().trim();
        if (categoryRepository.existsByName(name)) {
            throw new BadRequestException("name", "Tên danh mục đã tồn tại");
        }
        Category category = new Category();
        apply(category, name, request);

        if (file != null && !file.isEmpty()) {
            ImageUploadResult uploaded = images.upload(file, CATEGORY_FOLDER);
            category.setImageUrl(uploaded.url());
            category.setImagePublicId(uploaded.publicId());
        }
        return catalogMapper.toResponse(categoryRepository.save(category));
    }

    @Override
    @Transactional
    public CategoryResponse updateCategory(Long id, CategoryRequest request) {
        return updateCategory(id, request, null);
    }

    @Override
    @Transactional
    public CategoryResponse updateCategory(Long id, CategoryRequest request, MultipartFile file) {
        Category category = categoryForUpdate(id);
        String name = request.getName().trim();
        if (categoryRepository.existsByNameAndIdNot(name, id)) {
            throw new BadRequestException("name", "Tên danh mục đã tồn tại");
        }
        apply(category, name, request);

        if (file != null && !file.isEmpty()) {
            String previousPublicId = category.getImagePublicId();
            ImageUploadResult uploaded = images.upload(file, CATEGORY_FOLDER);
            category.setImageUrl(uploaded.url());
            category.setImagePublicId(uploaded.publicId());
            categoryRepository.saveAndFlush(category);
            images.deleteAfterCommit(previousPublicId);
        }
        return catalogMapper.toResponse(category);
    }

    @Override
    @Transactional
    public CategoryResponse uploadCategoryImage(Long id, MultipartFile file) {
        Category category = categoryForUpdate(id);
        String previousPublicId = category.getImagePublicId();

        ImageUploadResult uploaded = images.upload(file, CATEGORY_FOLDER);
        category.setImageUrl(uploaded.url());
        category.setImagePublicId(uploaded.publicId());
        categoryRepository.saveAndFlush(category);
        images.deleteAfterCommit(previousPublicId);
        return catalogMapper.toResponse(category);
    }

    @Override
    @Transactional
    public CategoryResponse removeCategoryImage(Long id) {
        Category category = categoryForUpdate(id);
        String publicId = category.getImagePublicId();
        category.setImageUrl(null);
        category.setImagePublicId(null);
        categoryRepository.saveAndFlush(category);
        images.deleteAfterCommit(publicId);
        return catalogMapper.toResponse(category);
    }

    private static void apply(Category category, String name, CategoryRequest request) {
        category.setName(name);
        category.setDescription(trimToNull(request.getDescription()));
        category.setStatus(request.getStatus());
    }

    // ------------------------------------------------------------------ Admin: Brand

    @Override
    public List<BrandResponse> getAllBrands() {
        return brandRepository.findAllByOrderByName().stream().map(catalogMapper::toResponse).toList();
    }

    @Override
    public BrandResponse getBrand(Long id) {
        return catalogMapper.toResponse(brand(id));
    }

    @Override
    @Transactional
    public BrandResponse createBrand(BrandRequest request) {
        String name = request.getName().trim();
        if (brandRepository.existsByName(name)) {
            throw new BadRequestException("name", "Tên thương hiệu đã tồn tại");
        }
        Brand brand = new Brand();
        apply(brand, name, request);
        return catalogMapper.toResponse(brandRepository.save(brand));
    }

    @Override
    @Transactional
    public BrandResponse updateBrand(Long id, BrandRequest request) {
        Brand brand = brandForUpdate(id);
        String name = request.getName().trim();
        if (brandRepository.existsByNameAndIdNot(name, id)) {
            throw new BadRequestException("name", "Tên thương hiệu đã tồn tại");
        }
        apply(brand, name, request);
        return catalogMapper.toResponse(brand);
    }

    private static void apply(Brand brand, String name, BrandRequest request) {
        brand.setName(name);
        brand.setDescription(trimToNull(request.getDescription()));
        brand.setStatus(request.getStatus());
    }

    @Override
    @Transactional
    public BrandResponse uploadBrandLogo(Long id, MultipartFile file) {
        Brand brand = brandForUpdate(id);
        String previousPublicId = brand.getLogoPublicId();

        ImageUploadResult uploaded = images.upload(file, BRAND_FOLDER);
        brand.setLogoUrl(uploaded.url());
        brand.setLogoPublicId(uploaded.publicId());
        brandRepository.saveAndFlush(brand);
        images.deleteAfterCommit(previousPublicId);
        return catalogMapper.toResponse(brand);
    }

    @Override
    @Transactional
    public BrandResponse removeBrandLogo(Long id) {
        Brand brand = brandForUpdate(id);
        String publicId = brand.getLogoPublicId();
        brand.setLogoUrl(null);
        brand.setLogoPublicId(null);
        brandRepository.saveAndFlush(brand);
        images.deleteAfterCommit(publicId);
        return catalogMapper.toResponse(brand);
    }

    // ------------------------------------------------------------------ Admin: Product

    @Override
    public Page<AdminProductResponse> searchAllProducts(String keyword, Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        var words = com.oneshop.service.search.TextSearch.words(keyword);
        if (words.isEmpty()) {
            return productRepository.searchAll(ProductSearchCriteria.ofKeyword(keyword).likePattern(), pageable)
                    .map(catalogMapper::toAdminResponse);
        }
        var matched = productRepository.searchAll("%", Pageable.unpaged(pageable.getSort())).getContent().stream()
                .filter(p -> com.oneshop.service.search.TextSearch.matchesAll(words, p.getSku(), p.getName()))
                .toList();
        return com.oneshop.service.search.TextSearch.slice(matched, pageable).map(catalogMapper::toAdminResponse);
    }

    @Override
    public Page<AdminProductResponse> searchAllProducts(String keyword, Long categoryId, Long brandId,
                                                        ProductStatus status, Pageable pageable) {
        com.oneshop.service.query.Paging.validate(pageable);
        var words = com.oneshop.service.search.TextSearch.words(keyword);
        if (words.isEmpty()) {
            return productRepository.searchAdminProducts(ProductSearchCriteria.ofKeyword(keyword).likePattern(),
                            categoryId, brandId, status, pageable)
                    .map(catalogMapper::toAdminResponse);
        }
        var matched = productRepository.searchAdminProducts("%", categoryId, brandId, status,
                        Pageable.unpaged(pageable.getSort())).getContent().stream()
                .filter(p -> com.oneshop.service.search.TextSearch.matchesAll(words, p.getSku(), p.getName()))
                .toList();
        return com.oneshop.service.search.TextSearch.slice(matched, pageable).map(catalogMapper::toAdminResponse);
    }

    @Override
    public List<AdminProductResponse> getAssignableProducts() {
        return productRepository.findByStatusNotOrderByName(ProductStatus.INACTIVE).stream()
                .map(catalogMapper::toAdminResponse).toList();
    }

    @Override
    public AdminProductResponse getProductForAdmin(Long id) {
        return catalogMapper.toAdminResponse(product(id));
    }

    @Override
    @Transactional
    public AdminProductResponse createProduct(ProductRequest request) {
        String sku = normalizeSku(request.getSku());
        if (productRepository.existsBySku(sku)) {
            throw new BadRequestException("sku", "Mã SKU đã tồn tại");
        }
        Product product = new Product();
        apply(product, sku, request);
        return catalogMapper.toAdminResponse(productRepository.save(product));
    }

    @Override
    @Transactional
    public AdminProductResponse updateProduct(Long id, ProductRequest request) {
        Long groupId = groups.membership(id).orElse(null);
        if (groupId != null) {
            groups.findByIdForUpdate(groupId).orElseThrow(() ->
                    new BadRequestException("name", "Dòng sản phẩm đã thay đổi. Vui lòng tải lại trang."));
        }
        Product product = productForUpdate(id);
        if (!java.util.Objects.equals(groupId, product.getGroup() == null ? null : product.getGroup().getId())) {
            throw new BadRequestException("name", "Dòng sản phẩm đã thay đổi. Vui lòng tải lại trang.");
        }
        if (groupId != null) {
            if (!product.getCategory().getId().equals(request.getCategoryId())) {
                throw new BadRequestException("categoryId", "Vui lòng đổi danh mục trên dòng sản phẩm.");
            }
            if (!product.getBrand().getId().equals(request.getBrandId())) {
                throw new BadRequestException("brandId", "Vui lòng đổi thương hiệu trên dòng sản phẩm.");
            }
            if (groups.siblingNamed(groupId, request.getName().trim(), id).isPresent()) {
                throw new BadRequestException("name", "Tên sản phẩm đã được dùng trong dòng này.");
            }
        }
        String sku = normalizeSku(request.getSku());
        if (productRepository.existsBySkuAndIdNot(sku, id)) {
            throw new BadRequestException("sku", "Mã SKU đã tồn tại");
        }
        apply(product, sku, request);
        return catalogMapper.toAdminResponse(product);
    }

    private void apply(Product product, String sku, ProductRequest request) {
        var price = request.getPrice();
        var original = request.getOriginalPrice();
        if (price == null || price.signum() < 0 || price.stripTrailingZeros().scale() > 2
                || price.compareTo(new java.math.BigDecimal("9999999999999999.99")) > 0) {
            throw new BadRequestException("price", "Giá bán online không hợp lệ.");
        }
        if (request.getStatus() == com.oneshop.entity.ProductStatus.ACTIVE && price.signum() == 0) {
            throw new BadRequestException("price", "Giá bán online phải lớn hơn 0 khi sản phẩm đang bán.");
        }
        if (original != null && (original.compareTo(price) < 0 || original.stripTrailingZeros().scale() > 2
                || original.compareTo(new java.math.BigDecimal("9999999999999999.99")) > 0)) {
            throw new BadRequestException("originalPrice", "Giá gốc phải hợp lệ và không thấp hơn giá bán online.");
        }
        product.setSku(sku);
        product.setName(request.getName().trim());
        product.setDescription(trimToNull(request.getDescription()));
        product.setStatus(request.getStatus());
        product.setPrice(price);
        product.setOriginalPrice(original);
        product.setCategory(categoryRepository.findById(request.getCategoryId())
                .orElseThrow(() -> new BadRequestException("categoryId", "Danh mục không tồn tại")));
        product.setBrand(brandRepository.findById(request.getBrandId())
                .orElseThrow(() -> new BadRequestException("brandId", "Thương hiệu không tồn tại")));
    }

    /** SKU codes are compared as typed by MySQL (case-insensitive collation); only surrounding blanks go. */
    private static String normalizeSku(String sku) {
        return sku.trim();
    }

    // ------------------------------------------------------------------ Admin: Product images

    @Override
    @Transactional
    public ProductImageResponse addProductImage(Long productId, MultipartFile file) {
        Product product = productForUpdate(productId);
        List<ProductImage> existing = productImageRepository.findByProductIdOrderBySortOrderAsc(productId);

        ImageUploadResult uploaded = images.upload(file, PRODUCT_FOLDER);
            ProductImage image = new ProductImage();
            image.setProduct(product);
            image.setImageUrl(uploaded.url());
            image.setPublicId(uploaded.publicId());
            image.setPrimary(existing.stream().noneMatch(ProductImage::isPrimary));
            image.setSortOrder(existing.stream().mapToInt(ProductImage::getSortOrder).max().orElse(-1) + 1);
            return catalogMapper.toResponse(productImageRepository.saveAndFlush(image));
    }

    @Override
    @Transactional
    public void setPrimaryProductImage(Long productId, Long imageId) {
        productForUpdate(productId); // every image mutator serializes on this Product, even across app instances
        ProductImage chosen = image(productId, imageId);
        productImageRepository.findByProductIdOrderBySortOrderAsc(productId)
                .forEach(image -> image.setPrimary(false));
        // MySQL's conditional unique index is immediate: remove the old key before inserting the new one.
        productImageRepository.flush();
        chosen.setPrimary(true);
        productImageRepository.flush();
    }

    @Override
    @Transactional
    public void deleteProductImage(Long productId, Long imageId) {
        productForUpdate(productId);
        ProductImage image = image(productId, imageId);
        String publicId = image.getPublicId();
        boolean wasPrimary = image.isPrimary();

        productImageRepository.delete(image);
        productImageRepository.flush();
        if (wasPrimary) {
            productImageRepository.findByProductIdOrderBySortOrderAsc(productId).stream().findFirst()
                    .ifPresent(next -> next.setPrimary(true));
        }
        images.deleteAfterCommit(publicId);
    }

    // ------------------------------------------------------------------ helpers

    private Category category(Long id) {
        return categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy danh mục #" + id));
    }

    private Category categoryForUpdate(Long id) {
        return categoryRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy danh mục #" + id));
    }

    private Brand brandForUpdate(Long id) {
        return brandRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thương hiệu #" + id));
    }

    private Brand brand(Long id) {
        return brandRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thương hiệu #" + id));
    }

    private Product product(Long id) {
        return productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm #" + id));
    }

    private Product productForUpdate(Long id) {
        return productRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm #" + id));
    }

    private ProductImage image(Long productId, Long imageId) {
        return productImageRepository.findByIdAndProductId(imageId, productId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy ảnh #" + imageId));
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
