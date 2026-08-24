param(
    [ValidateSet('snapshot','delta','verify')][string]$Mode = 'verify',
    [datetime]$DeltaFrom,
    [switch]$ReplaceDestination,
    [string]$EvidenceFile
)

$ErrorActionPreference = 'Stop'

$legacy = if ($env:LEGACY_DATABASE_URL) { $env:LEGACY_DATABASE_URL } else { 'postgresql://legacy_owner:local-legacy-only@localhost:55432/legacydb' }
$ticket = if ($env:TICKET_DATABASE_URL) { $env:TICKET_DATABASE_URL } else { 'postgresql://ticket_owner:local-ticket-only@localhost:55432/ticket_db' }
$order = if ($env:ORDER_DATABASE_URL) { $env:ORDER_DATABASE_URL } else { 'postgresql://order_owner:local-order-only@localhost:55432/order_db' }

function Invoke-Psql([string]$url, [string]$sql) {
    $result = & psql $url -At -v ON_ERROR_STOP=1 -c $sql
    if ($LASTEXITCODE -ne 0) { throw "psql failed for $url" }
    return (($result -join ([Environment]::NewLine)).Trim())
}

function Run-Sql([string]$url, [string]$sql) {
    $file = [IO.Path]::GetTempFileName()
    try {
        [IO.File]::WriteAllText($file, $sql, [Text.UTF8Encoding]::new($false))
        & psql $url -v ON_ERROR_STOP=1 -f $file | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "psql script failed for $url" }
    } finally {
        Remove-Item $file -Force -ErrorAction SilentlyContinue
    }
}

function Export-Csv([string]$url, [string]$sourceSelect, [string]$file) {
    $path = $file.Replace("'", "''")
    & psql $url -v ON_ERROR_STOP=1 -c "\copy ($sourceSelect) TO '$path' WITH (FORMAT csv, HEADER false)" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "source export failed for $url" }
}

function Copy-Rows(
    [string]$sourceSelect,
    [string]$destination,
    [string]$table,
    [string]$columns,
    [string]$updates
) {
    $csv = [IO.Path]::GetTempFileName()
    try {
        Export-Csv $legacy $sourceSelect $csv
        $path = $csv.Replace("'", "''")
        if ($table -eq 'registration_items') {
            $sql = @"
CREATE TEMP TABLE phase6_stage(
    registration_id UUID,
    ticket_type_id UUID,
    quantity INTEGER,
    unit_price NUMERIC
);
\copy phase6_stage(registration_id,ticket_type_id,quantity,unit_price) FROM '$path' WITH (FORMAT csv, HEADER false);
INSERT INTO registration_items(id,registration_id,ticket_type_id,quantity,unit_price)
SELECT gen_random_uuid(),registration_id,ticket_type_id,quantity,unit_price
FROM phase6_stage
ON CONFLICT(registration_id,ticket_type_id) DO UPDATE
SET quantity=excluded.quantity,unit_price=excluded.unit_price;
"@
        } else {
            $sql = @"
CREATE TEMP TABLE phase6_stage(LIKE $table INCLUDING DEFAULTS);
\copy phase6_stage($columns) FROM '$path' WITH (FORMAT csv, HEADER false);
INSERT INTO $table($columns)
SELECT $columns FROM phase6_stage
ON CONFLICT(id) DO UPDATE SET $updates;
"@
        }
        Run-Sql $destination $sql
    } finally {
        Remove-Item $csv -Force -ErrorAction SilentlyContinue
    }
}

function Reconcile-DeletedIds([string]$sourceSelect, [string]$destination, [string]$table) {
    $csv = [IO.Path]::GetTempFileName()
    try {
        Export-Csv $legacy $sourceSelect $csv
        $path = $csv.Replace("'", "''")
        $sql = @"
CREATE TEMP TABLE phase6_source_ids(id UUID PRIMARY KEY);
\copy phase6_source_ids(id) FROM '$path' WITH (FORMAT csv, HEADER false);
DELETE FROM $table d
WHERE NOT EXISTS (SELECT 1 FROM phase6_source_ids s WHERE s.id=d.id);
"@
        Run-Sql $destination $sql
    } finally {
        Remove-Item $csv -Force -ErrorAction SilentlyContinue
    }
}

function Reconcile-DeletedItems([string]$sourceSelect, [string]$destination) {
    $csv = [IO.Path]::GetTempFileName()
    try {
        Export-Csv $legacy $sourceSelect $csv
        $path = $csv.Replace("'", "''")
        $sql = @"
CREATE TEMP TABLE phase6_source_items(
    registration_id UUID NOT NULL,
    ticket_type_id UUID NOT NULL,
    PRIMARY KEY(registration_id,ticket_type_id)
);
\copy phase6_source_items(registration_id,ticket_type_id) FROM '$path' WITH (FORMAT csv, HEADER false);
DELETE FROM registration_items d
WHERE NOT EXISTS (
    SELECT 1 FROM phase6_source_items s
    WHERE s.registration_id=d.registration_id AND s.ticket_type_id=d.ticket_type_id
);
"@
        Run-Sql $destination $sql
    } finally {
        Remove-Item $csv -Force -ErrorAction SilentlyContinue
    }
}

function Sync-Mappings {
    Run-Sql $ticket @"
DELETE FROM phase6_id_mapping m
WHERE m.source_table IN ('ticket_types','tickets','qr_codes')
  AND NOT EXISTS (
      SELECT 1 FROM (
          SELECT 'ticket_types' source_table,id FROM ticket_types
          UNION ALL SELECT 'tickets',id FROM tickets
          UNION ALL SELECT 'qr_codes',id FROM qr_codes
      ) current_rows
      WHERE current_rows.source_table=m.source_table AND current_rows.id=m.source_id
  );
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'ticket_types',id,'ticket_types',id,'ticket_types' FROM ticket_types
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table, destination_id=excluded.destination_id, checkpoint_key=excluded.checkpoint_key;
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'tickets',id,'tickets',id,'tickets' FROM tickets
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table, destination_id=excluded.destination_id, checkpoint_key=excluded.checkpoint_key;
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'qr_codes',id,'qr_codes',id,'qr_codes' FROM qr_codes
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table, destination_id=excluded.destination_id, checkpoint_key=excluded.checkpoint_key;
"@
    Run-Sql $order @"
DELETE FROM phase6_id_mapping m
WHERE m.source_table='registrations'
  AND NOT EXISTS (SELECT 1 FROM registrations r WHERE r.id=m.source_id);
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'registrations',id,'registrations',id,'registrations' FROM registrations
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table, destination_id=excluded.destination_id, checkpoint_key=excluded.checkpoint_key;
"@
}

function Checkpoint([string]$key, [string]$sourceSql, [string]$destinationSql, [string]$destination) {
    $source = (Invoke-Psql $legacy $sourceSql).Split('|')
    $target = (Invoke-Psql $destination $destinationSql).Split('|')
    $status = if ($source[0] -eq $target[0] -and $source[1] -eq $target[1]) { 'MATCH' } else { 'MISMATCH' }
    Run-Sql $destination "INSERT INTO migration_checkpoint(checkpoint_key,source_count,destination_count,source_checksum,destination_checksum,status) VALUES('$key',$($source[0]),$($target[0]),'$($source[1])','$($target[1])','$status') ON CONFLICT(checkpoint_key) DO UPDATE SET source_count=excluded.source_count,destination_count=excluded.destination_count,source_checksum=excluded.source_checksum,destination_checksum=excluded.destination_checksum,status=excluded.status,captured_at=now();"
    [pscustomobject]@{
        checkpoint = $key
        source = [long]$source[0]
        destination = [long]$target[0]
        sourceChecksum = $source[1]
        destinationChecksum = $target[1]
        status = $status
    }
}

$timestamp = $null
$sourceWhere = ''
if ($Mode -eq 'delta') {
    if (-not $PSBoundParameters.ContainsKey('DeltaFrom')) { throw 'DeltaFrom is required for delta mode' }
    $timestamp = $DeltaFrom.ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss.fffffff+00')
    $sourceWhere = " WHERE updated_at >= '$timestamp'::timestamptz"
}

if ($Mode -eq 'snapshot' -or $Mode -eq 'delta') {
    if ($Mode -eq 'snapshot' -and $ReplaceDestination) {
        Run-Sql $ticket 'TRUNCATE TABLE qr_codes,tickets,ticket_types,ticket_issuance,phase6_id_mapping CASCADE;'
        Run-Sql $order 'TRUNCATE TABLE registration_items,registrations,phase6_id_mapping CASCADE;'
    }

    Copy-Rows "SELECT id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,sale_start_date,sale_end_date,is_active,created_at,updated_at FROM ticket_types$sourceWhere" $ticket 'ticket_types' 'id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,sale_start_date,sale_end_date,is_active,created_at,updated_at' 'event_id=excluded.event_id,name=excluded.name,description=excluded.description,price=excluded.price,total_quantity=excluded.total_quantity,sold_quantity=excluded.sold_quantity,max_per_order=excluded.max_per_order,sale_start_date=excluded.sale_start_date,sale_end_date=excluded.sale_end_date,is_active=excluded.is_active,updated_at=excluded.updated_at'
    $ticketWhere = if ($sourceWhere) { $sourceWhere -replace 'updated_at','t.updated_at' } else { '' }
    Copy-Rows "SELECT t.id,tt.event_id,t.registration_id,t.ticket_type_id,t.ticket_code,t.status,t.holder_name,t.holder_email,t.holder_phone,t.checked_in_at,t.checked_in_by,t.created_at FROM tickets t JOIN ticket_types tt ON tt.id=t.ticket_type_id$ticketWhere" $ticket 'tickets' 'id,event_id,registration_id,ticket_type_id,ticket_code,status,holder_name,holder_email,holder_phone,checked_in_at,checked_in_by,created_at' 'event_id=excluded.event_id,registration_id=excluded.registration_id,ticket_type_id=excluded.ticket_type_id,status=excluded.status,holder_name=excluded.holder_name,holder_email=excluded.holder_email,holder_phone=excluded.holder_phone,checked_in_at=excluded.checked_in_at,checked_in_by=excluded.checked_in_by'
    Copy-Rows 'SELECT id,ticket_id,token,image_url,expires_at,created_at FROM qr_codes' $ticket 'qr_codes' 'id,ticket_id,token,image_url,expires_at,created_at' 'ticket_id=excluded.ticket_id,token=excluded.token,image_url=excluded.image_url,expires_at=excluded.expires_at'

    $registrationWhere = if ($sourceWhere) { $sourceWhere -replace 'updated_at','r.updated_at' } else { '' }
    Copy-Rows "SELECT r.id,r.event_id,r.attendee_id,ap.display_name,u.email,r.status::text,r.total_amount,r.discount_amount,r.final_amount,r.coupon_code,r.notes,r.created_at,r.updated_at,r.confirmed_at,r.cancelled_at FROM registrations r JOIN users u ON u.id=r.attendee_id LEFT JOIN attendee_profiles ap ON ap.user_id=r.attendee_id$registrationWhere" $order 'registrations' 'id,event_id,attendee_id,attendee_name,attendee_email,status,total_amount,discount_amount,final_amount,coupon_code,notes,created_at,updated_at,confirmed_at,cancelled_at' 'event_id=excluded.event_id,attendee_id=excluded.attendee_id,attendee_name=excluded.attendee_name,attendee_email=excluded.attendee_email,status=excluded.status,total_amount=excluded.total_amount,discount_amount=excluded.discount_amount,final_amount=excluded.final_amount,coupon_code=excluded.coupon_code,notes=excluded.notes,updated_at=excluded.updated_at,confirmed_at=excluded.confirmed_at,cancelled_at=excluded.cancelled_at'

    if ($Mode -eq 'delta') {
        $itemWhere = " WHERE t.updated_at >= '$timestamp'::timestamptz OR tt.updated_at >= '$timestamp'::timestamptz OR r.updated_at >= '$timestamp'::timestamptz"
    } else {
        $itemWhere = ''
    }
    Copy-Rows "SELECT t.registration_id,t.ticket_type_id,count(*)::integer,max(tt.price) FROM tickets t JOIN ticket_types tt ON tt.id=t.ticket_type_id JOIN registrations r ON r.id=t.registration_id$itemWhere GROUP BY t.registration_id,t.ticket_type_id" $order 'registration_items' 'registration_id,ticket_type_id,quantity,unit_price' ''

    Reconcile-DeletedIds 'SELECT id FROM qr_codes' $ticket 'qr_codes'
    Reconcile-DeletedIds 'SELECT id FROM tickets' $ticket 'tickets'
    Reconcile-DeletedIds 'SELECT id FROM ticket_types' $ticket 'ticket_types'
    Reconcile-DeletedItems 'SELECT DISTINCT registration_id,ticket_type_id FROM tickets' $order
    Reconcile-DeletedIds 'SELECT id FROM registrations' $order 'registrations'
    Sync-Mappings
}

$checks = @()
$checks += Checkpoint 'ticket_types' "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||event_id::text||':'||name||':'||coalesce(description,'')||':'||price::text||':'||total_quantity::text||':'||sold_quantity::text||':'||max_per_order::text||':'||is_active::text,chr(10) ORDER BY id),'')) FROM ticket_types" "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||event_id::text||':'||name||':'||coalesce(description,'')||':'||price::text||':'||total_quantity::text||':'||sold_quantity::text||':'||max_per_order::text||':'||is_active::text,chr(10) ORDER BY id),'')) FROM ticket_types" $ticket
$checks += Checkpoint 'tickets_holder_status_qr' "SELECT count(*)||'|'||md5(coalesce(string_agg(t.id::text||':'||tt.event_id::text||':'||t.registration_id::text||':'||t.ticket_type_id::text||':'||t.ticket_code||':'||t.status::text||':'||coalesce(t.holder_name,'')||':'||coalesce(t.holder_email,'')||':'||coalesce(t.holder_phone,'')||':'||(SELECT coalesce(token,'') FROM qr_codes q WHERE q.ticket_id=t.id),chr(10) ORDER BY t.id),'')) FROM tickets t JOIN ticket_types tt ON tt.id=t.ticket_type_id" "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||event_id::text||':'||registration_id::text||':'||ticket_type_id::text||':'||ticket_code||':'||status::text||':'||coalesce(holder_name,'')||':'||coalesce(holder_email,'')||':'||coalesce(holder_phone,'')||':'||(SELECT coalesce(token,'') FROM qr_codes q WHERE q.ticket_id=t.id),chr(10) ORDER BY id),'')) FROM tickets t" $ticket
$checks += Checkpoint 'qr_codes_relation' "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||ticket_id::text||':'||token||':'||coalesce(image_url,'')||':'||coalesce(expires_at::text,''),chr(10) ORDER BY id),'')) FROM qr_codes" "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||ticket_id::text||':'||token||':'||coalesce(image_url,'')||':'||coalesce(expires_at::text,''),chr(10) ORDER BY id),'')) FROM qr_codes" $ticket
$checks += Checkpoint 'tickets_checked_in_at' "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||coalesce(checked_in_at::text,'')||':'||coalesce(checked_in_by::text,''),chr(10) ORDER BY id),'')) FROM tickets" "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||coalesce(checked_in_at::text,'')||':'||coalesce(checked_in_by::text,''),chr(10) ORDER BY id),'')) FROM tickets" $ticket
$checks += Checkpoint 'registrations_identity_amount_status' "SELECT count(*)||'|'||md5(coalesce(string_agg(r.id::text||':'||r.event_id::text||':'||r.attendee_id::text||':'||coalesce(ap.display_name,'')||':'||coalesce(u.email,'')||':'||r.status::text||':'||r.total_amount::text||':'||r.discount_amount::text||':'||r.final_amount::text||':'||coalesce(r.coupon_code,'')||':'||coalesce(r.notes,'')||':'||coalesce(r.confirmed_at::text,'')||':'||coalesce(r.cancelled_at::text,''),chr(10) ORDER BY r.id),'')) FROM registrations r JOIN users u ON u.id=r.attendee_id LEFT JOIN attendee_profiles ap ON ap.user_id=r.attendee_id" "SELECT count(*)||'|'||md5(coalesce(string_agg(id::text||':'||event_id::text||':'||attendee_id::text||':'||coalesce(attendee_name,'')||':'||coalesce(attendee_email,'')||':'||status||':'||total_amount::text||':'||discount_amount::text||':'||final_amount::text||':'||coalesce(coupon_code,'')||':'||coalesce(notes,'')||':'||coalesce(confirmed_at::text,'')||':'||coalesce(cancelled_at::text,''),chr(10) ORDER BY id),'')) FROM registrations" $order
$checks += Checkpoint 'registration_items_unit_price' "SELECT count(*)||'|'||md5(coalesce(string_agg(x.registration_id::text||':'||x.ticket_type_id::text||':'||x.quantity::text||':'||x.unit_price::text,chr(10) ORDER BY x.registration_id,x.ticket_type_id),'')) FROM (SELECT t.registration_id,t.ticket_type_id,count(*)::integer quantity,max(tt.price) unit_price FROM tickets t JOIN ticket_types tt ON tt.id=t.ticket_type_id GROUP BY t.registration_id,t.ticket_type_id) x" "SELECT count(*)||'|'||md5(coalesce(string_agg(registration_id::text||':'||ticket_type_id::text||':'||quantity::text||':'||unit_price::text,chr(10) ORDER BY registration_id,ticket_type_id),'')) FROM registration_items" $order
$checks += Checkpoint 'ticket_id_mapping' "SELECT count(*)||'|'||md5(coalesce(string_agg(source_table||':'||id::text||':'||source_table||':'||id::text,chr(10) ORDER BY source_table,id),'')) FROM (SELECT 'ticket_types' source_table,id FROM ticket_types UNION ALL SELECT 'tickets',id FROM tickets UNION ALL SELECT 'qr_codes',id FROM qr_codes) x" "SELECT count(*)||'|'||md5(coalesce(string_agg(source_table||':'||source_id::text||':'||destination_table||':'||destination_id::text,chr(10) ORDER BY source_table,source_id),'')) FROM phase6_id_mapping WHERE source_table IN ('ticket_types','tickets','qr_codes')" $ticket
$checks += Checkpoint 'order_id_mapping' "SELECT count(*)||'|'||md5(coalesce(string_agg('registrations:'||id::text||':registrations:'||id::text,chr(10) ORDER BY id),'')) FROM registrations" "SELECT count(*)||'|'||md5(coalesce(string_agg(source_table||':'||source_id::text||':'||destination_table||':'||destination_id::text,chr(10) ORDER BY source_table,source_id),'')) FROM phase6_id_mapping WHERE source_table='registrations'" $order

$checks | Format-Table -AutoSize
$hasMismatch = ($checks.status -contains 'MISMATCH')

if ($EvidenceFile) {
    $directory = Split-Path -Parent $EvidenceFile
    if ($directory) { New-Item -ItemType Directory -Path $directory -Force | Out-Null }
    [pscustomobject]@{
        phase = '6'
        mode = $Mode
        deltaFrom = if ($DeltaFrom) { $DeltaFrom.ToUniversalTime().ToString('o') } else { $null }
        capturedAt = [DateTime]::UtcNow.ToString('o')
        checkpoints = $checks
    } | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $EvidenceFile -Encoding UTF8
    Write-Output "Evidence saved: $EvidenceFile"
}
if ($hasMismatch) { throw 'PHASE6_RECONCILIATION_MISMATCH' }

Write-Output "PASS: Phase 6 $Mode backfill/checkpoint reconciliation"
