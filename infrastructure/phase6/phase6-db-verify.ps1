param(
    [Parameter(Mandatory=$true)][string]$TicketUrl,
    [Parameter(Mandatory=$true)][string]$OrderUrl,
    [Parameter(Mandatory=$true)][string]$TicketCrossDatabaseUrl,
    [Parameter(Mandatory=$true)][string]$OrderCrossDatabaseUrl
)

$ErrorActionPreference = 'Stop'

function Invoke-Sql([string]$url, [string]$sql) {
    $result = & psql $url -At -v ON_ERROR_STOP=1 -c $sql
    if ($LASTEXITCODE -ne 0) { throw "psql failed for $url" }
    return ($result -join ([Environment]::NewLine)).Trim()
}

function Assert-Allowed([string]$name, [string]$url) {
    $null = Invoke-Sql $url 'select 1'
    Write-Output "PASS: $name can connect"
}

function Assert-Denied([string]$name, [string]$url) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & psql $url -At -c 'select 1' 2>$null | Out-Null
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    if ($code -eq 0) { throw "Expected database access denial for $name" }
    Write-Output "PASS: $name is denied"
}

Assert-Allowed 'Ticket Service -> ticket_db' $TicketUrl
Assert-Allowed 'Order Service -> order_db' $OrderUrl
Assert-Denied 'Ticket Service -> order_db' $TicketCrossDatabaseUrl
Assert-Denied 'Order Service -> ticket_db' $OrderCrossDatabaseUrl

$ticketHistory = Invoke-Sql $TicketUrl "select count(*) from flyway_schema_history where success and version in ('1','2','3','4','5')"
$orderHistory = Invoke-Sql $OrderUrl "select count(*) from flyway_schema_history where success and version in ('1','2','3','4')"
if ($ticketHistory -ne '5') { throw "Ticket Flyway history mismatch: $ticketHistory" }
if ($orderHistory -ne '4') { throw "Order Flyway history mismatch: $orderHistory" }

$ticketTables = Invoke-Sql $TicketUrl "select count(*) from information_schema.tables where table_schema='public' and table_name in ('ticket_types','tickets','qr_codes','migration_checkpoint','phase6_id_mapping','ticket_issuance')"
$orderTables = Invoke-Sql $OrderUrl "select count(*) from information_schema.tables where table_schema='public' and table_name in ('registrations','registration_items','migration_checkpoint','phase6_id_mapping','order_idempotency')"
if ($ticketTables -ne '6') { throw "Ticket schema table mismatch: $ticketTables" }
if ($orderTables -ne '5') { throw "Order schema table mismatch: $orderTables" }

$ticketForeignKeys = Invoke-Sql $TicketUrl "select count(*) from information_schema.table_constraints where table_schema='public' and constraint_type='FOREIGN KEY'"
$orderForeignKeys = Invoke-Sql $OrderUrl "select count(*) from information_schema.table_constraints where table_schema='public' and constraint_type='FOREIGN KEY'"
if ($ticketForeignKeys -ne '2') { throw "Ticket FK boundary mismatch: $ticketForeignKeys" }
if ($orderForeignKeys -ne '2') { throw "Order FK boundary mismatch: $orderForeignKeys" }

$requiredOrderMigration = Invoke-Sql $OrderUrl "select count(*) from flyway_schema_history where success and version='4' and description='order idempotency'"
if ($requiredOrderMigration -ne '1') { throw 'Order V4__order_idempotency migration is missing' }
$requiredOrderTable = Invoke-Sql $OrderUrl "select count(*) from information_schema.tables where table_schema='public' and table_name='order_idempotency'"
if ($requiredOrderTable -ne '1') { throw 'order_idempotency table is missing' }
$requiredOrderConstraints = Invoke-Sql $OrderUrl "select count(*) from information_schema.table_constraints where table_schema='public' and table_name='order_idempotency' and constraint_name in ('pk_order_idempotency','chk_order_idempotency_status')"
if ($requiredOrderConstraints -ne '2') { throw "order_idempotency constraints missing: $requiredOrderConstraints" }
$requiredRegistrationConstraints = Invoke-Sql $OrderUrl "select count(*) from information_schema.table_constraints where table_schema='public' and table_name in ('registrations','registration_items') and constraint_name in ('uq_registration_event_attendee','uq_registration_item_type','chk_registration_status')"
if ($requiredRegistrationConstraints -ne '3') { throw "Registration constraints missing: $requiredRegistrationConstraints" }

$ticketMismatches = Invoke-Sql $TicketUrl "select count(*) from migration_checkpoint where status <> 'MATCH'"
$orderMismatches = Invoke-Sql $OrderUrl "select count(*) from migration_checkpoint where status <> 'MATCH'"
$ticketCheckpointCount = Invoke-Sql $TicketUrl "select count(*) from migration_checkpoint"
$orderCheckpointCount = Invoke-Sql $OrderUrl "select count(*) from migration_checkpoint"
if ($ticketCheckpointCount -eq '0' -or $orderCheckpointCount -eq '0') { throw "Phase 6 reconciliation evidence is missing: ticket=$ticketCheckpointCount order=$orderCheckpointCount" }
if ($ticketMismatches -ne '0') { throw "Ticket reconciliation mismatch count: $ticketMismatches" }
if ($orderMismatches -ne '0') { throw "Order reconciliation mismatch count: $orderMismatches" }
Write-Output "PASS: Flyway history, schema ownership boundary, cross-database credential isolation and checkpoint reconciliation ($ticketCheckpointCount Ticket / $orderCheckpointCount Order)"
