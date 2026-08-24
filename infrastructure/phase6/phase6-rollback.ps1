param(
    [Parameter(Mandatory=$true)][datetime]$DeltaFrom,
    [Parameter(Mandatory=$true)][string]$BaselineManifest,
    [Parameter(Mandatory=$true)][string]$FreezeEvidenceFile,
    [Parameter(Mandatory=$true)][switch]$ConfirmReverseSync,
    [switch]$DryRun,
    [string]$EvidenceFile
)

$ErrorActionPreference = 'Stop'
if (-not $ConfirmReverseSync) { throw 'ConfirmReverseSync is required after all Ticket, Order and Legacy writers are frozen' }

$legacy = if ($env:LEGACY_DATABASE_URL) { $env:LEGACY_DATABASE_URL } else { 'postgresql://legacy_owner:local-legacy-only@localhost:55432/legacydb' }
$ticket = if ($env:TICKET_DATABASE_URL) { $env:TICKET_DATABASE_URL } else { 'postgresql://ticket_owner:local-ticket-only@localhost:55432/ticket_db' }
$order = if ($env:ORDER_DATABASE_URL) { $env:ORDER_DATABASE_URL } else { 'postgresql://order_owner:local-order-only@localhost:55432/order_db' }

if (-not (Test-Path -LiteralPath $BaselineManifest)) { throw "Baseline manifest not found: $BaselineManifest" }
if (-not (Test-Path -LiteralPath $FreezeEvidenceFile)) { throw "Freeze evidence not found: $FreezeEvidenceFile" }
$manifest = Get-Content -Raw -LiteralPath $BaselineManifest | ConvertFrom-Json
$freeze = Get-Content -Raw -LiteralPath $FreezeEvidenceFile | ConvertFrom-Json
if (-not $manifest.legacyWritesFrozen) { throw 'Baseline manifest does not prove Legacy writer freeze' }
if (-not $freeze.applied -or $freeze.mode -ne 'rollback-freeze') { throw 'Freeze evidence must be an applied rollback-freeze state' }
foreach ($name in 'LEGACY_TICKET_ORDER_WRITES_ENABLED','TICKET_WRITES_ENABLED','ORDER_WRITES_ENABLED') {
    if ($freeze.state.$name -ne 'false') { throw "Freeze evidence is incomplete: $name" }
}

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
        if ($LASTEXITCODE -ne 0) { throw "SQL script failed for $url" }
    } finally {
        Remove-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue
    }
}
function Export-Csv([string]$url, [string]$select, [string]$file) {
    $escaped = $file.Replace("'", "''")
    & psql $url -v ON_ERROR_STOP=1 -c "\copy ($select) TO '$escaped' WITH (FORMAT csv, HEADER false)" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "CSV export failed for $url" }
}
function Sync-ChangedRows(
    [string]$name,
    [string]$sourceUrl,
    [string]$select,
    [string]$legacyTable,
    [string]$columns
) {
    $csv = [IO.Path]::GetTempFileName()
    try {
        if ($DryRun) {
            $count = [long](Invoke-Psql $sourceUrl "SELECT count(*) FROM ($select) phase6_rows")
            return [pscustomobject]@{ table = $name; changedRows = $count; applied = $false }
        }
        Export-Csv $sourceUrl $select $csv
        $escaped = $csv.Replace("'", "''")
        $updates = ($columns.Split(',') | Where-Object { $_ -ne 'id' } | ForEach-Object { "$_=excluded.$_" }) -join ','
        $sql = @"
CREATE TEMP TABLE phase6_reverse (LIKE $legacyTable INCLUDING DEFAULTS);
\copy phase6_reverse($columns) FROM '$escaped' WITH (FORMAT csv, HEADER false);
INSERT INTO $legacyTable($columns)
SELECT $columns FROM phase6_reverse
ON CONFLICT(id) DO UPDATE SET $updates;
"@
        Run-Sql $legacy $sql
        $count = [long](Invoke-Psql $sourceUrl "SELECT count(*) FROM ($select) phase6_rows")
        return [pscustomobject]@{ table = $name; changedRows = $count; applied = $true }
    } finally {
        Remove-Item -LiteralPath $csv -Force -ErrorAction SilentlyContinue
    }
}
function Current-Ids([string]$url, [string]$table) {
    $result = & psql $url -At -v ON_ERROR_STOP=1 -c "SELECT id FROM $table ORDER BY id"; if ($LASTEXITCODE -ne 0) { throw "ID query failed for $table" }; return @($result | ForEach-Object { $_.Trim() } | Where-Object { $_ })
}
function Reconcile-Deletions([string]$table, [string]$sourceUrl, [string]$baselineFile) {
    if (-not (Test-Path -LiteralPath $baselineFile)) { throw "Baseline IDs not found: $baselineFile" }
    $baselineIds = @(Get-Content -LiteralPath $baselineFile | Where-Object { $_ -and $_.Trim() } | ForEach-Object { $_.Trim() })
    $currentIds = Current-Ids $sourceUrl $table
    $currentSet = [System.Collections.Generic.HashSet[string]]::new([string[]]$currentIds)
    $deleted = @($baselineIds | Where-Object { -not $currentSet.Contains($_) }).Count
    if ($DryRun) {
        return [pscustomobject]@{ table = $table; baselineRows = $baselineIds.Count; currentRows = $currentIds.Count; deletedRows = $deleted; applied = $false }
    }

    $currentCsv = [IO.Path]::GetTempFileName()
    try {
        Export-Csv $sourceUrl "SELECT id FROM $table ORDER BY id" $currentCsv
        $baselineEscaped = $baselineFile.Replace("'", "''")
        $currentEscaped = $currentCsv.Replace("'", "''")
        $guard = if ($table -eq 'registrations') {
            'DO $$ BEGIN IF EXISTS (SELECT 1 FROM transactions tx JOIN phase6_baseline_ids b ON b.id=tx.registration_id LEFT JOIN phase6_current_ids c ON c.id=b.id WHERE c.id IS NULL) THEN RAISE EXCEPTION ''Rollback blocked: deleted registrations have transaction references''; END IF; END $$;'
        } else { '' }
        $sql = @"
CREATE TEMP TABLE phase6_baseline_ids(id UUID PRIMARY KEY);
\copy phase6_baseline_ids(id) FROM '$baselineEscaped' WITH (FORMAT csv, HEADER false);
CREATE TEMP TABLE phase6_current_ids(id UUID PRIMARY KEY);
\copy phase6_current_ids(id) FROM '$currentEscaped' WITH (FORMAT csv, HEADER false);
$guard
DELETE FROM $table d
WHERE EXISTS (SELECT 1 FROM phase6_baseline_ids b WHERE b.id=d.id)
  AND NOT EXISTS (SELECT 1 FROM phase6_current_ids c WHERE c.id=d.id);
"@
        Run-Sql $legacy $sql
        return [pscustomobject]@{ table = $table; baselineRows = $baselineIds.Count; currentRows = $currentIds.Count; deletedRows = $deleted; applied = $true }
    } finally {
        Remove-Item -LiteralPath $currentCsv -Force -ErrorAction SilentlyContinue
    }
}

function Sync-DestinationMappings {
    Run-Sql $ticket @'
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
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table,destination_id=excluded.destination_id,checkpoint_key=excluded.checkpoint_key;
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'tickets',id,'tickets',id,'tickets' FROM tickets
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table,destination_id=excluded.destination_id,checkpoint_key=excluded.checkpoint_key;
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'qr_codes',id,'qr_codes',id,'qr_codes' FROM qr_codes
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table,destination_id=excluded.destination_id,checkpoint_key=excluded.checkpoint_key;
'@
    Run-Sql $order @'
DELETE FROM phase6_id_mapping m
WHERE m.source_table='registrations'
  AND NOT EXISTS (SELECT 1 FROM registrations r WHERE r.id=m.source_id);
INSERT INTO phase6_id_mapping(source_table,source_id,destination_table,destination_id,checkpoint_key)
SELECT 'registrations',id,'registrations',id,'registrations' FROM registrations
ON CONFLICT(source_id) DO UPDATE SET destination_table=excluded.destination_table,destination_id=excluded.destination_id,checkpoint_key=excluded.checkpoint_key;
'@
}
Sync-DestinationMappings
$utc = $DeltaFrom.ToUniversalTime().ToString('yyyy-MM-dd HH:mm:ss.fffffff+00')
$results = @()
$results += Sync-ChangedRows 'registrations' $order "SELECT id,event_id,attendee_id,status,total_amount,discount_amount,final_amount,coupon_code,notes,created_at,updated_at,confirmed_at,cancelled_at FROM registrations WHERE updated_at >= '$utc'::timestamptz" 'registrations' 'id,event_id,attendee_id,status,total_amount,discount_amount,final_amount,coupon_code,notes,created_at,updated_at,confirmed_at,cancelled_at'
$results += Sync-ChangedRows 'ticket_types' $ticket "SELECT id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,sale_start_date,sale_end_date,is_active,created_at,updated_at FROM ticket_types WHERE updated_at >= '$utc'::timestamptz" 'ticket_types' 'id,event_id,name,description,price,total_quantity,sold_quantity,max_per_order,sale_start_date,sale_end_date,is_active,created_at,updated_at'
$results += Sync-ChangedRows 'tickets' $ticket "SELECT id,registration_id,ticket_type_id,ticket_code,status,holder_name,holder_email,holder_phone,checked_in_at,checked_in_by,created_at,now() AS updated_at FROM tickets WHERE updated_at >= '$utc'::timestamptz" 'tickets' 'id,registration_id,ticket_type_id,ticket_code,status,holder_name,holder_email,holder_phone,checked_in_at,checked_in_by,created_at,updated_at'
$results += Sync-ChangedRows 'qr_codes' $ticket "SELECT id,ticket_id,token,image_url,expires_at,created_at,now() AS updated_at FROM qr_codes WHERE updated_at >= '$utc'::timestamptz" 'qr_codes' 'id,ticket_id,token,image_url,expires_at,created_at,updated_at'

$results += Reconcile-Deletions 'qr_codes' $ticket (Join-Path $manifest.snapshotDirectory 'qr_codes.ids.csv')
$results += Reconcile-Deletions 'tickets' $ticket (Join-Path $manifest.snapshotDirectory 'tickets.ids.csv')
$results += Reconcile-Deletions 'ticket_types' $ticket (Join-Path $manifest.snapshotDirectory 'ticket_types.ids.csv')
$results += Reconcile-Deletions 'registrations' $order (Join-Path $manifest.snapshotDirectory 'registrations.ids.csv')

if (-not $EvidenceFile) { $EvidenceFile = ".\infrastructure\phase6\evidence\phase6-rollback-$((Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')).json" }
$directory = Split-Path -Parent $EvidenceFile
if ($directory) { New-Item -ItemType Directory -Path $directory -Force | Out-Null }
[pscustomobject]@{
    phase = '6'
    mode = if ($DryRun) { 'rehearsal' } else { 'reverse-sync' }
    deltaFrom = $DeltaFrom.ToUniversalTime().ToString('o')
    capturedAt = (Get-Date).ToUniversalTime().ToString('o')
    baselineManifest = (Resolve-Path $BaselineManifest).Path
    freezeEvidence = (Resolve-Path $FreezeEvidenceFile).Path
    registrationItemsProjectedThroughTickets = $true
    results = $results
} | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $EvidenceFile -Encoding UTF8
$results | Format-Table -AutoSize
if ($DryRun) { Write-Output 'PASS: Phase 6 rollback rehearsal completed' } else { Write-Output 'PASS: Phase 6 reverse-sync rollback completed' }
