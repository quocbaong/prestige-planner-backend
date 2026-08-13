# Phase 0 runtime smoke test cases

## 1. Điều kiện chạy

- PostgreSQL và Redis đang hoạt động.
- Backend chạy tại `http://localhost:8080`.
- Frontend chạy tại `http://localhost:5173` cho phần UI.
- Database đã chạy Flyway V1–V20 và có fixture `seed2026.sql` hoặc dữ liệu test tương đương.
- Có tài khoản Organizer, Attendee và Admin trong seed/fixture; controller không được tự tạo user.
- Không ghi password, token, OTP hoặc secret vào tài liệu/Git.

Thiết lập credential cho script bằng biến môi trường:

```powershell
$env:SMOKE_ORGANIZER_EMAIL='<organizer-test-email>'
$env:SMOKE_ORGANIZER_PASSWORD='<organizer-test-password>'
$env:SMOKE_ATTENDEE_EMAIL='<attendee-test-email>'
$env:SMOKE_ATTENDEE_PASSWORD='<attendee-test-password>'
```

Export OpenAPI runtime trước khi test:

```powershell
.\tools\export-openapi.ps1
```

Kết quả cần đạt: tạo được `docs/openapi/monolith-runtime-as-is.json`; script in path count và SHA-256; JSON có `openapi`, `paths`, schema và các route đại diện.

Chạy phần smoke tự động cơ bản:

```powershell
.\docs\phase-0\phase-0-smoke-test.ps1
```

Kết quả cần đạt: exit code `0` và có dòng `PASS`.

## 2. Test case runtime

### SMOKE-01 — Đăng nhập theo role

Thao tác: đăng nhập bằng Organizer, Attendee và Admin.

Kết quả cần đạt:

- HTTP `200`, có access/refresh token và role đúng.
- Không lộ password hash, OTP hoặc secret.
- Token của role này không có quyền của role khác.

### SMOKE-02 — Authorization Organizer

Thao tác:

1. Gọi `GET /api/v1/organizer/events` không token.
2. Gọi bằng Attendee token.
3. Gọi bằng Organizer token.

Kết quả cần đạt:

- Lần lượt nhận `401`, `403`, `200`.
- Error body có `code`, `message`, `correlationId`, `details`.
- Không xuất hiện user mới trong database sau request lỗi.

### SMOKE-03 — Public Event

Thao tác: gọi listing, mở detail theo slug, đọc schedule/timeline nếu có.

Kết quả cần đạt:

- HTTP `200`.
- UUID, slug, status nhất quán giữa listing và detail.
- Timestamp đúng contract ISO-8601.

### SMOKE-04 — Organizer tạo Event

Thao tác:

1. Organizer tạo Event test với title/slug có hậu tố timestamp.
2. Đọc lại detail và danh sách Organizer.
3. Thử truy cập bằng user không sở hữu nếu có fixture phù hợp.

Kết quả cần đạt:

- Tạo và đọc lại thành công; UUID không đổi.
- Event thuộc đúng Organizer.
- User không sở hữu không được sửa Event.

Ghi lại `eventId`.

### SMOKE-05 — Ticket type

Thao tác: Organizer tạo và đọc ticket type cho `eventId`.

Kết quả cần đạt: giá, số lượng, trạng thái bán và liên kết Event khớp request. Ghi lại `ticketTypeId`.

### SMOKE-06 — Registration và Payment mock

Thao tác:

1. Attendee đăng ký Event bằng ticket type test.
2. Xác nhận registration bằng flow Payment mock hiện tại.
3. Đọc lại registration từ Attendee và Organizer.

Kết quả cần đạt:

- Registration đúng Attendee/Event/ticket type.
- Payment mock và trạng thái xác nhận đúng hành vi hiện tại.
- Organizer thấy registration; không có transaction/registration ngoài dự kiến.

Ghi lại `registrationId` và Ticket được phát hành.

### SMOKE-07 — Ticket và QR tĩnh

Thao tác: mở vé/QR của registration vừa xác nhận, reload và đọc lại.

Kết quả cần đạt:

- Ticket thuộc đúng Attendee/registration.
- Ticket code/status ổn định.
- QR tĩnh hiển thị và liên kết đúng Ticket.
- Không yêu cầu Dynamic QR trong Giai đoạn 0.

### SMOKE-08 — Finance và Withdrawal

Thao tác:

1. Organizer đọc Finance overview và transaction list.
2. Đối chiếu transaction của registration test nếu flow hiện tại sinh transaction.
3. Nếu đủ số dư test thì tạo withdrawal; nếu không, kiểm tra validation từ chối.

Kết quả cần đạt:

- Overview/list trả `200`, amount/currency hợp lệ theo dữ liệu hiện tại.
- Withdrawal hợp lệ được tạo, hoặc lỗi nghiệp vụ trả `4xx` theo error contract; không trả `500`.

### SMOKE-09 — Notification

Thao tác: đọc Notification, mark read và read-all bằng Attendee.

Kết quả cần đạt:

- Chỉ thấy Notification của user hiện tại.
- Read state còn đúng sau reload.
- Thao tác đọc không tạo Notification trùng.

### SMOKE-10 — Admin và system settings

Thao tác:

1. Gọi Admin dashboard/feedback bằng Attendee hoặc Organizer token.
2. Gọi lại bằng Admin token.
3. Đọc `/api/v1/admin/settings`.

Kết quả cần đạt:

- Non-Admin bị từ chối; Admin nhận `200`.
- Settings response có đủ 11 field thuộc Finance, API integration, Security và Branding.
- Nếu test ghi settings thì phải snapshot và khôi phục giá trị cũ.

### SMOKE-11 — Report export

Thao tác: Organizer tải Event report và Financial report theo format hiện hỗ trợ.

Kết quả cần đạt:

- HTTP `200`, content type/tên file phù hợp.
- File lớn hơn 0 byte, mở được và không phải HTML/error body giả dạng XLSX/PDF.

Nếu thiếu fixture, có thể ghi `BLOCKED`, nhưng vẫn phải kiểm tra authorization và error contract.

### SMOKE-12 — Frontend regression

Thao tác: dùng Web lặp lại các flow Event, registration, Ticket/QR, Finance và Notification; theo dõi Network/console.

Kết quả cần đạt:

- Không có JavaScript error làm dừng flow.
- Không có `401/403/5xx` ngoài tình huống test chủ ý.
- Success/error vẫn hiển thị theo UX hiện tại.
- Refresh trang không làm mất session ngoài contract hiện tại.

## 3. Biên bản kết quả

| Test case | PASS/FAIL/BLOCKED | Evidence | Ghi chú |
|---|---|---|---|
| SMOKE-01 | PASS |  |  |
| SMOKE-02 | PASS |  |  |
| SMOKE-03 | PASS |  |  |
| SMOKE-04 | PASS |  |  |
| SMOKE-05 | PASS |  |  |
| SMOKE-06 | PASS |  |  |
| SMOKE-07 | PASS |  |  |
| SMOKE-08 | PASS |  |  |
| SMOKE-09 | PASS |  |  |
| SMOKE-10 | PASS |  |  |
| SMOKE-11 | BLOCKED |  |  |
| SMOKE-12 | PASS |  |  |

Evidence có thể là response JSON đã redact, ảnh màn hình, file export, database count trước/sau hoặc log có correlation ID.

Runtime gate đạt khi `SMOKE-01` đến `SMOKE-10` và `SMOKE-12` PASS. `SMOKE-11` được phép BLOCKED do fixture nếu authorization và error contract đã được xác nhận.
