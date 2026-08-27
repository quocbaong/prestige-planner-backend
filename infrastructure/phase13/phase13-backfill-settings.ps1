param(
    [string]$LegacyUrl = $env:PHASE13_LEGACY_DATABASE_URL,
    [string]$AuthUrl = $env:PHASE13_AUTH_DATABASE_URL,
    [string]$UserUrl = $env:PHASE13_USER_DATABASE_URL,
    [string]$NotificationUrl = $env:PHASE13_NOTIFICATION_DATABASE_URL,
    [string]$ApprovedChangeId,
    [switch]$ConfirmBackfill
)

$ErrorActionPreference = 'Stop'
if (!$ConfirmBackfill -or [string]::IsNullOrWhiteSpace($ApprovedChangeId)) {
    Write-Output 'NOT EXECUTED: settings backfill requires -ConfirmBackfill and -ApprovedChangeId from the authorized change record.'
    exit 12
}
$connections = @($LegacyUrl, $AuthUrl, $UserUrl, $NotificationUrl)
if (@($connections | Where-Object { [string]::IsNullOrWhiteSpace($_) }).Count -gt 0) {
    Write-Output 'NOT EXECUTED: legacy/auth/user/notification database URL injection is incomplete.'
    exit 12
}
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) {
    Write-Output 'NOT EXECUTED: psql is not available.'
    exit 12
}

function Read-Setting([string]$key) {
    $value = & psql --dbname=$LegacyUrl -X -q -A -t -v ON_ERROR_STOP=1 `
        -v setting_key=$key `
        -c "BEGIN TRANSACTION READ ONLY; SELECT setting_value FROM system_settings WHERE setting_key=:'setting_key'; COMMIT;" 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Legacy setting read failed; connection details are redacted.' }
    return @($value | Where-Object { $_ -notin @('BEGIN','COMMIT') -and $_ -ne '' })[-1]
}

function Write-Setting([string]$url, [string]$table, [string]$key, [string]$value) {
    & psql --dbname=$url -X -q -v ON_ERROR_STOP=1 `
        -v setting_key=$key -v setting_value=$value `
        -c "BEGIN; INSERT INTO $table(setting_key,setting_value,updated_at) VALUES(:'setting_key',:'setting_value',now()) ON CONFLICT(setting_key) DO UPDATE SET setting_value=excluded.setting_value,updated_at=now(); COMMIT;" 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Destination setting write failed; connection details and values are redacted.' }
}

$ownership = @(
    @{url=$AuthUrl; table='auth_security_settings'; keys=@('security.twoFactorEnabled','security.sessionTimeout','security.minPasswordLength')},
    @{url=$UserUrl; table='branding_settings'; keys=@('branding.primaryColor','branding.fontFamily','branding.logoUrl')},
    @{url=$NotificationUrl; table='notification_settings'; keys=@('api.sendGridActive')}
)
foreach ($owner in $ownership) {
    foreach ($key in $owner.keys) {
        $value = Read-Setting $key
        if ($null -eq $value) { throw "Required legacy setting is absent: $key" }
        Write-Setting $owner.url $owner.table $key $value
    }
}
Write-Output "PASS: seven owner settings backfilled under approved change $ApprovedChangeId; values were not logged. Run read-only reconciliation before any writer decision."
