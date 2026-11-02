param(
    [Parameter(Mandatory = $true)]
    [string]$RegistrationId,

    # Prints only the escrow hold id, for the admin release call in the runbook.
    [switch]$PrintHoldId
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function Invoke-Sql {
    param(
        [string]$Service,
        [string]$Database,
        [string]$User,
        [string]$Sql
    )
    $output = docker compose --project-directory $root exec -T $Service `
        psql -U $User -d $Database -tAc $Sql
    if ($LASTEXITCODE -ne 0) {
        throw "psql failed against $Service/$Database"
    }
    return ($output | Out-String).Trim()
}

$failures = New-Object System.Collections.Generic.List[string]

function Check {
    param([string]$Name, [string]$Actual, [string]$Expected)
    if ($Actual -eq $Expected) {
        Write-Host ("PASS  {0,-28} {1}" -f $Name, $Actual) -ForegroundColor Green
    }
    else {
        Write-Host ("FAIL  {0,-28} expected '{1}', got '{2}'" -f $Name, $Expected, $Actual) -ForegroundColor Red
        $failures.Add($Name)
    }
}

$registration = "'$RegistrationId'"

$authorizationStatus = Invoke-Sql payment-postgres payment_db payment_owner `
    "select status from payment_authorizations where registration_id=$registration"
$webhookOutcome = Invoke-Sql payment-postgres payment_db payment_owner `
    "select outcome from webhook_events w where w.provider='PAYOS' and w.order_code=(select provider_order_code from payment_authorizations where registration_id=$registration) order by received_at desc limit 1"
$captureEntries = Invoke-Sql payment-postgres payment_db payment_owner `
    "select count(*) from journal_entries where entry_type='CAPTURE' and reference_id=$registration"
$transactionStatus = Invoke-Sql payment-postgres payment_db payment_owner `
    "select status from transactions where registration_id=$registration and type='TICKET_SALE'"
$escrowStatus = Invoke-Sql payment-postgres payment_db payment_owner `
    "select status from escrow_holds where registration_id=$registration"
$holdId = Invoke-Sql payment-postgres payment_db payment_owner `
    "select id from escrow_holds where registration_id=$registration"
$organizerId = Invoke-Sql payment-postgres payment_db payment_owner `
    "select organizer_id from escrow_holds where registration_id=$registration"
$balance = if ($organizerId) {
    Invoke-Sql payment-postgres payment_db payment_owner `
        "select coalesce(available_balance,0) || ' available / ' || coalesce(total_revenue,0) || ' revenue' from organizer_finance_balances where organizer_id='$organizerId'"
}
else { '' }
$orderStatus = Invoke-Sql core-postgres order_db core_owner `
    "select status from registrations where id=$registration"
$activeTickets = Invoke-Sql core-postgres ticket_db core_owner `
    "select count(*) from tickets where registration_id=$registration and status='ACTIVE'"

if ($PrintHoldId) {
    Write-Output $holdId
    exit 0
}

Check 'authorization status' $authorizationStatus 'SUCCEEDED'
Check 'webhook outcome' $webhookOutcome 'ACCEPTED'
Check 'capture journal entries' $captureEntries '1'
Check 'transaction status' $transactionStatus 'SUCCESS'
if ($escrowStatus -eq 'HELD' -or $escrowStatus -eq 'RELEASED') {
    Write-Host ("PASS  {0,-28} {1}" -f 'escrow status', $escrowStatus) -ForegroundColor Green
}
else {
    Write-Host ("FAIL  escrow status expected HELD or RELEASED, got '{0}'" -f $escrowStatus) -ForegroundColor Red
    $failures.Add('escrow status')
}
Check 'order registration status' $orderStatus 'CONFIRMED'
if ([int]$activeTickets -gt 0) {
    Write-Host ("PASS  {0,-28} {1}" -f 'active tickets', $activeTickets) -ForegroundColor Green
}
else {
    Write-Host ("FAIL  active tickets expected at least 1, got '{0}'" -f $activeTickets) -ForegroundColor Red
    $failures.Add('active tickets')
}

Write-Host ("INFO  escrow hold {0}" -f $holdId)
Write-Host ("INFO  organizer balance {0}" -f $(if ($balance) { $balance } else { 'no balance row yet' }))

if ($failures.Count -gt 0) {
    Write-Host ("`n{0} check(s) failed: {1}" -f $failures.Count, ($failures -join ', ')) -ForegroundColor Red
    exit 1
}

Write-Host "`nPayment flow verified for registration $RegistrationId" -ForegroundColor Green
