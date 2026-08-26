# Phase 8.5 — JPA Persistence Standardization

Phase 8.5 được thực hiện sau khi commit/tag Phase 8 và phải hoàn thành trước khi bắt đầu Phase 9.

Mục tiêu của Phase 8.5 là thống nhất toàn bộ business persistence trong các microservice theo hướng JPA-first, giữ nguyên dữ liệu, schema, API contract và hành vi nghiệp vụ hiện tại.

Việc dọn dẹp database, xóa dữ liệu demo, xử lý database compatibility cũ và tạo production baseline không thuộc Phase 8.5. Các công việc đó sẽ được thực hiện trong một giai đoạn riêng sau khi hoàn tất toàn bộ quá trình chuyển đổi microservice.

## 1. Quy chuẩn kiến trúc cuối cùng

Áp dụng cho:

- Auth Service
- User Service
- Event Service
- Order Service
- Ticket Service
- Payment Service
- Notification Service
- Các microservice có persistence được phát triển sau này

### 1.1. Quy chuẩn persistence

- JPA entity đại diện cho toàn bộ business persistence.
- `JpaRepository` là repository chuẩn.
- Derived query, JPQL, Projection và Specification dùng cho truy vấn thông thường.
- PostgreSQL-specific SQL chỉ được đặt trong repository bằng `@Query(nativeQuery = true)`.
- Atomic update, upsert và state transition dùng `@Modifying`.
- Flyway là nguồn duy nhất tạo và thay đổi schema.
- Hibernate sử dụng `ddl-auto=validate`.
- Không dùng `JdbcTemplate` hoặc `NamedParameterJdbcTemplate` trong production microservices.
- Không dùng `EntityManager` trực tiếp trong controller, service, consumer hoặc publisher.
- Controller và service chỉ phụ thuộc vào repository interface hoặc application port.
- Không tạo foreign key xuyên database hoặc xuyên service.
- Mỗi service chỉ truy cập database do chính service đó sở hữu.
- Redis và Kafka không thuộc phạm vi thay đổi của Phase 8.5.

### 1.2. Native SQL

Native SQL vẫn được phép khi JPA/JPQL không đáp ứng tốt các thao tác:

- PostgreSQL `ON CONFLICT`.
- `FOR UPDATE SKIP LOCKED`.
- Atomic claim.
- Bulk update.
- Reporting query phức tạp.
- JSONB query.
- PostgreSQL-specific function.

Native SQL phải:

- Nằm trong Spring Data repository.
- Được khai báo bằng `@Query(nativeQuery = true)`.
- Có integration test PostgreSQL.
- Không xuất hiện trực tiếp trong service, consumer hoặc publisher.

### 1.3. Mục tiêu cuối Phase 8.5

- Không còn `JdbcTemplate`, `NamedParameterJdbcTemplate` hoặc `EntityManager` trong production code của các microservice mới.
- Tất cả business persistence đi qua JPA repository.
- Native SQL chỉ tồn tại sau repository boundary.
- Payment được chuyển từ JDBC-only sang JPA.
- Outbox/inbox được triển khai thống nhất.
- Legacy Monolith không nằm trong phạm vi chuyển đổi.

## 2. Phạm vi Legacy Monolith

Legacy Monolith được giữ nguyên để:

- Tham chiếu business behavior.
- Tham chiếu API contract.
- Làm nguồn backfill dữ liệu.
- Đối chiếu kết quả trước và sau cutover.
- Hỗ trợ rollback trong thời gian chuyển đổi.

Không thực hiện JPA standardization cho Legacy Monolith trong Phase 8.5.

Quy tắc áp dụng với legacy:

- Không thêm persistence feature mới.
- Không thêm JDBC/native query mới nếu không phục vụ migration hoặc rollback.
- Không refactor legacy chỉ để đồng nhất code style.
- Khi một domain đã được extract và cutover, đóng băng domain tương ứng trong legacy.
- Chỉ xóa legacy domain sau khi hết thời gian rollback an toàn.

## 3. Chuẩn Outbox/Inbox

Mỗi service tự sở hữu outbox/inbox entity và repository.

Không dùng chung:

- Database.
- Table.
- JPA entity.
- Repository implementation.

Các service chỉ dùng chung specification và contract về hành vi.

### 3.1. Outbox chuẩn

Mỗi outbox table tối thiểu gồm:

```text
event_id
event_type
aggregate_id
payload
occurred_at
published_at
attempts
last_error
```

Có thể bổ sung khi cần:

```text
correlation_id
status
next_attempt_at
claimed_at
claimed_by
dead_lettered_at
```

Quy tắc:

- Domain data và outbox event phải được ghi trong cùng một `@Transactional`.
- Outbox insert phải dùng JPA repository.
- Publisher polling thông qua JPA repository.
- Claim batch bằng native repository query và `FOR UPDATE SKIP LOCKED`.
- Không giữ database transaction mở lâu trong lúc chờ Kafka.
- Kafka delivery theo at-least-once.
- Chỉ đánh dấu `published_at` sau khi Kafka xác nhận thành công.
- Publish thất bại phải tăng `attempts` và lưu `last_error`.
- Retry và DLQ phải có quy tắc thống nhất.
- Nhiều instance publisher không được xử lý đồng thời cùng một outbox row.
- Consumer phải idempotent vì Kafka có thể giao lại event.

Ví dụ repository:

```java
public interface OutboxRepository
        extends JpaRepository<OutboxEvent, UUID> {

    @Query(value = """
        SELECT *
        FROM service_outbox
        WHERE published_at IS NULL
          AND attempts < :maxAttempts
        ORDER BY occurred_at
        FOR UPDATE SKIP LOCKED
        LIMIT :batchSize
        """, nativeQuery = true)
    List<OutboxEvent> claimBatch(
            int maxAttempts,
            int batchSize);
}
```

### 3.2. Inbox chuẩn

Inbox table tối thiểu gồm:

```text
event_id
event_type
correlation_id
delivery_count
received_at
```

Quy tắc:

- `event_id` là khóa idempotency.
- Insert inbox và business side effect nằm trong cùng transaction.
- Event đã tồn tại không được thực hiện business side effect lần thứ hai.
- Duplicate delivery có thể tăng `delivery_count`.
- Consumer chỉ acknowledge Kafka sau khi database transaction commit thành công.

Ví dụ repository:

```java
public interface InboxRepository
        extends JpaRepository<InboxEvent, UUID> {

    @Modifying
    @Query(value = """
        INSERT INTO service_inbox(
            event_id,
            event_type,
            correlation_id,
            delivery_count,
            received_at
        )
        VALUES (
            :eventId,
            :eventType,
            :correlationId,
            1,
            now()
        )
        ON CONFLICT(event_id) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(
            UUID eventId,
            String eventType,
            String correlationId);
}
```

## 4. Trình tự triển khai

### Bước 0 — Chốt Phase 8

Trước khi bắt đầu Phase 8.5:

- Review toàn bộ thay đổi Phase 8.
- Chạy full Maven reactor.
- Chạy frontend smoke test.
- Chạy frontend build.
- Validate Compose profile `core`.
- Validate Compose profile `all`.
- Kiểm tra notification-service Healthy.
- Kiểm tra gateway readiness.
- Xác nhận đủ bốn notification/broadcast route.
- Gọi notification API qua gateway bằng token thật.
- Commit Phase 8.
- Tạo tag Phase 8.

Không trộn bất kỳ refactor JPA nào vào commit Phase 8.

Commit đề xuất:

```text
feat(phase8): extract notification service and complete gateway cutover
```

Tag đề xuất:

```text
phase-8-complete
```

### Bước 1 — Persistence ADR và Guardrails

Tạo ADR chính thức quy định JPA-first.

Architectural tests phải kiểm tra:

- Cấm import `JdbcTemplate`.
- Cấm import `NamedParameterJdbcTemplate`.
- Cấm inject `EntityManager`.
- Chỉ package repository được dùng `@Query(nativeQuery = true)`.
- Service có persistence phải có Flyway.
- Hibernate phải dùng `ddl-auto=validate`.
- Không có JPA relationship/foreign key xuyên service.
- Không service nào truy cập database của service khác.
- Không thêm demo seed mới vào production Flyway migration.

Trong Phase 8.5:

- Không di chuyển seed cũ.
- Không xóa seed cũ.
- Không sửa migration cũ.
- Chỉ ngăn việc tiếp tục thêm seed demo mới.

### Bước 2 — Notification Service

Chuyển `NotificationEventService` sang JPA repository hoàn toàn:

- Di chuyển atomic inbox insert vào `InboxEventRepository`.
- Dùng `@Modifying` và native `ON CONFLICT`.
- Service chỉ gọi repository.
- Giữ nguyên `@Transactional`.
- Giữ nguyên idempotency.
- Giữ nguyên notification/email side effects.
- Loại bỏ `JdbcTemplate`.
- Xóa explicit JDBC dependency nếu không còn cần.

Kiểm thử bắt buộc:

- Event đầu tiên tạo inbox và side effect.
- Duplicate event không tạo side effect lần hai.
- Duplicate event tăng delivery count nếu contract yêu cầu.
- Exception rollback cả inbox và notification/email side effect.
- PostgreSQL native upsert hoạt động đúng.

### Bước 3 — Auth Service

Chuyển `OutboxPublisher` sang `AuthOutboxRepository`:

- Poll pending event qua repository.
- Claim batch an toàn khi có nhiều publisher.
- Update `published_at`, `attempts`, `last_error` qua repository.
- Giữ nguyên Kafka topic và payload contract.
- Giữ nguyên transaction ghi credential/user event và outbox.
- Loại bỏ `JdbcTemplate`.
- Xóa explicit JDBC dependency nếu không còn cần.

Kiểm thử bắt buộc:

- Registration và outbox nằm trong cùng transaction.
- Publish thành công cập nhật trạng thái.
- Publish thất bại tăng attempts.
- Retry hoạt động.
- Hai publisher không claim cùng một event.
- Payload Kafka không thay đổi.

### Bước 4 — User Service

Chuyển:

- `UserProfileRepositoryCustomImpl`.
- `FeedbackRepositoryCustomImpl`.

Ưu tiên theo thứ tự:

1. Derived query.
2. JPQL.
3. Interface/DTO projection.
4. Specification.
5. Native repository query khi cần PostgreSQL-specific SQL.

Inbox hiện tại cũng phải được đối chiếu với inbox contract chung:

- Atomic insert.
- Idempotency.
- Transaction boundary.
- Duplicate delivery.

Kết quả cuối:

- Không còn custom repository implementation dùng JDBC.
- Không còn `JdbcTemplate`.
- API response và pagination không thay đổi.

### Bước 5 — Event Service

Chuyển `EventRepositoryCustomImpl` sang:

- JPQL.
- Projection.
- Specification.
- Native repository query nếu cần.

Chuẩn hóa event outbox/inbox:

- Entity/repository theo contract chung.
- Claim/retry/DLQ thống nhất.
- Idempotent consumer.
- Transaction boundary rõ ràng.

Bảo toàn:

- Event ownership.
- Search/filter.
- Pagination.
- Event metrics.
- Invitation, timeline và schedule behavior.
- API contract hiện tại.

### Bước 6 — Ticket Service

Chuyển `TicketRepositoryCustomImpl` sang JPA repository.

Các thao tác atomic như issuance/upsert được giữ bằng:

- `@Modifying`.
- Native repository query.
- Database unique constraint.
- Transaction phù hợp.

Bảo toàn:

- Ticket issuance idempotency.
- QR mapping.
- Registration compatibility.
- Ticket metrics/reporting.
- Không tạo cross-service foreign key.

### Bước 7 — Order Service

Chuyển:

- `RegistrationRepositoryCustomImpl`.
- JDBC trong `InboxConsumer`.
- JDBC trong `OutboxPublisher`.
- `SampleOrderServiceImpl`.

Cách xử lý:

- Registration query chuyển sang JPQL/projection/Specification/native repository query.
- Inbox consumer dùng inbox entity/repository.
- Outbox publisher dùng outbox entity/repository.
- `SampleOrderServiceImpl` chuyển sang test fixture hoặc loại khỏi production source.
- Giữ nguyên idempotency table và behavior.
- Giữ nguyên registration/order API contract.
- Giữ nguyên ticket/event/payment integration contract.

Kiểm thử đặc biệt:

- Duplicate registration request.
- Duplicate Kafka delivery.
- Outbox retry.
- Concurrent publisher.
- Transaction rollback.
- Registration round-trip.
- External ticket reference.
- Amount/status preservation.

### Bước 8 — Payment Service

Payment là phạm vi lớn nhất và thực hiện sau cùng.

Tạo JPA entity cho:

- `PaymentTransaction`.
- `PaymentAuthorization`.
- `Withdrawal`.
- `OrganizerFinanceBalance`.
- `PaymentSetting`.
- `PaymentOutboxEvent`.

Tạo `JpaRepository` tương ứng.

Chuyển toàn bộ JDBC repository hiện tại sang JPA:

- `PaymentTransactionRepository`.
- `PaymentAuthorizationRepository`.
- `WithdrawalRepository`.
- `OrganizerFinanceBalanceRepository`.
- `PaymentSettingsRepository`.
- `PaymentOutboxRepository`.
- `PaymentOutboxPublisher`.

Nguyên tắc:

- Giữ nguyên table và column hiện tại.
- Không rename database/table/column trong Phase 8.5.
- Không tạo migration dữ liệu nếu không bắt buộc.
- Chỉ thêm Flyway migration mới nếu mapping JPA cần constraint/index/version column mới.
- Không sửa migration đã được áp dụng.
- Authorize, capture, withdrawal, balance và outbox phải có transaction boundary rõ ràng.
- Dùng optimistic hoặc pessimistic locking cho balance/withdrawal.
- Bảo vệ chống double capture và double withdrawal.
- Loại bỏ explicit `spring-boot-starter-jdbc` sau khi không còn sử dụng.

Kiểm thử đặc biệt:

- Authorize idempotency.
- Capture idempotency.
- Concurrent balance update.
- Concurrent withdrawal.
- Withdrawal rollback.
- Insufficient balance.
- Payment setting ownership.
- Payment outbox retry.
- Kafka notification payload.
- Repository round-trip với PostgreSQL.

## 5. Ngoài phạm vi Phase 8.5

Các công việc sau chưa thực hiện:

- Không xóa `orderdb`.
- Không hợp nhất `orderdb` và `order_db`.
- Không xóa database hoặc Docker volume.
- Không reset dữ liệu.
- Không xóa dữ liệu demo cũ.
- Không di chuyển seed migration cũ.
- Không squash Flyway history.
- Không tạo production baseline mới.
- Không backfill lại toàn bộ dữ liệu legacy.
- Không xóa Legacy Monolith.

Các công việc này được chuyển sang giai đoạn riêng:

```text
Final Data Cleanup & Production Baseline
```

Giai đoạn đó chỉ bắt đầu sau khi toàn bộ domain đã được chuyển đổi sang microservice và hết nhu cầu rollback về legacy.

## 6. Kiểm thử bắt buộc

Sau mỗi service:

- Unit test repository.
- Unit test service.
- PostgreSQL Testcontainers integration test.
- Flyway migration từ empty database.
- JPA schema validation.
- Repository round-trip.
- Native repository query test.
- Transaction rollback test.
- Inbox duplicate delivery test.
- Outbox retry test.
- Concurrent publisher test.
- API contract regression.
- Maven module test.

Sau mỗi nhóm service:

```powershell
mvn -pl <modules> -am test
```

Sau toàn bộ Phase 8.5:

```powershell
mvn clean test
```

Frontend:

```powershell
npm run test:phase8
npm run build
npm run lint
npm run check:api-boundary
```

Compose:

```powershell
docker compose --profile core config --quiet
docker compose --profile commerce config --quiet
docker compose --profile all config --quiet
```

Runtime:

- Tất cả service cần thiết Healthy.
- Gateway readiness UP.
- Auth login thành công.
- Notification routes hoạt động.
- Event/Order/Ticket/Payment routes hoạt động.
- Kafka producer/consumer hoạt động.
- Outbox được publish.
- Inbox dedupe hoạt động.
- Không request nào ngoài rollback route rơi nhầm về legacy.

## 7. Điều kiện hoàn thành Phase 8.5

Phase 8.5 chỉ PASS khi:

- Không còn `JdbcTemplate` trong production microservices.
- Không còn `NamedParameterJdbcTemplate`.
- Không còn `EntityManager` trực tiếp.
- Payment đã chuyển hoàn toàn sang JPA.
- Outbox/inbox sử dụng JPA entity/repository thống nhất.
- Native SQL chỉ nằm trong repository.
- Flyway tiếp tục quản lý schema.
- Tất cả service dùng `ddl-auto=validate`.
- Không sửa hoặc xóa migration cũ.
- Không làm mất hoặc reset dữ liệu hiện tại.
- API contract không thay đổi.
- Kafka event contract không thay đổi.
- Idempotency không bị suy giảm.
- PostgreSQL integration tests PASS.
- Full Maven reactor PASS.
- Frontend build/smoke/API-boundary PASS.
- Compose validation PASS.
- Runtime gateway smoke PASS.
- Legacy vẫn sẵn sàng cho tham chiếu và rollback.

## 8. Chiến lược commit

Chia commit theo phạm vi, không tạo một commit refactor khổng lồ:

```text
docs(persistence): define jpa-first persistence standard
test(architecture): enforce jpa persistence boundaries
refactor(notification): migrate inbox persistence to jpa
refactor(auth): migrate outbox publisher to jpa
refactor(user): replace jdbc custom repositories
refactor(event): standardize jpa queries and messaging persistence
refactor(ticket): migrate custom persistence to jpa
refactor(order): standardize jpa outbox inbox and registration queries
refactor(payment): migrate payment persistence to jpa
test(persistence): add postgres transaction and concurrency coverage
```

Không tạo commit dọn database trong Phase 8.5.

Commit tổng kết có thể là:

```text
refactor(phase8.5): standardize microservice persistence on jpa
```

Sau khi Phase 8.5 PASS và được commit/tag, hệ thống mới chuyển sang Phase 9.

## 9. Cách triển khai tài liệu này với Codex

### 9.1. Nguyên tắc giao việc

Không cần dán lại toàn bộ nội dung tài liệu này vào Codex ở mỗi lần làm việc. Tài liệu đã nằm trong repository nên chỉ cần yêu cầu Codex đọc đầy đủ file trước khi phân tích hoặc sửa code:

```text
Đọc đầy đủ docs/PHASE8_5_JPA_PERSISTENCE_STANDARDIZATION.md và tuân thủ tài liệu này.
```

Không giao toàn bộ Phase 8.5 trong một yêu cầu duy nhất. Thực hiện lần lượt từng bước, mỗi lần chỉ xử lý một service hoặc một phạm vi commit. Sau mỗi bước phải review diff, chạy kiểm thử và chốt kết quả trước khi chuyển sang bước kế tiếp.

Codex chỉ được commit hoặc tag khi người dùng yêu cầu rõ ràng. Việc một bước đã PASS test không tự động đồng nghĩa với việc được phép commit.

### 9.2. Chuẩn bị nhánh làm việc

Sau khi Phase 8 đã được kiểm thử, commit và tag độc lập, tạo nhánh riêng cho Phase 8.5:

```powershell
git status
git switch -c refactor/phase-8.5-jpa-standardization
```

Nếu Phase 8 chưa được commit/tag thì phải hoàn thành Bước 0 trước, không đưa thay đổi JPA vào commit Phase 8.

### 9.3. Prompt khảo sát trước khi sửa

Dùng prompt sau để Codex lập inventory và đối chiếu code hiện tại mà chưa sửa code:

```text
Đọc đầy đủ docs/PHASE8_5_JPA_PERSISTENCE_STANDARDIZATION.md.
Kiểm tra production code của các microservice và lập inventory toàn bộ JdbcTemplate,
NamedParameterJdbcTemplate, EntityManager trực tiếp, custom JDBC repository,
outbox/inbox implementation và cấu hình ddl-auto/Flyway.
Đối chiếu với Bước 1 và đưa ra danh sách file, mức độ ảnh hưởng, thứ tự chuyển đổi.
Chỉ phân tích, chưa sửa code và chưa commit.
```

### 9.4. Prompt thực hiện từng bước

Ví dụ khi thực hiện Notification Service:

```text
Đọc đầy đủ docs/PHASE8_5_JPA_PERSISTENCE_STANDARDIZATION.md.
Chỉ thực hiện Bước 2 — Notification Service.
Chuyển JDBC inbox sang JPA repository/native repository method theo tài liệu,
giữ nguyên schema, dữ liệu, API/Kafka contract, transaction và idempotency.
Không sửa migration cũ, không dọn database, không thay đổi service khác nếu không cần thiết.
Bổ sung và chạy toàn bộ kiểm thử bắt buộc cho phạm vi này.
Sau khi hoàn tất, review diff và báo cáo kết quả; chưa commit.
```

Thay `Bước 2 — Notification Service` bằng đúng bước tiếp theo trong tài liệu. Với Payment Service, nên tiếp tục chia nhỏ theo nhóm entity/repository và luồng nghiệp vụ để diff dễ review, nhưng chỉ kết luận Bước 8 hoàn thành sau khi toàn bộ Payment đã chuyển đổi và kiểm thử đạt yêu cầu.

### 9.5. Prompt review sau mỗi bước

```text
Review toàn bộ thay đổi của bước vừa thực hiện theo
docs/PHASE8_5_JPA_PERSISTENCE_STANDARDIZATION.md.
Tìm regression về transaction, locking, idempotency, API/Kafka contract,
Flyway và PostgreSQL behavior. Chạy lại test phù hợp và phân loại rõ blocker/non-blocker.
Chỉ kết luận PASS khi đáp ứng đầy đủ Definition of Done của bước; chưa commit.
```

### 9.6. Chu trình làm việc khuyến nghị

Với mỗi bước, thực hiện đúng chu trình:

1. Kiểm tra working tree và xác nhận thay đổi của bước trước đã được chốt.
2. Yêu cầu Codex đọc tài liệu và khảo sát phạm vi bước hiện tại.
3. Yêu cầu Codex triển khai đúng một bước hoặc một phần nhỏ đã xác định.
4. Review diff và kiểm tra không có thay đổi ngoài phạm vi.
5. Chạy module test, PostgreSQL integration test và các regression test liên quan.
6. Khắc phục blocker và chạy lại test.
7. Chỉ commit khi kết quả đã PASS và người dùng đã kiểm tra báo cáo.
8. Chuyển sang bước kế tiếp.

Sau Bước 8, chạy toàn bộ kiểm thử tại mục 6, runtime smoke qua gateway và đối chiếu toàn bộ mục 7 trước khi commit/tag Phase 8.5.
