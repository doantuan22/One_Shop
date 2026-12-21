# Dòng sản phẩm và phân loại (dung tích / màu sắc / loại)

## Mô hình

- `products` là **một SKU bán được**: giá, trạng thái, ảnh, tồn kho, lô, giỏ hàng, đơn hàng, trả hàng và đánh giá đều trỏ vào đây. `name` là tên đầy đủ của SKU, gồm cả phân loại (đơn hàng chụp lại tên này).
- `product_groups` (dòng sản phẩm) gom các SKU chỉ khác nhau ở phân loại. Dòng giữ tên, danh mục, thương hiệu và mô tả chung; không có giá, tồn kho hay trạng thái riêng.
- `product_options` (tối đa 3, ví dụ "Dung tích"), `product_option_values` ("50ml", mã màu tùy chọn), `product_variant_values` (mỗi SKU có đúng một giá trị cho mỗi phân loại).
- `products.group_id`, `variant_key`, `variant_label` luôn cùng có hoặc cùng NULL. `variant_key` = id giá trị theo thứ tự id phân loại, nối bằng `-`, duy nhất trong dòng. `variant_label` = nhãn hiển thị, ví dụ `Rosy Lips / 4.8g`.
- SKU không thuộc dòng nào hoạt động như trước.

## Quy tắc

- Danh mục và thương hiệu của SKU trong dòng chỉ đổi ở dòng; thay đổi lan xuống mọi SKU.
- Hai SKU trong một dòng không được trùng tổ hợp phân loại hoặc trùng tên.
- Tách SKU hay giải thể dòng không xóa sản phẩm.
- Mọi thao tác ghi khóa dòng trước, rồi khóa SKU (`ProductGroupService`, `ProductServiceImpl.updateProduct`).

## Hiển thị cho khách

- Danh mục, danh mục theo cửa hàng và trang chủ: một thẻ cho mỗi dòng, gom trước khi phân trang (`ProductCatalogReader`). SKU đại diện: còn hàng, rồi giá thấp nhất, rồi id nhỏ nhất. Từ khóa chỉ khớp một phân loại thì thẻ hiện tên, giá và tình trạng hàng của chính phân loại đó.
- Trang chi tiết: mỗi SKU một trang; bộ chọn là các liên kết sang SKU cùng dòng (`ProductVariantReader`). Tổ hợp không bán thì chuyển sang SKU gần nhất.
- Đánh giá được gộp theo dòng và ghi rõ phân loại đã mua.

## Nâng cấp cơ sở dữ liệu đang có

Chạy trước khi khởi động phiên bản mới (Hibernate chỉ kiểm tra lược đồ). Sao lưu trước; tập lệnh chỉ thêm bảng và cột, chạy lại được:

```
mysql -h <host> -u <user> -p <database> < database/migrations/20261221_product_groups.sql
```

Dữ liệu demo: chạy thêm `database/seed/30_demo_product_groups.sql` để gom các SKU mẫu. Cài mới thì `01_schema.sql` đã có đủ.
