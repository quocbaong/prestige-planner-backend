$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Push-Location $root

function Value-OrDefault([string]$value, [string]$defaultValue) {
    if ([string]::IsNullOrWhiteSpace($value)) { return $defaultValue }
    return $value
}

function Invoke-DatabaseProbe([string]$databaseHost, [string]$database, [string]$user, [string]$password) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    docker-compose.exe --profile all exec -T core-postgres psql "host=$databaseHost dbname=$database user=$user password=$password" -c 'select 1' 2>$null | Out-Null
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    return $code
}

function Assert-Allowed([string]$database, [string]$user, [string]$password) {
    if ((Invoke-DatabaseProbe 'localhost' $database $user $password) -ne 0) {
        throw "Expected access for $user -> core-postgres/$database"
    }
    Write-Output "PASS: $user can connect to core-postgres/$database"
}

function Assert-Denied([string]$database, [string]$user, [string]$password) {
    if ((Invoke-DatabaseProbe 'localhost' $database $user $password) -eq 0) {
        throw "Expected access denial for $user -> core-postgres/$database"
    }
    Write-Output "PASS: $user is denied on core-postgres/$database"
}

try {
    $ticketPassword = Value-OrDefault $env:TICKET_DB_PASSWORD 'local-ticket-only'
    $orderPassword = Value-OrDefault $env:ORDER_DB_PASSWORD 'local-order-only'
    $legacyPassword = Value-OrDefault $env:LEGACY_DB_PASSWORD 'local-legacy-only'
    $paymentPassword = Value-OrDefault $env:PAYMENT_DB_PASSWORD 'local-payment-only'

    Assert-Allowed 'ticket_db' 'ticket_owner' $ticketPassword
    Assert-Allowed 'order_db' 'order_owner' $orderPassword
    Assert-Denied 'order_db' 'ticket_owner' $ticketPassword
    Assert-Denied 'ticket_db' 'order_owner' $orderPassword
    Assert-Denied 'ticket_db' 'legacy_owner' $legacyPassword
    Assert-Denied 'order_db' 'legacy_owner' $legacyPassword
    Assert-Denied 'legacydb' 'order_owner' $orderPassword
    Assert-Denied 'legacydb' 'payment_owner' $paymentPassword
    Assert-Denied 'paymentdb' 'legacy_owner' $legacyPassword
    Write-Output 'PASS: Ticket, Order, legacy and Payment database ownership isolation'
} finally {
    Pop-Location
}
