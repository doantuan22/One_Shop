# Thiết kế Tối ưu Nghiệp vụ & Phân quyền Hệ thống Thương mại điện tử OneShop

> Tài liệu thiết kế tổng thể bổ sung và chuẩn hóa cho [CENTRAL_WAREHOUSE_MIGRATION_PLAN.md](file:///D:/One_Shop/docs/design/CENTRAL_WAREHOUSE_MIGRATION_PLAN.md), đối chiếu trực tiếp với mã nguồn OneShop V3 và chuẩn vận hành bán lẻ mỹ phẩm đa kênh (Hasaki, Shopee, Tiki).

---

## 1. Đánh giá Plan Kho tổng & Các phát hiện từ mã nguồn

Kế hoạch chuyển từ mô hình tách đa chi nhánh sang **Kho tổng (`WAREHOUSE`) xử lý giao hàng + Chi nhánh (`RETAIL_STORE`) xử lý tại chỗ** là đúng hướng. Tuy nhiên, khi đối chiếu trực tiếp mã nguồn trong `src/main/java/com/oneshop/` và `database/schema/01_schema.sql`, cần xử lý các lỗ hổng thực tế sau:

1. **Hoàn tiền sớm trước khi nhận kiểm hàng (`AdminOrderReturnService`):** `AdminOrderReturnService.approve()` hiện gọi `PartialRefundService.refundReturn()` ngay khi Admin duyệt, **trước** bước nhân viên kho nhận và kiểm tra hàng (`StaffOrderReturnService.handle()`). Khi mở rộng giao toàn quốc và trả lẻ, bắt buộc phải đảo thứ tự: chỉ kích hoạt hoàn tiền sau khi kho xác nhận đã nhận và kiểm hàng.
2. **Nhánh hoàn tiền COD đang chạy vào giả lập (`PartialRefundService`):** `PartialRefundService.simulate()` chỉ rẽ sang `MANUAL_REQUESTED` khi `row.getPayment().isPayos()`. Với đơn COD/PAY_AT_STORE (`provider == null` trong `Payment.java`), `isPayos()` trả về `false` nên luồng trả hàng sẽ chạy nhầm vào `RefundSimulator` (`SIMULATED_REFUNDED`). Cần sửa điều kiện sang `isRealMoneyGateway() || method != PaymentMethod.ONLINE`.
3. **Phân biệt `store_type` chưa có ở `DeliveryServiceAreaPolicy` & `StoreAllocationServiceImpl`:** Code hiện tại cho phép mọi cửa hàng `delivery_enabled = true` giao toàn quốc. Việc tách `store_type` (`WAREHOUSE` / `RETAIL_STORE`) và lọc theo kênh phải làm ngay ở P0 để Kho tổng không lọt vào danh sách nhận tại cửa hàng (`STORE_PICKUP`) và chi nhánh không giao toàn quốc.
4. **Cơ chế giao lại (`delivery_attempts`) gắn với `OrderFulfillmentStatus`:** `OrderTransitionPolicy` chỉ quản lý `OrderStatus` (do `OrderStatusAggregator` suy ra). Logic giao lại tối đa 3 lần (`SHIPPING/FAILED -> PACKED`) phải sửa trên `OrderFulfillmentStatus` tại `StaffFulfillmentService` + `OrderStatusAggregator`.
5. **Chuyển đổi MySQL 8 tách khỏi P0:** `01_schema.sql` đang có 13 filtered unique indexes (bảo vệ idempotency của `payment_refunds`, `payments`, `reviews`, `staff_store_assignments`) và table hints T-SQL. Gộp chuyển DB vào đợt sửa lõi nghiệp vụ sẽ nhân đôi rủi ro regression, nên tách MySQL sang P3.
6. **Những thành phần đã có sẵn trong code (không xây lại từ đầu):** Webhook PayOS có verify chữ ký, journal `payment_provider_events` chống trùng và đối soát muộn (`PayosWebhookService`, `PaymentReconciliationService`), hủy link PayOS `afterCommit` (`PayosLinkCanceller`), sổ cái `payment_refunds` (`PartialRefundService`), và nhả lượt voucher khi hủy đơn (`PromotionReleaseService`).

---

## 2. Nguyên tắc thiết kế cốt lõi (Core Invariants)

1. **1 Đơn hàng = 1 Điểm xuất = 1 Kiện giao = 1 Phí ship = 1 Lần thu COD.** Không bao giờ tách đơn đa chi nhánh.
2. **Giữ chỗ và trừ tồn ở mức SKU (`store_products`), chọn lô FEFO khi kho đóng gói:** `AllocationEngine` giữ nguyên đọc tổng tồn hợp lệ trên `store_products` để không phức tạp hóa bước checkout.
3. **Chỉ hoàn tiền sau khi kho nhận và kiểm hàng:** Ngoại lệ duy nhất là hủy đơn trước khi giao (`PENDING_PAYMENT` hoặc `CONFIRMED` trước khi đóng gói) và thanh toán trễ sau hết hạn.
4. **Tách rạch ròi RTS và RMA:** **RTS** (Return To Sender — giao thất bại quay đầu về kho) tách biệt hoàn toàn với **RMA** (khách yêu cầu trả hàng sau khi đã nhận thành công).
5. **Idempotent & Sổ cái xuyên suốt:** Mọi biến động tồn kho (`InventoryMovement`), hoàn tiền (`payment_refunds`), sự kiện cổng thanh toán (`payment_provider_events`) và thao tác nhạy cảm đều có khóa ghi theo `Order`, chống lặp ở DB và lưu audit log.

---

## 3. Thiết kế tối ưu nghiệp vụ chi tiết (D1–D10)

| Mã | Hạng mục | Thiết kế mục tiêu |
|---|---|---|
| **D1** | **Giữ chỗ & Timeout** | Chuyển đơn `ONLINE` lúc `PENDING_PAYMENT` sang dùng `store_products.reserved_quantity` kèm bảng `stock_reservations(expires_at, status)`. Chỉ trừ `quantity` (và giảm `reserved_quantity`) khi thanh toán `PAID`. Bật `PaymentTimeoutWorker` mặc định (`true`). Nếu webhook `PAID` đến sau khi reservation đã hết hạn: nếu còn đủ tồn khả dụng thì xác nhận lại đơn; nếu hết hàng thì tự động hủy và tạo yêu cầu hoàn tiền. |
| **D2** | **FEFO & Quản lý lô mỹ phẩm** | Thêm bảng `store_product_batches(batch_id, store_product_id, lot_no, expiry_date, qty, condition: SEALED/OPENED/DAMAGED)` và `batch_id` (nullable) trên `inventory_movements`. Giữ bất biến `store_products.quantity` chỉ cộng tổng các lô `condition = 'SEALED'` còn trên ngưỡng HSD bán tối thiểu (chặn xuất bán lô cận date dưới N ngày). Khi đóng gói tại kho tổng, xuất theo hạn gần nhất trước (`expiry_date ASC`). |
| **D3** | **Điều chuyển nội bộ & Cảnh báo tồn** | Thêm bảng `stock_transfers` (`DRAFT -> IN_TRANSIT -> RECEIVED / CANCELLED`) và `stock_transfer_items` để điều chuyển giữa Kho tổng và Chi nhánh (có log `InventoryMovement`). Thêm cột `min_stock` / `max_stock` trên `store_products` kèm cảnh báo bổ sung hàng. |
| **D4** | **Giao hàng, Giao lại & RTS** | Thêm `delivery_attempts` và `max_delivery_attempts = 3` trên `order_fulfillments`. Cập nhật `OrderFulfillmentStatus` (`StaffFulfillmentService` + `OrderStatusAggregator`) cho phép giao lại (`SHIPPING/FAILED -> PACKED`) trong ngưỡng; quá 3 lần chuyển sang `RETURNING` (RTS), hàng về kho kiểm tra rồi mới `CANCELLED` + nhập kho (nếu nguyên seal) + hoàn tiền `ONLINE`. Bắt buộc nhập `tracking_code` khi xuất giao. Tích hợp 3PL (GHN/GHTK) qua webhook ở P2. |
| **D5** | **Hủy đơn** | Khách tự hủy khi `PENDING_PAYMENT` hoặc `CONFIRMED` (trước `PREPARING`). Từ `PREPARING` / `PACKED` trở đi, khách gửi yêu cầu hủy (`CANCEL_REQUESTED`) để kho/CSKH duyệt. Đơn `ONLINE` đã `PAID` bị hủy thành công tự động tạo hoàn tiền và nhả lượt dùng voucher (`PromotionReleaseService`). |
| **D6** | **Trả hàng sau nhận (RMA)** | Nâng `RETURN_WINDOW` trong `CustomerOrderReturnService` từ **3 ngày lên 7 ngày** kể từ lúc nhận. Chuẩn hóa enum lý do trả (lỗi shop/sản phẩm, giao sai/thiếu, đổi ý) để tự quyết định phí ship. Cho phép chọn trả lẻ từng `OrderItem` và số lượng. Đổi luồng trạng thái sang: `REQUESTED -> APPROVED (cho gửi hoàn) -> RECEIVED -> INSPECTED -> REFUNDED / REJECTED`. Khi kiểm hàng: hàng còn nguyên seal mới cộng lại vào lô `SEALED`; hàng đã mở nắp/hư hỏng đưa vào `OPENED`/`DAMAGED`, không cộng vào tồn bán được. |
| **D7** | **Hoàn tiền** | Hoàn theo `OrderItem.getNetSubtotal()` phân bổ tỷ lệ theo số lượng trả (`order_return_items` lưu snapshot `discount_amount` và `net_refund_amount`). Nếu lỗi do shop/sản phẩm/3PL: hoàn cả phí ship (khi trả hết hoặc chưa giao phần nào). Nếu khách đổi ý: khách chịu phí ship hoàn, và nếu giá trị phần giữ lại tụt dưới `promotions.min_order_amount` thì khấu trừ lại phần chênh lệch voucher. Hoàn về đúng kênh gốc; với đơn COD hoặc PayOS `MANUAL_REQUESTED`, thu STK nhận hoàn trên form (hoặc hoàn vào ví/store credit). Sửa `PartialRefundService.simulate()` kiểm tra `isRealMoneyGateway() || method != ONLINE`. |
| **D8** | **Chống gian lận & Kiểm soát COD** | Đặt ngưỡng giá trị tối đa cho phép COD và yêu cầu xác minh OTP với đơn COD vượt ngưỡng/lần đầu. Blacklist theo SĐT và địa chỉ có lịch sử bom hàng; giới hạn số lần trả hàng (RMA) mỗi khách/tháng. Ghi audit log đầy đủ cho mọi thao tác duyệt/từ chối của quản trị. |
| **D9** | **Địa chỉ chuẩn & Bảng phí vùng** | Chuẩn hóa địa chỉ giao hàng theo danh mục Tỉnh/Thành, Quận/Huyện, Phường/Xã (`province_code`, `district_code`, `ward_code`) thay cho free-text. Chuyển cấu hình phí ship theo vùng (`shipping_region`) và ngưỡng freeship vào DB, lưu snapshot phí vào `orders`. |
| **D10** | **Bán hàng & Trải nghiệm Checkout** | Hiển thị tồn kho tách theo kênh (giao tận nơi đọc Kho tổng `WAREHOUSE`; nhận tại cửa hàng đọc `RETAIL_STORE`). Nếu Kho tổng thiếu nhưng 1 chi nhánh cùng tỉnh đủ 100% giỏ hàng, hiển thị gợi ý chuyển sang `STORE_PICKUP` (không tách đơn). Thêm thanh tiến độ freeship trên giỏ hàng/checkout; thêm `Idempotency-Key` cho `placeOrder`; tách dashboard SLA & đối soát vận hành. |

---

## 4. Cấu trúc Role & Phân quyền

### 4.1. Bộ 7 Role mục tiêu (bỏ `FINANCE`, gộp tài chính rút gọn về `ADMIN`)

| Role | Phạm vi dữ liệu | Chức năng chính |
|---|---|---|
| `CUSTOMER` | Cá nhân | Mua hàng, thanh toán, hủy đơn, yêu cầu RMA, đánh giá sản phẩm đã nhận. |
| `ADMIN` | Toàn hệ thống | Cấu hình hệ thống, danh mục, sản phẩm, khuyến mãi, cửa hàng/kho, phân công nhân sự, báo cáo doanh thu, **duyệt hoàn tiền (`ManualRefundService`) và đối soát thanh toán/COD 3PL**. Ở P0–P1 kiêm nhiệm luôn xử lý RMA/đánh giá trước khi bàn giao cho `CS_AGENT` ở P2. |
| `CS_AGENT` *(P2)* | Toàn hệ thống (`/cs/**`) | Xem đơn hàng (read-only, **che STK hoàn tiền**), duyệt/từ chối yêu cầu RMA trước khi hàng về kho, duyệt yêu cầu hủy sau `PREPARING` (phối hợp kho), gọi hẹn giao lại cho đơn giao lỗi (không gọi `markUndeliverable`), xem/trả lời/ẩn đánh giá, ghi chú nội bộ và gắn cờ khách gian lận. **Không** duyệt hoàn tiền, không sửa tồn/giá. |
| `WAREHOUSE_MANAGER` | Kho tổng được phân công (`/warehouse/**`) | Quản lý tồn kho, duyệt điều chỉnh tồn, tạo & duyệt `stock_transfers`, giám sát đơn giao hàng, xử lý ngoại lệ giao hàng tại kho, duyệt kết quả kiểm hàng RMA/RTS. |
| `WAREHOUSE_STAFF` | Kho tổng được phân công (`/warehouse/**`) | Soạn hàng, đóng gói, in tem, nhập mã vận đơn/bàn giao 3PL, giao lại, nhận & kiểm hàng RMA/RTS (`SEALED`/`OPENED`/`DAMAGED`), nhận điều chuyển, đề xuất điều chỉnh tồn, quét lô/HSD FEFO (P2). |
| `STORE_MANAGER` | Chi nhánh được phân công (`/store/**`) | Xem tồn kho chi nhánh, duyệt điều chỉnh tồn chi nhánh, gửi yêu cầu & nhận `stock_transfers`, đối soát tiền `PAY_AT_STORE` cuối ngày của chi nhánh, quản lý nhân viên chi nhánh. |
| `STORE_STAFF` | Chi nhánh được phân công (`/store/**`) | Chỉ xử lý đơn `STORE_PICKUP` (chuẩn bị, sẵn sàng, xác minh `pickupCode`, thu tiền `PAY_AT_STORE`), xem tồn kho chi nhánh và xem đơn cũ trước cutover ở chế độ chỉ xem (`GET` read-only). **Mất** quyền giao hàng toàn quốc, điều chỉnh tồn và trả hàng. |

### 4.2. Quy tắc phân quyền & Tách URL

- **Không thêm cột `position` trên `staff_store_assignments`:** Cấp bậc quản lý/nhân viên đã nằm trực tiếp trong `RoleName` (`*_MANAGER` vs `*_STAFF`), tránh hai nguồn sự thật dễ lệch.
- **Khớp `RoleName` với `store_type` & 1 nơi làm việc `ACTIVE`:** `UX_ssa_one_active_store_per_user` đã khóa tối đa 1 phân công `ACTIVE` mỗi user; `AdminStaffAssignmentService` và `StaffStoreScopeService` bắt buộc kiểm tra `WAREHOUSE_*` chỉ gắn vào `WAREHOUSE`, `STORE_*` chỉ gắn vào `RETAIL_STORE`.
- **Quy tắc 4 mắt:** Người đề xuất điều chỉnh tồn, tạo điều chuyển, hoặc duyệt yêu cầu trả hàng (`CS_AGENT`/`ADMIN`) phải khác người phê duyệt cuối (`*_MANAGER` / `ADMIN` khác duyệt hoàn tiền khi có >= 2 Admin).
- **Đối soát thu ngân chi nhánh:** Thêm `collected_by_user_id` trên `payments` để `STORE_MANAGER` đối soát tiền thu `PAY_AT_STORE` theo từng nhân viên và chi nhánh, tách biệt khỏi COD toàn quốc của Kho tổng.
- **Phân vùng URL & Chỉnh sửa code liên quan (14 nhóm điểm chạm `STAFF`):**
  - Chuyển `/staff/fulfillments/delivery`, `/staff/returns`, `/staff/stock` (kho) sang `/warehouse/**`; giữ `/staff/fulfillments/pickup`, xem tồn chi nhánh và đơn cũ read-only ở `/store/**` (`/staff/**` làm alias chuyển tiếp trong giai đoạn migration).
  - Gỡ `StaffReviewController`, gỡ chặn `AdminReviewController.reply()`, và bỏ `scope.requireAssignedStore()` trong `ReviewReplyService` để quyền trả lời đánh giá dồn về `ADMIN` (P0–P1) và `CS_AGENT` (P2).
  - Cập nhật `SecurityConfig` (CSRF + URL matchers cho `/warehouse/**`, `/store/**`, `/cs/**`), `WebConfig`, `SiteMeshConfig`, `StaffStoreScopeInterceptor`, `AuthController.homeOf`, `StaffStoreScopeService`, `StaffStoreAssignmentRepository`, `AdminUserService`, `AdminStaffAssignmentService`.

---

## 5. Mở rộng cổng thanh toán (Multi-Provider: PayOS thật + MoMo/VNPay Mock)

Hiện ứng dụng đang buộc toàn hệ thống dùng duy nhất 1 gateway qua `@ConditionalOnProperty(name = "oneshop.payment.provider")`. Để hỗ trợ đồng thời PayOS thật và các cổng mock (chỉ bật tạo QR giả lập ở `dev`/`demo`):

1. **`PaymentGatewayRegistry`:** Thay thế inject đơn trị `PaymentGateway` tại `CheckoutServiceImpl`, `PaymentServiceImpl`, `PaymentReconciliationService`, `AdminPaymentService` bằng registry ánh xạ `PaymentProvider -> PaymentGateway`.
2. **Thêm `MOMO_MOCK` & `VNPAY_MOCK`:** Thêm vào `PaymentProvider` dùng chung `MockPaymentGateway` (tham số hóa theo provider), sinh `provider_order_code` + QR giả có hạn 15 phút và trang giả lập nút **Thành công / Thất bại** gọi vào cùng luồng `PaymentReconciliationService` như webhook PayOS thật.
3. **Tách cờ cấu hình & Startup Guard:** Bật PayOS độc lập qua `oneshop.payos.enabled=true` (thay cho `oneshop.payment.provider=PAYOS`) tại `PayosPaymentFlow`, `PayosWebhookService`, `PayosLinkCanceller`, `PayosWebhookController`, `PayosReturnController`. Bổ sung kiểm tra khi khởi động: **ở profile `prod`, từ chối khởi động nếu bất kỳ provider mock nào đang bật**.
4. **Phân biệt tiền thật & hoàn tiền:** Đổi `Payment.isPayos()` thành `isRealMoneyGateway()` (`provider == PAYOS`). Chỉ `PAYOS` đi luồng `MANUAL_REQUESTED` thật; `MOMO_MOCK`, `VNPAY_MOCK`, `MOCK` hoàn qua `RefundSimulator`. `PaymentTimeoutService` chỉ gọi `PayosPaymentFlow.refresh()` cho đơn có attempt `PAYOS`.
5. **Cập nhật DB & Repository:**
   - Mở rộng `CK_payments_provider` thêm `MOMO_MOCK`, `VNPAY_MOCK`.
   - Tổng quát hóa `CK_payments_payos_order_code`: mọi gateway provider đều bắt buộc có `provider_order_code`.
   - Đổi `UX_payments_provider_order_code` thành duy nhất theo cặp `(provider, provider_order_code)`.
   - Mở rộng `UX_payments_one_pending_payos` thành 1 payment `PENDING` trên mỗi đơn cho **mọi provider** (tránh mở 2 link song song trên cùng đơn); cập nhật `PaymentRepository.findByProviderAndProviderOrderCode(...)`.

---

## 6. Rà soát & Bổ sung ràng buộc số liệu

Các ràng buộc đã có tốt trong DB/Service (`CK_store_products_reserved`, `CK_inventory_movements_math`, `CK_promotions_limits`, `UQ_promotion_usages_checkout`, `CK_order_items_discount`, 4 filtered unique indexes của `payment_refunds`, kiểm tra khớp `payment.amount == order.totalAmount` và xử lý `UNDERPAID` về `UNKNOWN -> NEEDS_ATTENTION` + `requestUnmatchedMoney`) được giữ nguyên và bổ sung thêm:

1. **Đơn 0 đồng sau giảm giá:** Nếu `order.totalAmount == 0`, tự chuyển `CONFIRMED` + `PAID` (không khởi tạo attempt qua gateway, tránh payment 0đ qua PayOS/Mock).
2. **`provider_amount_paid >= 0`:** Thêm `CHECK (provider_amount_paid IS NULL OR provider_amount_paid >= 0)` trên `payments`; hiển thị rõ chính sách hủy + hoàn tiền cho trường hợp `UNDERPAID` (không chuyển bù trên link cũ).
3. **Tổng hoàn tiền không vượt số đã thu ở mức DB:** Thêm cột `committed_refund_total` trên `payments` kèm `CHECK (committed_refund_total <= amount)` (tách biệt với khoản hoàn tiền chuyển thừa `requestUnmatchedMoney` khi khách chuyển dư).
4. **Tổng đơn hàng trên `orders`:** Thêm cột `goods_subtotal` trên `orders` để ràng buộc `total_amount = goods_subtotal - discount_amount + shipping_fee` ngay tại DB; bổ sung kiểm tra `SUM(order_items.discount_amount) == orders.discount_amount`.
5. **Số tiền hoàn trả lẻ trên `order_return_items`:** Bổ sung `discount_amount` và `net_refund_amount` trên `order_return_items` (hiện DB mới có `subtotal = unit_price * quantity`), đảm bảo tổng `net_refund_amount` khớp `order_returns.refund_amount`.
6. **Đối soát giữ chỗ (D1):** Đảm bảo bất biến `store_products.reserved_quantity == SUM(stock_reservations.quantity WHERE status = 'ACTIVE')` kèm job đối chiếu định kỳ.

---

## 7. Roadmap triển khai (P0 → P1a → P1b → P2 → P3)

| Giai đoạn | Công sức | Nội dung trọng tâm |
|---|---|---|
| **P0 (Nền an toàn)** | **L** | Lõi `1 đơn = 1 fulfillment`; thêm `store_type` & sửa `DeliveryServiceAreaPolicy` + `StoreAllocationServiceImpl`; cơ chế giữ chỗ TTL (D1) + bật `PaymentTimeoutWorker`; đảo `AdminOrderReturnService` sang hoàn tiền sau khi kho kiểm hàng + nới `CK_order_returns_*`; sửa giao lại trên `OrderFulfillmentStatus` (`StaffFulfillmentService` + `OrderStatusAggregator`); thêm 6 role mới (P0) & `AdminStaffAssignmentService` kiểm tra khớp `store_type`; ràng buộc đơn 0đ & `provider_amount_paid >= 0`. |
| **P1a (Thanh toán & Trả/Hoàn)** | **L** | `PaymentGatewayRegistry` + `MOMO_MOCK`, `VNPAY_MOCK` + startup guard `prod` + index `(provider, provider_order_code)`; sửa `PartialRefundService` (`method != ONLINE`) & `ManualRefundService` cho COD; hoàn tiền trả lẻ (D7) theo `net_refund_amount`, khấu trừ voucher khi đổi ý tụt ngưỡng, hoàn ship theo lỗi, thu STK nhận hoàn; nâng cửa sổ RMA 7 ngày & lý do chuẩn hóa (D6); tách màn hình `/warehouse/**` và `/store/**` (giữ `/staff/**` alias) + gỡ chốt chặn reply đánh giá cho `ADMIN`. |
| **P1b (Vận hành chuỗi)** | **M–L** | `stock_transfers` & cảnh báo min/max tồn (D3); chuẩn hóa địa chỉ & bảng phí theo vùng + thanh tiến độ freeship (D9, D10); luồng duyệt hủy sau `PREPARING` (D5); cột `collected_by_user_id` đối soát `PAY_AT_STORE`; cột `committed_refund_total` & `goods_subtotal`; `Idempotency-Key` cho `placeOrder`. |
| **P2 (Mở rộng chuẩn TMĐT)** | **L** | Kích hoạt `CS_AGENT` & `/cs/**` (che STK khỏi CSKH, bàn giao RMA/đánh giá/hẹn giao lại); quản lý lô & HSD theo FEFO (`store_product_batches`, D2); chống gian lận COD (OTP, ngưỡng COD, blacklist, giới hạn trả/tháng, D8); tích hợp 3PL (GHN/GHTK) + thông báo + dashboard SLA. |
| **P3 (Hạ tầng & Quy mô)** | **L** | Giao nhanh 2H từ chi nhánh cùng tỉnh; đa kho vùng Bắc/Nam; chuyển đổi DB sang MySQL 8 (thay 13 filtered unique indexes, table hints, `V3SchemaCompatibilityVerifier`). |

---

## 8. Kế hoạch kiểm thử bổ sung

1. **Giữ chỗ & Race condition (P0):** Test đồng thời đặt sản phẩm cuối tại Kho tổng; test `PaymentTimeoutWorker` nhả `reserved_quantity`; test webhook `PAID` đến sau TTL (còn hàng thì xác nhận lại, hết hàng thì hủy và hoàn tiền).
2. **Hoàn tiền sau kiểm hàng & COD (P0–P1a):** Test `AdminOrderReturnService.approve()` không sinh dòng `payment_refunds`; chỉ sau khi kho `INSPECTED` mới hoàn tiền; test trả hàng đơn COD tạo `MANUAL_REQUESTED` (không rơi vào giả lập); test hoàn tiền trả lẻ có truy thu voucher khi đổi ý tụt `min_order_amount`.
3. **Phân quyền & 4 mắt (P0–P2):** Test `WAREHOUSE_*` không truy cập được `/store/**` và ngược lại; `AdminStaffAssignmentService` từ chối gán sai `store_type`; người đề xuất điều chỉnh tồn hoặc duyệt RMA không thể tự duyệt bước tài chính/kho kế tiếp; `CS_AGENT` không thấy đầy đủ STK và không gọi được `markUndeliverable`.
4. **Multi-provider & Startup Guard (P1a):** Test `MOMO_MOCK`, `VNPAY_MOCK` và `PAYOS` cùng hoạt động qua `PaymentGatewayRegistry`; test ứng dụng từ chối boot ở profile `prod` nếu bật mock provider; test `UX_payments_one_pending` chặn mở 2 link thanh toán song song trên 1 đơn.
5. **FEFO & Tách lô hoàn (P2):** Test xuất kho tự chọn lô hạn gần nhất; lô dưới ngưỡng HSD hoặc lô `OPENED`/`DAMAGED` không được tính vào `store_products.quantity` bán online.

---

## 9. Tình trạng triển khai (cập nhật 2026-12-19)

Đã triển khai và merge vào `tuntun`: GĐ0, GĐ1 (MySQL), P0, P1a, P1b, P2 (trừ 3PL thật GHN/GHTK) và P3 (giao nhanh 2H, đa kho theo vùng). Chi tiết lệch so với thiết kế gốc: MySQL được kéo lên làm trước (GĐ1) thay vì P3, vì DB `oneshop` còn trống và mọi bảng/cột mới viết thẳng bằng MySQL DDL.

| Hạng mục | Trạng thái | Ghi chú triển khai |
|---|---|---|
| Xóa deploy (Docker/Render/AWS/nginx/CI) | Xong | |
| Nền MySQL 8 | Xong | `database/schema/01_schema.sql` là nguồn duy nhất; 13 filtered unique index thành cột sinh VIRTUAL + UNIQUE (5 cột nullable dùng UNIQUE thường); `V3SchemaCompatibilityVerifier` đọc `information_schema`; DB `oneshop`, `oneshop_test`. Test dùng pool Hikari nhỏ để không cạn `max_connections`. |
| `store_type` + 1 đơn = 1 điểm xuất | Xong | `stores.store_type`, `shipping_region`; giao hàng chỉ từ `WAREHOUSE` (seed `WH-HCM`), nhận tại cửa hàng chỉ `RETAIL_STORE`; bỏ tách đơn COD/`splitConsent`; khóa theo id chỉ dòng của điểm xuất được chọn. |
| D1 Giữ chỗ + timeout | Xong | `stock_reservations`, `reserved_quantity`; trừ tồn khi PAID; `PaymentTimeoutWorker` bật mặc định; webhook PAID trễ: còn hàng thì xác nhận lại, hết hàng thì hủy + hoàn; job đối chiếu chỉ ghi log lệch, chưa tự sửa. |
| D4 Giao lại + RTS | Xong | `delivery_attempts` (tối đa 3), bắt buộc mã vận đơn, `RETURNING` (RTS) tách khỏi RMA, kiểm hàng rồi hủy đơn + hoàn đơn ONLINE. |
| D5 Hủy đơn | Xong | Tự hủy trước `PREPARING`; sau đó `order_cancel_requests` duyệt bởi quản lý kho/Admin (4 mắt), hoàn tiền + nhả voucher + trả tồn. |
| D6/D7 RMA + hoàn tiền | Xong | Cửa sổ 7 ngày, trả lẻ, `REQUESTED→APPROVED→RECEIVED→INSPECTED→REFUNDED/REJECTED`, chỉ hoàn sau kiểm hàng; COD/PAY_AT_STORE/PayOS vào `MANUAL_REQUESTED`; truy thu voucher khi đổi ý tụt dưới `min_order_amount`; thu STK nhận hoàn (ẩn bớt trong danh sách); giới hạn trả hàng/khách/tháng (D8 một phần); audit duyệt/từ chối. |
| D3 Điều chuyển + min/max | Xong | `stock_transfers`; chỉ `WAREHOUSE_MANAGER` duyệt, `STORE_MANAGER` yêu cầu/nhận, 4 mắt; cảnh báo bổ sung hàng. |
| D9/D10 Địa chỉ, phí vùng, Idempotency-Key | Xong | Danh mục 63 tỉnh/696 huyện/10.051 xã, `shipping_regions` sửa trong admin, snapshot phí + ngưỡng lên đơn, thanh freeship, `idempotency_keys`, gợi ý chuyển nhận tại cửa hàng. |
| Role + URL | Xong | 7 role (`CS_AGENT` đã kích hoạt ở P2); `/warehouse/**`, `/store/**`; `/staff/**` giữ làm alias; kiểm khớp role ↔ `store_type`; trả lời đánh giá chuyển sang `ADMIN`. |
| Ràng buộc số liệu | Xong | Đơn 0đ (chỉ ONLINE tự PAID), `provider_amount_paid >= 0`, `committed_refund_total <= amount`, `goods_subtotal` + kiểm tổng, `collected_by_user_id` + đối soát cuối ngày `/store/reconciliation`. |
| Đa cổng thanh toán | Xong | `PaymentGatewayRegistry`, `MOMO_MOCK`/`VNPAY_MOCK`, cờ `oneshop.payos.enabled`, từ chối boot ở `prod` nếu bật mock, index `(provider, provider_order_code)`, 1 payment PENDING/đơn. |
| P2: `CS_AGENT` + `/cs/**` | Xong | Role kích hoạt (toàn hệ thống, không gán cửa hàng); `/cs` xem đơn chỉ đọc, STK hoàn tiền che `****1234`; duyệt/từ chối RMA, duyệt hủy đơn chưa thu tiền (COD/PAY_AT_STORE chưa thanh toán; ONLINE đã PAID vẫn cần quản lý kho/Admin), trả lời/ẩn đánh giá, hẹn giao lại (chỉ `redeliver`, không `markUndeliverable`), CSRF áp dụng cho `/cs/**`; người duyệt RMA không được xác nhận hoàn tiền thủ công của chính yêu cầu đó. |
| P2: FEFO / lô HSD (D2) | Xong | `store_product_batches`, `inventory_movements.batch_id`; xuất theo hạn gần nhất, lô dưới ngưỡng `oneshop.fefo.min-shelf-life-days` không bán; hàng trả vào lô theo tình trạng (SEALED / OPENED / DAMAGED); điều chuyển giữ lô; job quét hết hạn + cảnh báo lệch; sản phẩm chưa có lô giữ hành vi cũ. |
| P2: chống gian lận COD (D8) | Xong | Blacklist SĐT/địa chỉ (chặn cứng) có trang admin; COD vượt ngưỡng hoặc lần đầu cần OTP (email của tài khoản, gắn `idempotencyKey` + SĐT; email chỉ xác thực tài khoản, SMS thật cần nhà cung cấp). |
| P2: 3PL | Một phần | `ShippingGateway` + registry, shipment/event idempotent, webhook có chữ ký HMAC (chỉ `MOCK`, cấm ở prod); `GHN`/`GHTK` bị tắt cho đến khi có hợp đồng và xác thực của nhà vận chuyển. |
| P2: thông báo + dashboard SLA | Xong | Email sau commit cho trạng thái đơn/giao hàng/trả hàng/hoàn tiền/yêu cầu hủy (tự bỏ qua nếu chưa cấu hình mail); `/admin/sla`, `/warehouse/sla` (ngưỡng `oneshop.sla.*`). |
| P3: đa kho theo vùng | Xong | Nhiều kho `WAREHOUSE`; chọn kho khớp vùng của địa chỉ (theo mã tỉnh) có đủ cả giỏ, không thì kho vùng gần nhất. |
| P3: giao nhanh 2H | Xong | `delivery_mode` (`STANDARD`/`EXPRESS_2H`), cửa hàng bật `express_delivery_enabled`, cùng tỉnh, đủ cả giỏ, trước giờ chốt (`oneshop.express.cutoff-hour`), phí cố định; xử lý ở `/store/fulfillments`, kho tổng không thấy. |


### Việc tồn đọng đã biết (chưa sửa)
- Panel trả hàng trên trình duyệt chưa hiện riêng lý do voucher khi truy thu về 0 (service đã báo đúng; `CustomerOrderReturnController` đang gộp thành `?error=items`).
- Cột enum không phân biệt hoa/thường (collation `utf8mb4_0900_ai_ci`); cân nhắc `utf8mb4_0900_as_cs` cho cột enum.
- GHN/GHTK thật, SMS OTP thật chưa tích hợp (cần hợp đồng/nhà cung cấp).
- Schema chỉ cài mới (`database/schema/01_schema.sql`): DB đã có cần dựng lại hoặc ALTER thủ công (các cột/bảng P2/P3 mới).
- Chạy nguyên bộ test trong một JVM có thể cạn kết nối MySQL do nhiều context cache; chạy theo nhóm nhỏ và dùng DB test riêng cho từng người chạy (`-Doneshop.test.db=...`).
- `RealProductSeedIntegrityTest` bỏ qua vì `database/seed-data/products.json` không có trong repo.
