# Giai đoạn 7 — Payment/Finance extraction

## Quyết định và phạm vi

Payment Service chạy độc lập trên `payment_db`, Flyway history riêng tại
`payment-service/src/main/resources/db/migration`. Payment sở hữu
`payment_authorizations`, `transactions`, `withdrawal_requests`, projection
`organizer_finance_balances`, Payment settings và reconciliation checkpoints.

`user_id`, `organizer_id`, `event_id`, `registration_id` và `processed_by` là
UUID reference בלבד. Không có FK, JDBC URL, entity hay repository trỏ tới
`order_db`, `ticket_db`, `user_db` hoặc legacy DB. Payment không sở hữu Order,
Ticket lifecycle; tổng hợp khác domain chỉ gọi REST/read contract.

## Compatibility đã chốt

Giữ nguyên các route/field hiện có cho organizer finance và financial export;
overview giữ `totalRevenue`, `platformFee`, `refund`, `netRevenue` và bổ sung
`availableBalance`, `pendingWithdrawals` để FE mới có thể đọc projection hiện
tại. Mock authorization vẫn trả `MOCK-xxxxxxxx`, `PENDING`, URL
`/api/v1/test/payment-mock-ui?regId=...` và message cũ. Contract chi tiết ở
`contracts/openapi/payment-service.yaml`.

Order gọi Payment qua `POST /api/v1/internal/payments/authorize` sau port
`PaymentProvider`. Adapter mock cũ chỉ còn compatibility test/local fallback;
production composition dùng `PaymentServiceProviderAdapter`.

Gateway có route flags Payment mặc định `false`. Chỉ bật
`ROUTE_PAYMENT_FINANCE_ENABLED=true` sau khi backfill, reconciliation và smoke
pass; tắt flag là rollback về legacy facade. Write/read nhất quán dùng Payment
primary; không có read replica cho write path.

## Backfill và đối soát

Chạy operator script `phase7-payment-backfill.ps1` với hai connection độc lập.
Script đọc legacy bằng connection riêng, ghi Payment bằng connection riêng và
ghi `payment_migration_checkpoints` cùng `payment_reconciliation_manifest`.
Mỗi checkpoint cho transaction, withdrawal và balance phải khớp count, SHA-256
checksum theo ID/row canonical và tổng tiền; settings Payment cũng có
checkpoint/manifest riêng. Script chỉ ghi `MATCH` sau khi đọc lại destination và
xác minh đủ ba điều kiện; trạng thái trước xác minh là `PENDING`. `total_revenue`
lấy đúng tổng `registrations.final_amount` của
registration `CONFIRMED` thuộc event của organizer; `platformFee`/`refund` lấy
transaction `SUCCESS` theo type; `netRevenue = totalRevenue - platformFee -
refund`; withdrawal available giữ đúng phép tính cũ
`netRevenue - PENDING/PROCESSING withdrawals`. Giá trị profile cũ cũng được
lưu ở `source_*` để biên bản chứng minh không mất dữ liệu.

Không chuyển mô hình này thành ledger, escrow hay double-entry accounting.

## Settings ownership

Payment backfill các key `finance.currency`, `finance.commissionRate`,
`finance.subscriptionPlan`, `api.stripeActive` vào `payment_settings`. V2 ghi
inventory owner cho toàn bộ key cũ: `api.sendGridActive` → Notification,
`security.*` → Auth, `branding.*` → User. Không còn bảng shared settings trong
Payment và không có key vô chủ.

## Technical debt được giữ nguyên

- Provider hiện tại chỉ là mock/sandbox; chưa có payment provider thật.
- Balance là projection/công thức hiện tại, chưa phải ledger.
- Chưa triển khai webhook, refund workflow, payout, escrow hay reconciliation
  nghiệp vụ realtime.
- Không thêm trạng thái webhook/refund/reconciliation mới trong giai đoạn này.

## Acceptance evidence

`mvn -pl payment-service test` kiểm tra context, mock contract, report artifact,
write-freeze, identity boundary và schema contract; Gateway có test route
rollback/identity riêng. PostgreSQL/Flyway round-trip test dùng Testcontainers
và tự skip khi Docker không khả dụng. Migration/backfill production vẫn phải
được chạy bằng operator script với hai connection PostgreSQL thật.
FE không nằm trong workspace backend này; vì vậy không có FE rewrite, chỉ giữ
route/JSON compatibility.
