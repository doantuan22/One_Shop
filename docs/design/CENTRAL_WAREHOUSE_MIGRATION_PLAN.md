# Thiết kế & Kế hoạch chuyển đổi sang mô hình Có Kho Tổng (Kiểu Hasaki)

> Tài liệu này thiết kế kiến trúc mục tiêu và lộ trình chuyển đổi hệ thống **OneShop** từ mô hình **tách đơn đa chi nhánh (V3 Multi-Store Split)** sang mô hình **Kho tổng phục vụ giao hàng + Chi nhánh phục vụ tại chỗ / giao nhanh** (tương tự mô hình Hasaki / Guardian).

---

## 1. Bối cảnh & Vấn đề cần giải quyết

Trong thiết kế V3 hiện tại (`src/main/java/com/oneshop/service/`):
- **Tách đơn COD (`CheckoutServiceImpl`)**: Khi không có 1 chi nhánh nào đủ toàn bộ giỏ hàng, đơn `DELIVERY + COD` bị ép tách thành `N` `Order` độc lập và tính **`N × 30.000đ`** phí vận chuyển.
- **Một đơn `ONLINE` nhưng nhiều lần giao (`AllocationEngine` + `OrderFulfillment`)**: Đơn `ONLINE` tạo 1 `Order` nhưng tách ra `N` `OrderFulfillment` từ `N` chi nhánh → khách vẫn nhận `N` kiện hàng ở nhiều thời điểm khác nhau trong khi hệ thống chỉ thu `1 × 30.000đ`.
- **Phân bổ kho mù địa lý (`DeliveryServiceAreaPolicy`)**: Mọi chi nhánh có `delivery_enabled = true` đều giao toàn quốc, chọn kho theo tồn kho cao nhất rồi đến `store_id` nhỏ nhất — có thể điều phối hàng từ TP.HCM ra Hà Nội.
- **Địa chỉ giao hàng free-text (`ShippingAddressValidator`)**: Chỉ kiểm tra độ dài và số từ, không chuẩn hóa Tỉnh/Thành để định tuyến kho hoặc tính phí vận chuyển theo vùng.
- **Tồn kho bị trừ ngay khi `PENDING_PAYMENT`**: `deductForOrder` trừ thẳng `quantity` khi tạo đơn `ONLINE`, trong khi `oneshop.payment.timeout-worker-enabled=false` mặc định → dễ gây giam tồn kho nếu khách bỏ dở thanh toán.
- **Khóa toàn chuỗi khi đặt hàng (`StoreAllocationServiceImpl.allocateForUpdate`)**: Khóa bi quan mọi dòng `store_products` khớp SKU trên tất cả chi nhánh.
- **Đóng băng đơn khi lỗi giao (`OrderStatusAggregator` + `AdminFulfillmentExceptionService`)**: Chỉ cần 1 lần giao thất bại (`FAIL_DELIVERY`), cả `Order` bị khóa sang `NEEDS_ATTENTION` và phải chờ Admin duyệt thủ công, Staff không thể tự giao lại.

---

## 2. Kiến trúc mục tiêu (Mô hình Có Kho Tổng kiểu Hasaki)

### 2.1. Nguyên tắc nghiệp vụ cốt lõi (Core Invariants)
1. **1 Đơn hàng = 1 Điểm xuất hàng duy nhất = 1 Kiện giao = 1 Phí vận chuyển = 1 Lần thu COD.**
2. **Tách biệt vai trò giữa Kho tổng và Chi nhánh bán lẻ**:
   - **Kho tổng (`WAREHOUSE`)**: Giữ tồn kho tập trung, đủ dải SKU, **chuyên trách xử lý đơn giao hàng toàn quốc (`DELIVERY`)**, **không mở nhận tại cửa hàng (`pickup_enabled = false`)** và không hiển thị trong danh sách cửa hàng cho khách tới lấy.
   - **Chi nhánh bán lẻ (`RETAIL_STORE`)**: Chuyên trách **nhận tại cửa hàng (`STORE_PICKUP`)** khi chi nhánh đó đủ 100% sản phẩm trong giỏ (và có thể mở rộng thêm **Giao nhanh 2H nội tỉnh** ở Giai đoạn 2 nếu chính 1 chi nhánh cùng tỉnh đủ 100% giỏ).
3. **Không bao giờ tự động tách đơn sang nhiều cửa hàng**: Nếu điểm xuất hàng phục vụ hình thức đã chọn không đủ hàng cho một sản phẩm nào đó, hệ thống báo rõ sản phẩm thiếu để khách điều chỉnh giỏ (hoặc chuyển hình thức nhận), tuyệt đối không chia giỏ hàng ra nhiều shop.

### 2.2. Sơ đồ luồng đặt hàng & giao hàng mới

```mermaid
flowchart TD
    A[Khách chọn sản phẩm từ Giỏ hàng] --> B{Hình thức nhận?}
    B -->|Giao hàng tiêu chuẩn - DELIVERY| C[Chọn Kho tổng WAREHOUSE<br/>ưu tiên cùng miền/tỉnh với khách]
    B -->|Nhận tại cửa hàng - STORE_PICKUP| D[Chọn 1 RETAIL_STORE<br/>có pickup_enabled=true & đủ 100% giỏ]
    B -->|Giao nhanh 2H - Phase sau| E[Tìm 1 RETAIL_STORE cùng tỉnh<br/>có delivery_enabled=true & đủ 100% giỏ]

    C --> F{Kho được chọn đủ 100% giỏ?}
    D --> F
    E --> F

    F -->|Không đủ| G[Từ chối checkout & liệt kê<br/>sản phẩm/số lượng thiếu tại điểm xuất]
    F -->|Đủ 100%| H[Khóa StoreProduct của DUY NHẤT<br/>1 Store được chọn]

    H --> I{Phương thức thanh toán?}
    I -->|COD / PAY_AT_STORE| J[Trừ tồn kho + Tạo 1 Order<br/>+ 1 OrderFulfillment<br/>Status = CONFIRMED]
    I -->|ONLINE| K[Giữ chỗ reserved_quantity có TTL<br/>hoặc trừ kèm Timeout Worker ON<br/>Status = PENDING_PAYMENT]
    K -->|Thanh toán thành công| L[Chuyển sang CONFIRMED<br/>Kho/Chi nhánh bắt đầu đóng gói]
    K -->|Hết hạn 15 phút / Thất bại| M[Tự động hủy + Nhả tồn kho]
```

---

## 3. Thiết kế chi tiết các thay đổi

### 3.1. Thiết kế Cơ sở dữ liệu (Database Schema)

#### A. Bảng `stores` — Phân loại Kho tổng và Chi nhánh
- Thêm cột:
  - `store_type NVARCHAR(20) NOT NULL DEFAULT 'RETAIL_STORE'` (giá trị hợp lệ: `WAREHOUSE`, `RETAIL_STORE`).
  - `shipping_region NVARCHAR(30) NULL` (ví dụ: `NORTH`, `CENTRAL`, `SOUTH` — dùng nếu sau này có 2 kho tổng Bắc/Nam).
- Ràng buộc logic:
  - `CHECK (store_type IN ('WAREHOUSE', 'RETAIL_STORE'))`
  - Với `WAREHOUSE`: luôn đặt `pickup_enabled = 0`, `delivery_enabled = 1`.
  - Danh sách Store Finder / Pickup cho khách (`StoreRepository`, `StoreAllocationServiceImpl.pickupStoresCovering`) phải lọc `store_type = 'RETAIL_STORE'`.

#### B. Bảng `customer_addresses` & `orders` — Chuẩn hóa địa chỉ theo Tỉnh/Thành
- Thêm cột chuẩn hóa để phục vụ định tuyến kho vùng và bảng phí ship:
  - `province_code` / `province_city NVARCHAR(100) NOT NULL` (lấy từ danh mục tỉnh/thành chuẩn, thay cho chuỗi tự do không kiểm soát).
  - `district_name NVARCHAR(100) NULL`, `ward_name NVARCHAR(100) NULL` (tùy mức chi tiết khi tích hợp 3PL).
  - `address_line NVARCHAR(500) NOT NULL` giữ phần số nhà / tên đường chi tiết.

#### C. Bảng `orders` & `order_fulfillments` — Đơn giản hóa quan hệ 1-1
- Trong ngắn hạn (chuyển đổi ít rủi ro): **giữ nguyên bảng `order_fulfillments`** nhưng áp dụng quy tắc **mỗi `Order` có đúng 1 `OrderFulfillment`** trỏ tới `store_id` của Kho tổng (hoặc chi nhánh pickup).
  - Lý do giữ bảng `order_fulfillments`: Toàn bộ UI/controller của nhân viên kho (`StaffFulfillmentController`, `StaffFulfillmentService`), lịch sử trạng thái (`order_fulfillment_status_history`) và thống kê tiếp tục hoạt động trơn tru mà không phải đập toàn bộ view.
  - Có thể thêm cột `delivery_attempts INT NOT NULL DEFAULT 0` và `max_delivery_attempts INT NOT NULL DEFAULT 3` trên `order_fulfillments` để Staff tự xử lý giao lại trong phạm vi cho phép trước khi đẩy lên Admin.
- Bỏ dần sự phụ thuộc vào tách đa đơn:
  - `orders.store_id` luôn có giá trị `NOT NULL` (là ID của `WAREHOUSE` hoặc `RETAIL_STORE` xử lý đơn).
  - `checkout_sessions` ánh xạ **1-1** với `orders` (không còn 1 checkout đẻ ra `N` đơn COD).

#### D. Quản lý tồn kho giữ chỗ (`store_products`) & Điều chuyển nội bộ (Phase sau)
- Tận dụng cột `store_products.reserved_quantity` đã có sẵn trong schema:
  - Khi tạo đơn `ONLINE` ở trạng thái `PENDING_PAYMENT`: tăng `reserved_quantity += qty` (ghi `InventoryMovement` hoặc bảng `stock_reservations` có `expires_at`), chỉ trừ `quantity` khi thanh toán `PAID` (hoặc giữ trừ `quantity` nhưng **bắt buộc bật `PaymentTimeoutWorker`** để hoàn tự động sau 15 phút).
- *(Phase 3 - Bổ sung hàng cho Kho tổng)*: Thêm bảng `stock_transfers` (`transfer_id`, `from_store_id`, `to_store_id`, `status`: `DRAFT | IN_TRANSIT | RECEIVED | CANCELLED`, `created_by`, `approved_by`, `received_at`) và `stock_transfer_items` để điều chuyển tồn kho dư từ chi nhánh về Kho tổng (hoặc từ Kho tổng phân phối về chi nhánh bán lẻ).

> **Lưu ý nếu đồng thời chuyển Database sang MySQL 8.0+**:
> - Chuyển kiểu dữ liệu T-SQL → MySQL: `NVARCHAR` → `VARCHAR` (charset `utf8mb4`, collation `utf8mb4_0900_ai_ci`), `DATETIME2` → `DATETIME`, `SYSDATETIME()` → `CURRENT_TIMESTAMP`, `IDENTITY(1,1)` → `AUTO_INCREMENT`, `UNIQUEIDENTIFIER` → `CHAR(36)`.
> - **13 Filtered Unique Indexes** trong `01_schema.sql`: Khi sang mô hình 1 đơn = 1 fulfillment, các index đa-fulfillment như `UX_payment_refunds_goods` không còn cần phức tạp theo từng fulfillment; các filtered index còn lại (như `UX_ssa_one_active_store_per_user`, `UX_product_images_one_primary`, `UX_payments_one_pending_payos`) chuyển sang **Generated Column (`VIRTUAL`) + `UNIQUE`** trong MySQL 8.
> - Thay các table hint T-SQL (`WITH (UPDLOCK, HOLDLOCK, READPAST...)`) trong `OrderFulfillmentRepository`, `PaymentRepository`, `InventoryMovementRepository`, `ImageCleanupRepository` sang `SELECT ... FOR UPDATE` hoặc `@Lock(LockModeType.PESSIMISTIC_WRITE)`.
> - Viết lại hoặc thay thế `V3SchemaCompatibilityVerifier` (đang đọc `sys.*` của SQL Server) bằng Flyway/Liquibase hoặc query `information_schema`.

---

### 3.2. Thiết kế lại Tầng Nghiệp vụ Java (`src/main/java/com/oneshop/`)

| Thành phần hiện tại | Hành vi cũ (V3 Multi-Store) | Thiết kế mới (Hasaki Central Warehouse) |
|---|---|---|
| `Store` (`entity/Store.java`) | Không phân biệt kho và shop | Thêm `StoreType` (`WAREHOUSE`, `RETAIL_STORE`), thêm `shippingRegion` (nếu đa vùng) |
| `AllocationEngine` | Tìm 1 shop → không đủ thì tách greedy sang nhiều shop | **Chỉ chọn 1 nguồn duy nhất**: `allocateFromSingleStore` / `allocateFromWarehouse`. Không còn thuật toán tách nhiều shop (`mustSplit` bị loại bỏ) |
| `StoreAllocationServiceImpl` | Khóa toàn bộ `store_products` các shop cho SKU (`findAllByIdForUpdate`) | Bước preview lọc sẵn theo `StoreType`; bước `allocateForUpdate` **chỉ khóa `StoreProduct` của đúng 1 Store mục tiêu** (theo `store_product_id` tăng dần) |
| `DeliveryServiceAreaPolicy` | Mọi shop `delivery_enabled` giao toàn quốc | `STANDARD_DELIVERY` chỉ đi từ `WAREHOUSE`; `EXPRESS_DELIVERY` (nếu bật) chỉ đi từ 1 `RETAIL_STORE` cùng `provinceCity` và đủ 100% giỏ |
| `CheckoutServiceImpl` | Hỗ trợ `codSplit`, tạo `N` `Order` cho COD, `N` `Fulfillment` cho ONLINE, chia nhỏ promotion qua `N` đơn | Bỏ hoàn toàn `splitConsent` và logic tách nhiều `Order` / nhiều `Fulfillment`. Mọi đơn chỉ có **1 `Order` + 1 `OrderFulfillment` + 1 phí ship** |
| `PlaceOrderRequest` & `CheckoutPreviewResponse` | Có `consentsToSplit`, `orderCount`, danh sách `parts` nhiều chi nhánh | Tinh gọn DTO: bỏ `consentsToSplit`, thêm `deliveryMode` (`STANDARD_WAREHOUSE` \| `EXPRESS_STORE` nếu có), hiển thị rõ kho/chi nhánh phục vụ |
| `ShippingFeeCalculator` | Cố định `30.000đ` toàn quốc | Tính phí theo cấu hình: tiêu chuẩn từ Kho tổng (theo vùng/miễn phí khi đạt ngưỡng giá trị đơn, ví dụ ≥ 300k/500k như Hasaki), pickup = `0đ` |
| `StaffFulfillmentService` | `FAIL_DELIVERY` đẩy thẳng lên Admin (`NEEDS_ATTENTION`) | Thêm `deliveryAttempts`: lần thất bại 1–2 cho phép Staff chuyển về `PACKED` để giao lại; vượt ngưỡng `maxAttempts` mới chuyển `FAILED` → `NEEDS_ATTENTION` cho Admin |
| `OrderStatusAggregator` | Tổng hợp trạng thái từ nhiều `OrderFulfillment` của nhiều shop | Giữ nguyên hoặc đơn giản hóa 1-1 (`Order` phản ánh trực tiếp trạng thái của 1 `OrderFulfillment`) |
| `CustomerOrderCancellationService` | Khóa hủy nếu 1 trong `N` shop đã `PREPARING` | Rõ ràng, nhất quán: vì chỉ có 1 điểm xuất hàng, hủy được khi đơn còn `PENDING_PAYMENT` hoặc `CONFIRMED` |
| `CustomerOrderReturnService` | Trả toàn bộ đơn; upload Cloudinary trong transaction giữ lock | Cho phép chọn từng `OrderItem` + số lượng trả; upload ảnh Cloudinary **trước** khi mở transaction khóa `Order` |
| `PaymentTimeoutWorker` | `enabled = false` mặc định | Bật mặc định (`true`) khi chạy thật (hoặc dùng `reserved_quantity` có TTL) để tự động nhả tồn kho đơn `ONLINE` quá hạn 15 phút |

---

### 3.3. Thiết kế Giao diện & Trải nghiệm người dùng (UI / UX)

1. **Trang sản phẩm & Giỏ hàng (`/products`, `/cart`)**:
   - Hiển thị rõ 2 trạng thái tồn kho cho từng sản phẩm:
     - **Giao hàng tận nơi**: kiểm tra tồn tại **Kho tổng (`WAREHOUSE`)**.
     - **Nhận tại cửa hàng**: hiển thị danh sách **Chi nhánh (`RETAIL_STORE`)** còn hàng (ẩn Kho tổng).
2. **Trang Checkout (`/checkout`)**:
   - Bỏ modal/checkbox cảnh báo *"Đồng ý tách thành N đơn COD và trả N lần phí ship"*.
   - Form địa chỉ tách rõ **Tỉnh/Thành phố** (dropdown) + Địa chỉ chi tiết.
   - Nếu chọn `DELIVERY` và Kho tổng thiếu 1 món: hiển thị thông báo cụ thể *"Sản phẩm X tại kho giao hàng hiện chỉ còn Y (bạn đặt Z)"* kèm nút giảm số lượng hoặc bỏ chọn món đó ngay tại chỗ.
3. **Trang Quản trị Admin (`/admin/stores`, `/admin/inventory`)**:
   - Thêm bộ lọc & chọn `Loại điểm bán`: `Kho tổng (WAREHOUSE)` vs `Chi nhánh (RETAIL_STORE)`.
   - Gán nhân viên kho vào Kho tổng bằng màn hình phân công nhân viên hiện tại (`/admin/staff-assignments`) → nhân viên kho dùng ngay giao diện `/staff/fulfillments` để đóng gói, nhập mã vận đơn và giao hàng cho đơn toàn quốc.

---

## 4. Kế hoạch chuyển đổi từng bước (Migration Plan)

### Giai đoạn 0: Chuẩn bị dữ liệu & Hạ tầng DB (1–2 ngày)
1. **Chốt quyết định DB**: Nếu chuyển hẳn sang MySQL 8, thực hiện chuyển đổi schema nền (`01_schema.sql` → MySQL DDL, driver `mysql-connector-j`, bỏ `V3SchemaCompatibilityVerifier` SQL Server) ngay ở giai đoạn này để tránh viết SQL 2 lần.
2. **Cập nhật Schema**:
   - Thêm cột `store_type`, `shipping_region` vào `stores`.
   - Thêm dữ liệu mẫu / dữ liệu vận hành cho **Kho tổng** (ví dụ mã `WH-HCM` / `WH-CENTRAL`, `store_type = 'WAREHOUSE'`, `pickup_enabled = 0`, `delivery_enabled = 1`).
   - Chuẩn hóa dữ liệu `province_city` cho `customer_addresses` và `orders`.
3. **Xử lý đơn cũ đang mở (nếu chuyển trên hệ thống đang có dữ liệu)**:
   - Không cắt ngang các `Order` cũ đang có nhiều `OrderFulfillment` chưa hoàn tất; để các đơn cũ tiếp tục kết thúc qua `StaffFulfillmentService` hiện hành, chỉ áp dụng luồng mới cho `Order` tạo mới sau thời điểm cắt chuyển.

### Giai đoạn 1: Thay đổi cốt lõi Đặt hàng & Phân bổ kho (2–3 ngày)
1. Cập nhật `Store`, `StoreType`, `StoreRepository`, `StoreProductRepository`:
   - Tách query lấy hàng Kho tổng (`WAREHOUSE`) và query lấy chi nhánh pickup (`RETAIL_STORE`).
2. Viết lại `AllocationEngine` và `StoreAllocationServiceImpl`:
   - Loại bỏ nhánh tách đa chi nhánh (`greedy cover` / `mustSplit`).
   - Chỉ khóa `StoreProduct` của duy nhất 1 `Store` được chọn trong `allocateForUpdate`.
3. Tinh gọn `CheckoutServiceImpl`, `CheckoutController`, `PlaceOrderRequest`, `CheckoutPreviewResponse`:
   - Bỏ logic tách đơn COD, bỏ `CODE_COD_SPLIT_CONSENT_REQUIRED`.
   - Đảm bảo mọi đơn mới tạo ra **1 `Order` + 1 `OrderFulfillment` + 1 phí ship**.
4. Cập nhật giao diện `templates/client/checkout/*` và `templates/client/cart/*` để bỏ phần chọn tách đơn COD và thêm chọn Tỉnh/Thành.

### Giai đoạn 2: Cập nhật Giao hàng, Tồn kho & Ngoại lệ (2 ngày)
1. Cập nhật `StaffFulfillmentService`:
   - Thêm logic đếm `delivery_attempts` cho phép Staff xử lý giao lại khi khách vắng mặt (1–2 lần) trước khi đẩy `NEEDS_ATTENTION` lên Admin.
   - Bắt buộc hoặc chuẩn hóa nhập mã vận đơn khi chuyển `SHIPPING` (sẵn sàng cho tích hợp 3PL).
2. Bật `oneshop.payment.timeout-worker-enabled=true` mặc định cho môi trường chạy thật (hoặc chuyển `PENDING_PAYMENT` sang dùng `reserved_quantity` có hạn 15 phút).
3. Nâng cấp `CustomerOrderReturnService` + `AdminOrderReturnService`:
   - Đẩy `imageCoordinator.upload(...)` ra trước transaction lock `Order`.
   - *(Nếu cần trong đợt này)*: mở rộng bảng `order_return_items` để cho phép khách chọn trả lẻ từng sản phẩm/số lượng thay vì trả toàn bộ đơn.

### Giai đoạn 3: Tính năng vận hành mở rộng cho Kho tổng (Sau khi luồng chính ổn định)
1. **Giao nhanh 2H từ chi nhánh (tùy chọn)**: Nếu khách cùng Tỉnh/Thành với 1 `RETAIL_STORE` có đủ 100% giỏ hàng, hiển thị thêm tùy chọn *"Giao nhanh 2H từ chi nhánh X"* bên cạnh *"Giao tiêu chuẩn từ Kho tổng"*.
2. **Phiếu điều chuyển nội bộ (`stock_transfers`)**: Cho phép Admin tạo lệnh điều chuyển hàng từ chi nhánh dư về Kho tổng (hoặc từ Kho tổng bổ sung hàng cho chi nhánh) có log `InventoryMovement`.
3. **Miễn phí ship theo ngưỡng & vùng**: Nâng cấp `ShippingFeeCalculator` (ví dụ nội thành/ngoại tỉnh, freeship đơn ≥ X đồng).
4. **Tích hợp 3PL (GHN/GHTK)**: Nhận webhook trạng thái giao vận tự động cập nhật `OrderFulfillment` thay cho Staff bấm tay.

---

## 5. Kế hoạch kiểm thử chuyển đổi (Verification Plan)

1. **Unit Test (`AllocationEngineTest`, `ShippingFeeCalculatorTest`)**:
   - Giỏ hàng 3 sản phẩm: Kho tổng có đủ 3 món → luôn xuất từ Kho tổng (kể cả khi chi nhánh bán lẻ cũng có).
   - Kho tổng thiếu 1 món, chi nhánh A có món đó, chi nhánh B có 2 món kia → **phải từ chối phân bổ (`OUT_OF_STOCK`)**, tuyệt đối không tách thành 2 chi nhánh.
   - `STORE_PICKUP`: Kho tổng có đủ hàng nhưng **không bao giờ được trả về** trong `pickupStoresCovering`.
2. **Integration Test (`Checkout`, `Fulfillment`, `Concurrency`)**:
   - Checkout `DELIVERY + COD` và `DELIVERY + ONLINE` cùng tạo **1 `Order` + 1 `OrderFulfillment` + 1 `shippingFee`**.
   - Kiểm thử đồng thời (2 user mua cùng 1 sản phẩm cuối tại Kho tổng) → chỉ 1 đơn thành công, không âm kho.
   - Kiểm thử `PaymentTimeoutWorker` → sau 15 phút không thanh toán, đơn `ONLINE` tự hủy và hoàn tồn kho về Kho tổng.
   - Kiểm thử nhân viên gán vào `WAREHOUSE` xử lý trọn vẹn vòng đời `CONFIRMED → PREPARING → PACKED → SHIPPING → COMPLETED` và kịch bản giao lại `delivery_attempts`.
