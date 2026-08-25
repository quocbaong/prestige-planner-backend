Đúng quy trình là chạy theo 4 bước dưới đây. Các lệnh được thực hiện trong PowerShell tại:

cd D:\prestige-planner\prestige-planner-backend

Không chạy docker compose down -v, vì tùy chọn -v sẽ xóa dữ liệu PostgreSQL.

## 1. Khởi động stack và kiểm tra database

Khởi động toàn bộ local stack:

```powershell
$env:ROUTE_PAYMENT_MOCK_ENABLED = 'true'
$env:ROUTE_PAYMENT_FINANCE_ENABLED = 'false'

docker compose --profile all up -d --build
docker compose --profile all ps
```

Đợi các service cần thiết healthy:

```powershell
docker compose --profile all ps gateway-service legacy-monolith order-service payment-service
docker compose --profile all ps core-postgres payment-postgres
```

Nếu không chắc tên container legacy database có phải core-postgres hay không:

```powershell
docker compose --profile all config --services |
    Select-String 'postgres'
```

Các bước bên dưới giả định:

- Legacy database service: core-postgres
- Payment database service: payment-postgres

Kiểm tra Flyway Payment đã tạo bảng:

```powershell
docker compose exec -T payment-postgres sh -lc 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "\dt"'
```

Bạn cần thấy các bảng:

- transactions
- withdrawal_requests
- organizer_finance_balances
- payment_settings
- payment_migration_checkpoints
- payment_reconciliation_manifest

## 2. Tạo connection URL cho backfill

Lấy thông tin database từ Docker Compose:

```powershell
$legacyService = 'core-postgres'
$paymentService = 'payment-postgres'

$legacyPort = ((docker compose port $legacyService 5432).Trim() -split ':')[-1]
$paymentPort = ((docker compose port $paymentService 5432).Trim() -split ':')[-1]

$legacyDb = (docker compose exec -T $legacyService printenv POSTGRES_DB).Trim()
$legacyUser = (docker compose exec -T $legacyService printenv POSTGRES_USER).Trim()
$legacyPassword = (docker compose exec -T $legacyService printenv POSTGRES_PASSWORD).Trim()

$paymentDb = (docker compose exec -T $paymentService printenv POSTGRES_DB).Trim()
$paymentUser = (docker compose exec -T $paymentService printenv POSTGRES_USER).Trim()
$paymentPassword = (docker compose exec -T $paymentService printenv POSTGRES_PASSWORD).Trim()

$legacyUrl = "postgresql://${legacyUser}:${legacyPassword}@localhost:${legacyPort}/${legacyDb}"
$paymentUrl = "postgresql://${paymentUser}:${paymentPassword}@localhost:${paymentPort}/${paymentDb}"
```

Kiểm tra các biến đã được lấy, không in password:

```powershell
[pscustomobject]@{
    LegacyDatabase = $legacyDb
    LegacyUser = $legacyUser
    LegacyPort = $legacyPort
    PaymentDatabase = $paymentDb
    PaymentUser = $paymentUser
    PaymentPort = $paymentPort
}
```

Kiểm tra kết nối trực tiếp:

```powershell
psql $legacyUrl -c 'SELECT current_database(), current_user;'
psql $paymentUrl -c 'SELECT current_database(), current_user;'
```

Cả hai lệnh phải thành công.

Nếu PowerShell báo không tìm thấy psql, thêm PostgreSQL vào PATH:

```powershell
$env:Path = "C:\Program Files\PostgreSQL\18\bin;$env:Path"
psql --version
```

## 3. Chạy backfill

### 3.1. Dừng các writer trong thời gian backfill

Đối với môi trường local, cách chắc chắn nhất là tạm dừng các service có thể ghi dữ liệu:

```powershell
docker compose stop gateway-service legacy-monolith order-service payment-service
```

Không dừng hai PostgreSQL container.

Kiểm tra database vẫn hoạt động:

```powershell
docker compose ps core-postgres payment-postgres
```

### 3.2. Chạy dry-run trước

```powershell
.\phase7-payment-backfill.ps1 `
    -LegacyUrl $legacyUrl `
    -PaymentUrl $paymentUrl
```

Dry-run không ghi dữ liệu. Kết quả dự kiến là JSON tương tự:

```json
{
  "mode": "DRY_RUN",
  "transactions": 10,
  "withdrawals": 3,
  "balances": 2,
  "settings": 4,
  "transactionChecksum": "...",
  "withdrawalChecksum": "...",
  "balanceChecksum": "...",
  "settingsChecksum": "..."
}
```

Không tiếp tục nếu dry-run có:

- Lỗi kết nối.
- Lỗi bảng không tồn tại.
- Lỗi parse dữ liệu.
- Count bất thường, ví dụ legacy có withdrawal nhưng dry-run báo 0.

### 3.3. Chạy apply thật

Nếu dry-run hợp lệ:

```powershell
.\phase7-payment-backfill.ps1 `
    -LegacyUrl $legacyUrl `
    -PaymentUrl $paymentUrl `
    -Apply `
    -Confirm
```

Kết quả thành công phải có:

```text
PASS: Payment backfill applied
```

Script sẽ:

- Copy transactions.
- Copy withdrawal_requests.
- Tính lại balance projection.
- Copy bốn Payment settings.
- Đọc lại dữ liệu destination.
- So sánh count, checksum và tổng tiền.
- Chỉ ghi MATCH sau khi tất cả kiểm tra thành công.

## 4. Xác nhận bốn checkpoint đều MATCH

Chạy query:

```powershell
docker compose exec -T payment-postgres sh -lc 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -P pager=off -c "SELECT checkpoint_key, source_count, destination_count, source_checksum = destination_checksum AS checksum_match, source_total, destination_total, status, captured_at FROM payment_migration_checkpoints ORDER BY checkpoint_key;"'
```

Kết quả phải có đúng bốn checkpoint:

```text
balances       | ... | ... | t | ... | ... | MATCH
settings       | ... | ... | t |   0 |   0 | MATCH
transactions   | ... | ... | t | ... | ... | MATCH
withdrawals    | ... | ... | t | ... | ... | MATCH
```

Kiểm tra tự động không còn checkpoint lỗi:

```powershell
docker compose exec -T payment-postgres sh -lc 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "SELECT COUNT(*) FROM payment_migration_checkpoints WHERE checkpoint_key IN ('"'"'transactions'"'"','"'"'withdrawals'"'"','"'"'balances'"'"','"'"'settings'"'"') AND (status <> '"'"'MATCH'"'"' OR source_count <> destination_count OR source_checksum <> destination_checksum OR source_total <> destination_total);"'
```

Kết quả bắt buộc:

```text
0
```

Kiểm tra số checkpoint MATCH:

```powershell
docker compose exec -T payment-postgres sh -lc 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "SELECT COUNT(*) FROM payment_migration_checkpoints WHERE checkpoint_key IN ('"'"'transactions'"'"','"'"'withdrawals'"'"','"'"'balances'"'"','"'"'settings'"'"') AND status = '"'"'MATCH'"'"';"'
```

Kết quả bắt buộc:

```text
4
```

Kiểm tra reconciliation manifest:

```powershell
docker compose exec -T payment-postgres sh -lc 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -P pager=off -c "SELECT checkpoint_key, source_count, destination_count, status, created_at FROM payment_reconciliation_manifest ORDER BY created_at DESC;"'
```

## 5. Khởi động lại service

Bật mock route nhưng chưa bật finance cutover:

```powershell
$env:ROUTE_PAYMENT_MOCK_ENABLED = 'true'
$env:ROUTE_PAYMENT_FINANCE_ENABLED = 'false'

docker compose --profile all up -d `
    legacy-monolith `
    payment-service `
    order-service `
    gateway-service
```

Đợi service healthy:

```powershell
docker compose ps gateway-service legacy-monolith order-service payment-service
```

Kiểm tra readiness:

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health/readiness
```

## 6. Smoke test mock payment qua Gateway

Tạo registration ID giả:

```powershell
$registrationId = [guid]::NewGuid()
$mockUrl = "http://localhost:8080/api/v1/test/payment-mock-ui?regId=$registrationId"

$mockResponse = Invoke-WebRequest -UseBasicParsing $mockUrl
```

Kiểm tra:

```powershell
$mockResponse.StatusCode
$mockResponse.Content
```

Điều kiện PASS:

```powershell
if (
    $mockResponse.StatusCode -eq 200 -and
    $mockResponse.Content -match [regex]::Escape($registrationId.ToString()) -and
    $mockResponse.Content -match 'Mock payment'
) {
    Write-Host 'PASS: mock payment UI is served through Gateway' -ForegroundColor Green
} else {
    throw 'FAIL: mock payment UI Gateway smoke failed'
}
```

Bạn cũng có thể mở trực tiếp URL $mockUrl trên trình duyệt:

```powershell
Start-Process $mockUrl
```

## 7. Kiểm tra finance route trước cutover

Khi finance flag đang false, route Payment Finance không được xuất hiện:

```powershell
$routes = Invoke-RestMethod http://localhost:8080/actuator/gateway/routes
$routes.id | Where-Object { $_ -like 'payment-service-*' }
```

Lúc này có thể thấy:

```text
payment-service-mock-ui
```

Nhưng không được thấy:

```text
payment-service-organizer-finance
payment-service-admin-finance
payment-service-organizer-dashboard-revenue
```

## 8. Bật finance cutover

Feature flag chỉ được đọc khi Gateway khởi động, nên cần recreate Gateway:

```powershell
$env:ROUTE_PAYMENT_MOCK_ENABLED = 'true'
$env:ROUTE_PAYMENT_FINANCE_ENABLED = 'true'

docker compose --profile all up -d `
    --no-deps `
    --force-recreate `
    gateway-service
```

Đợi readiness:

```powershell
do {
    Start-Sleep -Seconds 2
    try {
        $health = Invoke-RestMethod http://localhost:8080/actuator/health/readiness
    } catch {
        $health = $null
    }
} until ($health.status -eq 'UP')

$health
```

Kiểm tra route đã được bật:

```powershell
$routes = Invoke-RestMethod http://localhost:8080/actuator/gateway/routes

$routes |
    Where-Object { $_.route_id -like 'payment-service-*' -or $_.id -like 'payment-service-*' } |
    ConvertTo-Json -Depth 8
```

Hoặc kiểm tra trực tiếp JSON:

```powershell
$routeJson = Invoke-WebRequest -UseBasicParsing http://localhost:8080/actuator/gateway/routes |
    Select-Object -ExpandProperty Content

@(
    'payment-service-organizer-finance',
    'payment-service-organizer-financial-report',
    'payment-service-organizer-dashboard-finance',
    'payment-service-organizer-dashboard-revenue',
    'payment-service-admin-finance',
    'payment-service-admin-dashboard-finance',
    'payment-service-admin-payment-settings'
) | ForEach-Object {
    if ($routeJson -notmatch [regex]::Escape($_)) {
        throw "FAIL: Payment route missing after cutover: $_"
    }
}

Write-Host 'PASS: Payment Finance routes enabled' -ForegroundColor Green
```

## 9. Smoke finance endpoint

Endpoint organizer cần JWT có role ORGANIZER.

Gán access token từ tài khoản organizer:

```powershell
$token = '<ORGANIZER_ACCESS_TOKEN>'
$headers = @{
    Authorization = "Bearer $token"
}
```

Gọi Finance qua Gateway:

```powershell
$overview = Invoke-RestMethod `
    -Method Get `
    -Uri 'http://localhost:8080/api/v1/organizer/finance/overview' `
    -Headers $headers

$overview | ConvertTo-Json -Depth 10
```

Điều kiện PASS: HTTP 200 và response có các field:

- totalRevenue
- platformFee
- refund
- netRevenue
- availableBalance
- pendingWithdrawals

Kiểm tra transaction và withdrawal:

```powershell
Invoke-RestMethod `
    -Method Get `
    -Uri 'http://localhost:8080/api/v1/organizer/finance/transactions' `
    -Headers $headers |
    ConvertTo-Json -Depth 10

Invoke-RestMethod `
    -Method Get `
    -Uri 'http://localhost:8080/api/v1/organizer/finance/withdrawals' `
    -Headers $headers |
    ConvertTo-Json -Depth 10
```

Kiểm tra dashboard Payment:

```powershell
Invoke-RestMethod `
    -Method Get `
    -Uri 'http://localhost:8080/api/v1/organizer/dashboard/revenue?groupBy=month' `
    -Headers $headers |
    ConvertTo-Json -Depth 10
```

Không cần tạo withdrawal mới trong smoke vì đó là thao tác ghi dữ liệu nghiệp vụ.

## 10. Kiểm tra rollback

Tắt finance flag và recreate riêng Gateway:

```powershell
$env:ROUTE_PAYMENT_FINANCE_ENABLED = 'false'
$env:ROUTE_PAYMENT_MOCK_ENABLED = 'true'

docker compose --profile all up -d `
    --no-deps `
    --force-recreate `
    gateway-service
```

Đợi Gateway healthy:

```powershell
do {
    Start-Sleep -Seconds 2
    try {
        $health = Invoke-RestMethod http://localhost:8080/actuator/health/readiness
    } catch {
        $health = $null
    }
} until ($health.status -eq 'UP')
```

Xác nhận Payment Finance route đã biến mất:

```powershell
$routeJson = Invoke-WebRequest -UseBasicParsing http://localhost:8080/actuator/gateway/routes |
    Select-Object -ExpandProperty Content

if ($routeJson -match 'payment-service-organizer-finance') {
    throw 'FAIL: Payment Finance route remains enabled after rollback'
}

if ($routeJson -notmatch 'legacy-api-v1') {
    throw 'FAIL: legacy fallback route is missing'
}

Write-Host 'PASS: finance route rolled back to legacy fallback' -ForegroundColor Green
```

Gọi lại endpoint finance bằng cùng token:

```powershell
$rollbackOverview = Invoke-RestMethod `
    -Method Get `
    -Uri 'http://localhost:8080/api/v1/organizer/finance/overview' `
    -Headers $headers

$rollbackOverview | ConvertTo-Json -Depth 10
```

Nếu trả HTTP 200 thì Gateway đã chuyển lại về legacy route thành công.

Mock UI vẫn phải chạy vì dùng flag độc lập:

```powershell
Invoke-WebRequest -UseBasicParsing $mockUrl |
    Select-Object StatusCode
```

Kết quả phải là 200.

## Tiêu chí chốt 100%

Giai đoạn 7 có thể chốt khi tất cả đều đạt:

- Payment test: 18 run, 0 fail, 0 error, 0 skip.
- Backfill apply báo PASS.
- Có đúng 4 checkpoint và tất cả đều MATCH.
- Count, checksum và tổng tiền đều khớp.
- Mock payment UI qua Gateway trả HTTP 200.
- Bật finance flag làm các Payment route xuất hiện.
- Finance API qua Gateway trả HTTP 200.
- Tắt finance flag làm Payment Finance route biến mất.
- Legacy fallback vẫn trả HTTP 200 sau rollback.
