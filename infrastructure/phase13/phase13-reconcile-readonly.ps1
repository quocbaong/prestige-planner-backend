param(
    [string]$LegacyUrl = $env:PHASE13_LEGACY_DATABASE_URL,
    [string]$AuthUrl = $env:PHASE13_AUTH_DATABASE_URL,
    [string]$UserUrl = $env:PHASE13_USER_DATABASE_URL,
    [string]$EventUrl = $env:PHASE13_EVENT_DATABASE_URL,
    [string]$TicketUrl = $env:PHASE13_TICKET_DATABASE_URL,
    [string]$OrderUrl = $env:PHASE13_ORDER_DATABASE_URL,
    [string]$PaymentUrl = $env:PHASE13_PAYMENT_DATABASE_URL,
    [string]$NotificationUrl = $env:PHASE13_NOTIFICATION_DATABASE_URL,
    [string]$OutputPath = 'infrastructure/phase13/evidence/reconciliation.json'
)

$ErrorActionPreference = 'Stop'
$connections = [ordered]@{
    legacy=$LegacyUrl; auth=$AuthUrl; user=$UserUrl; event=$EventUrl; ticket=$TicketUrl
    order=$OrderUrl; payment=$PaymentUrl; notification=$NotificationUrl
}
$missing = @($connections.GetEnumerator() | Where-Object { [string]::IsNullOrWhiteSpace($_.Value) } | ForEach-Object Key)
if ($missing.Count -gt 0) {
    Write-Output ('NOT EXECUTED: missing production-like database URL identifier(s): ' + ($missing -join ', '))
    exit 12
}
if (-not (Get-Command psql -ErrorAction SilentlyContinue)) {
    Write-Output 'NOT EXECUTED: psql is not available'
    exit 12
}

function Query-One([string]$url, [string]$sql) {
    $wrapped = "BEGIN TRANSACTION READ ONLY; SET LOCAL statement_timeout='120s'; $sql COMMIT;"
    $output = & psql --dbname=$url -X -q -A -t -v ON_ERROR_STOP=1 -c $wrapped 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Read-only reconciliation query failed; connection details are intentionally redacted.' }
    return @($output | Where-Object { $_ -notin @('BEGIN','SET','COMMIT') -and $_ -ne '' })[-1]
}

function Query-Json([string]$url, [string]$sql) {
    return (Query-One $url "SELECT row_to_json(result) FROM ($sql) result;") | ConvertFrom-Json
}

function Query-Ids([string]$url, [string]$sql) {
    $wrapped = "BEGIN TRANSACTION READ ONLY; SET LOCAL statement_timeout='120s'; $sql COMMIT;"
    $output = & psql --dbname=$url -X -q -A -t -v ON_ERROR_STOP=1 -c $wrapped 2>&1
    if ($LASTEXITCODE -ne 0) { throw 'Read-only relationship query failed; connection details are intentionally redacted.' }
    return @($output | Where-Object { $_ -notin @('BEGIN','SET','COMMIT') -and $_ -ne '' })
}

function Missing-Count([string[]]$references, [string[]]$owners) {
    $ownerSet = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($id in $owners) { [void]$ownerSet.Add($id) }
    $missingSet = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($id in $references) { if (!$ownerSet.Contains($id)) { [void]$missingSet.Add($id) } }
    return $missingSet.Count
}

$metrics = [ordered]@{}
$metrics.legacy = Query-Json $LegacyUrl @"
SELECT
 (SELECT count(*) FROM users) users,
 (SELECT count(*) FROM feedbacks) feedbacks,
 (SELECT count(*) FROM events) events,
 (SELECT count(*) FROM registrations) registrations,
 (SELECT count(*) FROM tickets) tickets,
 (SELECT count(*) FROM qr_codes) qr_codes,
 (SELECT count(*) FROM transactions) transactions,
 (SELECT count(*) FROM withdrawal_requests) withdrawals,
 (SELECT count(*) FROM notifications) notifications,
 (SELECT count(*) FROM broadcasts) broadcasts,
 (SELECT count(*) FROM system_settings) system_settings
"@
$metrics.auth = Query-Json $AuthUrl @"
SELECT count(*) credentials,
 count(*) FILTER (WHERE user_id IS NULL OR email IS NULL OR password_hash IS NULL) null_invariant,
 count(*) - count(DISTINCT lower(email)) duplicate_email,
 (SELECT count(*) FROM auth_security_settings) security_setting_count,
 (SELECT count(*) FROM auth_security_settings WHERE setting_key NOT IN ('security.twoFactorEnabled','security.sessionTimeout','security.minPasswordLength')) foreign_setting_namespace,
 (SELECT count(*) FROM migration_checkpoint WHERE status <> 'MATCH' OR source_count <> destination_count OR source_checksum <> destination_checksum) checkpoint_mismatch,
 (SELECT count(*) FROM migration_checkpoint) checkpoint_count,
 md5(coalesce(string_agg(user_id::text||'|'||lower(email)||'|'||role||'|'||is_verified::text||'|'||is_active::text, E'\n' ORDER BY user_id),'')) checksum
FROM auth_credentials
"@
$metrics.user = Query-Json $UserUrl @"
SELECT count(*) profiles,
 count(*) FILTER (WHERE user_id IS NULL OR email IS NULL) null_invariant,
 count(*) - count(DISTINCT lower(email)) duplicate_email,
 (SELECT count(*) FROM branding_settings) branding_setting_count,
 (SELECT count(*) FROM branding_settings WHERE setting_key NOT IN ('branding.primaryColor','branding.fontFamily','branding.logoUrl')) foreign_setting_namespace,
 (SELECT count(*) FROM organizer_profiles o LEFT JOIN user_profiles u USING(user_id) WHERE u.user_id IS NULL)
  + (SELECT count(*) FROM attendee_profiles a LEFT JOIN user_profiles u USING(user_id) WHERE u.user_id IS NULL) orphan_profile,
 (SELECT count(*) FROM feedbacks) feedbacks,
 (SELECT count(*) FROM migration_checkpoint WHERE status <> 'MATCH' OR source_count <> destination_count OR source_checksum <> destination_checksum) checkpoint_mismatch,
 (SELECT count(*) FROM migration_checkpoint) checkpoint_count,
 md5(coalesce(string_agg(user_id::text||'|'||lower(email)||'|'||role||'|'||is_verified::text, E'\n' ORDER BY user_id),'')) checksum
FROM user_profiles
"@
$metrics.event = Query-Json $EventUrl @"
SELECT count(*) events,
 count(*) FILTER (WHERE id IS NULL OR organizer_id IS NULL OR slug IS NULL OR status IS NULL OR timezone IS NULL) null_invariant,
 count(*) - count(DISTINCT slug) duplicate_slug,
 count(*) FILTER (WHERE end_date <= start_date OR registration_deadline > end_date) timestamp_invariant,
 (SELECT count(*) FROM event_schedules s LEFT JOIN events e ON e.id=s.event_id WHERE e.id IS NULL)
  + (SELECT count(*) FROM event_timelines t LEFT JOIN events e ON e.id=t.event_id WHERE e.id IS NULL)
  + (SELECT count(*) FROM invitations i LEFT JOIN events e ON e.id=i.event_id WHERE e.id IS NULL)
  + (SELECT count(*) FROM reviews r LEFT JOIN events e ON e.id=r.event_id WHERE e.id IS NULL) orphan_child,
 (SELECT count(*) FROM event_settings WHERE setting_key NOT LIKE 'event.%') foreign_setting_namespace,
 (SELECT count(*) FROM migration_checkpoint WHERE status <> 'MATCH' OR source_count <> destination_count OR source_checksum <> destination_checksum) checkpoint_mismatch,
 (SELECT count(*) FROM migration_checkpoint) checkpoint_count,
 md5(coalesce(string_agg(id::text||'|'||slug||'|'||status::text||'|'||is_approved::text||'|'||timezone||'|'||to_char(start_date AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US'), E'\n' ORDER BY id),'')) checksum
FROM events
"@
$metrics.ticket = Query-Json $TicketUrl @"
SELECT count(*) tickets,
 count(*) FILTER (WHERE id IS NULL OR registration_id IS NULL OR event_id IS NULL OR ticket_type_id IS NULL OR ticket_code IS NULL) null_invariant,
 count(*) - count(DISTINCT ticket_code) duplicate_ticket_code,
 (SELECT count(*) FROM qr_codes q LEFT JOIN tickets t ON t.id=q.ticket_id WHERE t.id IS NULL)
  + (SELECT count(*) FROM tickets t LEFT JOIN ticket_types tt ON tt.id=t.ticket_type_id WHERE tt.id IS NULL) orphan_local,
 (SELECT count(*) FROM qr_codes) qr_codes,
 (SELECT count(*) FROM migration_checkpoint WHERE status <> 'MATCH' OR source_count <> destination_count OR source_checksum IS DISTINCT FROM destination_checksum) checkpoint_mismatch,
 (SELECT count(*) FROM migration_checkpoint) checkpoint_count,
 md5(coalesce(string_agg(id::text||'|'||registration_id::text||'|'||event_id::text||'|'||ticket_type_id::text||'|'||ticket_code||'|'||status||'|'||coalesce(to_char(checked_in_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US'),'null'), E'\n' ORDER BY id),'')) checksum
FROM tickets
"@
$metrics.order = Query-Json $OrderUrl @"
SELECT count(*) registrations,
 count(*) FILTER (WHERE id IS NULL OR event_id IS NULL OR attendee_id IS NULL OR status IS NULL OR final_amount IS NULL) null_invariant,
 count(*) - count(DISTINCT (event_id,attendee_id)) duplicate_natural_key,
 count(*) FILTER (WHERE final_amount <> total_amount-discount_amount) amount_invariant,
 (SELECT count(*) FROM registration_items i LEFT JOIN registrations r ON r.id=i.registration_id WHERE r.id IS NULL) orphan_local,
 (SELECT count(*) FROM migration_checkpoint WHERE status <> 'MATCH' OR source_count <> destination_count OR source_checksum IS DISTINCT FROM destination_checksum) checkpoint_mismatch,
 (SELECT count(*) FROM migration_checkpoint) checkpoint_count,
 md5(coalesce(string_agg(id::text||'|'||event_id::text||'|'||attendee_id::text||'|'||status||'|'||final_amount::text||'|'||to_char(created_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US'), E'\n' ORDER BY id),'')) checksum
FROM registrations
"@
$metrics.payment = Query-Json $PaymentUrl @"
SELECT count(*) transactions,
 count(*) FILTER (WHERE id IS NULL OR user_id IS NULL OR type IS NULL OR status IS NULL OR amount IS NULL) null_invariant,
 count(*) FILTER (WHERE amount < 0 OR fee < 0) amount_invariant,
 count(*) - count(DISTINCT registration_id) FILTER (WHERE registration_id IS NOT NULL) duplicate_registration,
 (SELECT count(*) FROM payment_migration_checkpoints WHERE status <> 'MATCH' OR source_count <> destination_count OR source_checksum <> destination_checksum OR source_total <> destination_total) checkpoint_mismatch,
 (SELECT count(*) FROM payment_migration_checkpoints) checkpoint_count,
 (SELECT count(*) FROM payment_settings WHERE setting_key NOT IN ('finance.currency','finance.commissionRate','finance.subscriptionPlan','api.stripeActive')) foreign_setting_namespace,
 (SELECT count(*) FROM payment_settings_ownership) setting_owner_count,
 md5(coalesce(string_agg(id::text||'|'||user_id::text||'|'||coalesce(registration_id::text,'null')||'|'||type||'|'||status||'|'||amount::text||'|'||fee::text, E'\n' ORDER BY id),'')) checksum
FROM transactions
"@
$metrics.notification = Query-Json $NotificationUrl @"
SELECT count(*) notifications,
 count(*) FILTER (WHERE id IS NULL OR user_id IS NULL OR type IS NULL OR title IS NULL OR is_read IS NULL) null_invariant,
 count(*) FILTER (WHERE (is_read AND read_at IS NULL) OR (NOT is_read AND read_at IS NOT NULL)) read_state_invariant,
 (SELECT count(*) FROM (SELECT source_event_id,user_id,type FROM notifications WHERE source_event_id IS NOT NULL GROUP BY 1,2,3 HAVING count(*)>1) d) duplicate_source_delivery,
 (SELECT count(*) FROM broadcasts) broadcasts,
 (SELECT count(*) FROM notification_settings) notification_setting_count,
 (SELECT count(*) FROM notification_settings WHERE setting_key <> 'api.sendGridActive') foreign_setting_namespace,
 md5(coalesce(string_agg(id::text||'|'||user_id::text||'|'||type||'|'||is_read::text||'|'||coalesce(to_char(read_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS.US'),'null'), E'\n' ORDER BY id),'')) checksum
FROM notifications
"@

$eventIds = Query-Ids $EventUrl 'SELECT id FROM events ORDER BY id;'
$userIds = Query-Ids $UserUrl 'SELECT user_id FROM user_profiles ORDER BY user_id;'
$ticketTypeIds = Query-Ids $TicketUrl 'SELECT id FROM ticket_types ORDER BY id;'
$registrationIds = Query-Ids $OrderUrl 'SELECT id FROM registrations ORDER BY id;'
$relationships = [ordered]@{
    orderEventMissing = Missing-Count (Query-Ids $OrderUrl 'SELECT DISTINCT event_id FROM registrations;') $eventIds
    orderAttendeeMissing = Missing-Count (Query-Ids $OrderUrl 'SELECT DISTINCT attendee_id FROM registrations;') $userIds
    orderItemTicketTypeMissing = Missing-Count (Query-Ids $OrderUrl 'SELECT DISTINCT ticket_type_id FROM registration_items;') $ticketTypeIds
    ticketEventMissing = Missing-Count (Query-Ids $TicketUrl 'SELECT DISTINCT event_id FROM tickets;') $eventIds
    ticketRegistrationMissing = Missing-Count (Query-Ids $TicketUrl 'SELECT DISTINCT registration_id FROM tickets;') $registrationIds
    paymentRegistrationMissing = Missing-Count (Query-Ids $PaymentUrl 'SELECT DISTINCT registration_id FROM transactions WHERE registration_id IS NOT NULL;') $registrationIds
    notificationUserMissing = Missing-Count (Query-Ids $NotificationUrl 'SELECT DISTINCT user_id FROM notifications;') $userIds
}

$zeroFields = @('null_invariant','duplicate_email','duplicate_slug','duplicate_ticket_code','duplicate_natural_key','duplicate_registration','timestamp_invariant','amount_invariant','orphan_profile','orphan_child','orphan_local','foreign_setting_namespace','checkpoint_mismatch','read_state_invariant','duplicate_source_delivery')
$failures = [System.Collections.Generic.List[string]]::new()
foreach ($entry in $metrics.GetEnumerator()) {
    foreach ($field in $zeroFields) {
        if ($null -ne $entry.Value.$field -and [long]$entry.Value.$field -ne 0) { $failures.Add("$($entry.Key).$field=$($entry.Value.$field)") }
    }
}
foreach ($entry in $relationships.GetEnumerator()) { if ([long]$entry.Value -ne 0) { $failures.Add("relationships.$($entry.Key)=$($entry.Value)") } }
if ([long]$metrics.payment.setting_owner_count -ne 11) { $failures.Add("payment.setting_owner_count=$($metrics.payment.setting_owner_count)") }
if ([long]$metrics.auth.security_setting_count -ne 3) { $failures.Add("auth.security_setting_count=$($metrics.auth.security_setting_count)") }
if ([long]$metrics.user.branding_setting_count -ne 3) { $failures.Add("user.branding_setting_count=$($metrics.user.branding_setting_count)") }
if ([long]$metrics.notification.notification_setting_count -ne 1) { $failures.Add("notification.notification_setting_count=$($metrics.notification.notification_setting_count)") }

$document = [ordered]@{
    schemaVersion=1
    capturedAtUtc=[DateTime]::UtcNow.ToString('o')
    mode='READ_ONLY'
    status=if($failures.Count -eq 0){'PASS'}else{'FAIL'}
    metrics=$metrics
    crossServiceRelationships=$relationships
    failures=@($failures)
}
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$absoluteOutput = if([IO.Path]::IsPathRooted($OutputPath)){$OutputPath}else{Join-Path $root $OutputPath}
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $absoluteOutput) | Out-Null
$document | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $absoluteOutput -Encoding utf8
Write-Output "$($document.status): read-only Phase 13 reconciliation written to $absoluteOutput"
if($failures.Count -gt 0){exit 13}
