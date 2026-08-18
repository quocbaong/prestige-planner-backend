$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Push-Location $root

function Value-OrDefault([string]$value, [string]$defaultValue) {
    if ([string]::IsNullOrWhiteSpace($value)) { return $defaultValue }
    return $value
}

function Assert-Denied([string]$service, [string]$user, [string]$database, [string]$password) {
    $previousErrorPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    docker-compose.exe --profile all exec -T $service `
        psql "host=localhost dbname=$database user=$user password=$password" -c 'select 1' 2>$null | Out-Null
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorPreference
    if ($exitCode -eq 0) { throw "Expected access denial for $user -> $service/$database" }
    Write-Output "PASS: $user is denied on $service/$database"
}

try {
    Assert-Denied 'core-postgres' 'payment_owner' 'legacydb' `
        (Value-OrDefault $env:PAYMENT_DB_PASSWORD 'local-payment-only')
    Assert-Denied 'core-postgres' 'legacy_owner' 'orderdb' `
        (Value-OrDefault $env:LEGACY_DB_PASSWORD 'local-legacy-only')
    Assert-Denied 'core-postgres' 'order_owner' 'legacydb' `
        (Value-OrDefault $env:ORDER_DB_PASSWORD 'local-order-only')
    Assert-Denied 'payment-postgres' 'legacy_owner' 'paymentdb' `
        (Value-OrDefault $env:LEGACY_DB_PASSWORD 'local-legacy-only')
    Write-Output 'PASS: database ownership isolation'
} finally {
    Pop-Location
}
