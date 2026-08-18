$ErrorActionPreference = 'Stop'
$required = @(
  'CORE_DB_WRITE_URL','CORE_DB_READ_URL','CORE_DB_USERNAME','CORE_DB_PASSWORD',
  'PAYMENT_DB_WRITE_URL','PAYMENT_DB_READ_URL','PAYMENT_DB_USERNAME','PAYMENT_DB_PASSWORD',
  'KAFKA_BOOTSTRAP_SERVERS','KAFKA_SECURITY_PROTOCOL','REDIS_URL','MEDIA_BUCKET',
  'MANAGEMENT_OTLP_TRACING_ENDPOINT')
$missing = @($required | Where-Object { [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_)) })
if ($missing.Count -gt 0) {
  Write-Output ('FAIL: missing production secret/config injection: ' + ($missing -join ', '))
  exit 12
}
Write-Output 'PASS: production config has secret-store-injected values (values are not printed)'
