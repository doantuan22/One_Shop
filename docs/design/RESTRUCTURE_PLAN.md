# Kế hoạch tái cấu trúc OneShop (SQL Server → MySQL 8 + Kho tổng + phân quyền mới)

Nguồn: `ECOMMERCE_OPERATIONS_OPTIMIZATION_DESIGN.md` (thiết kế nghiệp vụ) + `CENTRAL_WAREHOUSE_MIGRATION_PLAN.md`.
Quy ước: mỗi giai đoạn = 1 nhóm commit trên nhánh làm việc, chạy test, rồi merge sang `tuntun`.
DB: MySQL cục bộ, DB vận hành `oneshop`, DB test `oneshop_test` (cấu hình trong `.env`, không commit).

> Lệch so với thiết kế gốc: thiết kế xếp MySQL ở P3, nhưng chủ dự án yêu cầu chuyển nền tảng DB làm TRƯỚC
> (DB `oneshop` còn trống). Vì vậy MySQL là Giai đoạn 1; mọi bảng/cột mới của P0+ viết thẳng bằng MySQL DDL.

| GĐ | Nội dung | Kết quả kiểm chứng |
|---|---|---|
| 0 | Xóa deploy (Docker/Render/AWS/nginx/systemd/CI deploy) | build không còn tham chiếu |
| 1 | **Nền MySQL 8**: port `01_schema.sql` (NVARCHAR→VARCHAR utf8mb4, filtered unique index → generated column + UNIQUE, CHECK, FK), seed, script init; bỏ table hints T-SQL & native SQL Server; thay `V3SchemaCompatibilityVerifier` bằng `information_schema`; tạo bảng thật trong `oneshop` và `oneshop_test`; chạy lại bộ test | schema dựng được trên `oneshop`/`oneshop_test`; `./mvnw test` xanh |
| 2 (P0) | `store_type` (WAREHOUSE/RETAIL_STORE) + `DeliveryServiceAreaPolicy`/`StoreAllocationServiceImpl`; 1 đơn = 1 fulfillment (bỏ tách đơn COD); giữ chỗ TTL `stock_reservations` + bật `PaymentTimeoutWorker`; đảo hoàn tiền RMA sau kiểm hàng; giao lại ≤3 lần + RTS; role mới + kiểm khớp `store_type`; đơn 0đ, `provider_amount_paid>=0` | test race giữ chỗ, hoàn tiền sau kiểm hàng, phân quyền |
| 3 (P1a) | `PaymentGatewayRegistry` + MOMO/VNPAY mock + startup guard prod; sửa `PartialRefundService`/COD; hoàn lẻ D7; RMA 7 ngày; tách `/warehouse/**` `/store/**` | test multi-provider, hoàn tiền |
| 4 (P1b) | `stock_transfers`, min/max tồn, địa chỉ chuẩn + phí vùng + freeship bar, hủy sau PREPARING, `collected_by_user_id`, `committed_refund_total`, `goods_subtotal`, `Idempotency-Key` | test tương ứng |
| 5 (P2) | `CS_AGENT` `/cs/**`, FEFO/lô HSD, chống gian lận COD, 3PL | — |
| 6 (P3) | giao nhanh 2H, đa kho vùng | — |

Mỗi giai đoạn kết thúc bằng: review diff → `onni task verify` → merge → cập nhật tài liệu `database/README.md` + báo cáo.

## Tiến độ (2026-12-18)
GĐ0, GĐ1, GĐ2 (P0), GĐ3 (P1a), GĐ4 (P1b) đã xong và merge vào `tuntun`. GĐ5 (P2) và GĐ6 (P3) chưa làm.
Chi tiết từng hạng mục và việc tồn đọng: mục 9 của `ECOMMERCE_OPERATIONS_OPTIMIZATION_DESIGN.md`.
