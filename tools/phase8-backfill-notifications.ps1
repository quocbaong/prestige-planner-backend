[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$SourceDatabaseUrl,
    [Parameter(Mandatory = $true)][string]$TargetDatabaseUrl,
    [ValidateSet('Initial', 'Final')][string]$Mode = 'Initial',
    [switch]$LegacyWriterActive
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

if ($Mode -eq 'Final' -and -not $LegacyWriterActive) {
    throw 'Final reconciliation must run before Gateway cutover with -LegacyWriterActive.'
}

$work = Join-Path ([System.IO.Path]::GetTempPath()) ("phase8-notification-backfill-" + [guid]::NewGuid())
New-Item -ItemType Directory -Path $work | Out-Null

function Export-CsvFromSource([string]$query, [string]$file) {
    & psql $SourceDatabaseUrl --set=ON_ERROR_STOP=1 --csv --command $query | Set-Content -Encoding utf8 $file
    if ($LASTEXITCODE -ne 0) { throw 'source export failed' }
}

try {
    Write-Host 'Exporting notifications and broadcasts from the legacy source (read-only)...'
    # Select JSONB directly. Do not recast the JSONB value through text.
    Export-CsvFromSource "SELECT id,user_id,type::text,title,body,data,is_read,read_at,created_at FROM notifications ORDER BY id" (Join-Path $work 'notifications.csv')
    Export-CsvFromSource "SELECT id,sender_id,event_id,title,message,target_group,sent_count,status,scheduled_at,sent_at,created_at FROM broadcasts ORDER BY id" (Join-Path $work 'broadcasts.csv')

    $sql = Join-Path $work 'import.sql'
    $notificationsCsv = ((Join-Path $work 'notifications.csv') -replace '\\','/') -replace "'", "''"
    $broadcastsCsv = ((Join-Path $work 'broadcasts.csv') -replace '\\','/') -replace "'", "''"
    $notificationConflict = if ($LegacyWriterActive) {
        'ON CONFLICT (id) DO UPDATE SET is_read=EXCLUDED.is_read, read_at=EXCLUDED.read_at'
    } else {
        'ON CONFLICT (id) DO NOTHING'
    }
    $broadcastConflict = if ($LegacyWriterActive) {
        'ON CONFLICT (id) DO UPDATE SET status=EXCLUDED.status, sent_at=EXCLUDED.sent_at, sent_count=EXCLUDED.sent_count'
    } else {
        'ON CONFLICT (id) DO NOTHING'
    }

@"
BEGIN;
CREATE TEMP TABLE phase8_notifications (
    id UUID NOT NULL,
    user_id UUID NOT NULL,
    type VARCHAR(40) NOT NULL,
    title VARCHAR(300) NOT NULL,
    body TEXT NOT NULL,
    data JSONB,
    is_read BOOLEAN NOT NULL,
    read_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL
);
\copy phase8_notifications(id,user_id,type,title,body,data,is_read,read_at,created_at) FROM '$notificationsCsv' WITH (FORMAT csv, HEADER true, NULL '');
INSERT INTO notifications(id,user_id,type,title,body,data,is_read,read_at,created_at,source_event_id)
SELECT id,user_id,type,title,body,data,is_read,read_at,created_at,NULL::uuid FROM phase8_notifications
$notificationConflict;

CREATE TEMP TABLE phase8_broadcasts (
    id UUID NOT NULL,
    sender_id UUID NOT NULL,
    event_id UUID,
    title VARCHAR(300) NOT NULL,
    message TEXT NOT NULL,
    target_group VARCHAR(50) NOT NULL,
    sent_count INTEGER NOT NULL,
    status VARCHAR(20) NOT NULL,
    scheduled_at TIMESTAMPTZ,
    sent_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL
);
\copy phase8_broadcasts(id,sender_id,event_id,title,message,target_group,sent_count,status,scheduled_at,sent_at,created_at) FROM '$broadcastsCsv' WITH (FORMAT csv, HEADER true, NULL '');
INSERT INTO broadcasts(id,sender_id,event_id,title,message,target_group,sent_count,status,scheduled_at,sent_at,created_at)
SELECT id,sender_id,event_id,title,message,target_group,sent_count,status,scheduled_at,sent_at,created_at FROM phase8_broadcasts
$broadcastConflict;

-- Reconciliation is enforced by PostgreSQL; a printed PASS is not the check.
CREATE TEMP TABLE phase8_notification_id_missing AS
SELECT id FROM phase8_notifications EXCEPT SELECT id FROM notifications;
CREATE TEMP TABLE phase8_notification_id_extra AS
SELECT id FROM notifications EXCEPT SELECT id FROM phase8_notifications;
CREATE TEMP TABLE phase8_notification_state_mismatch AS
SELECT id,is_read,read_at FROM phase8_notifications
EXCEPT SELECT id,is_read,read_at FROM notifications;
CREATE TEMP TABLE phase8_notification_payload_mismatch AS
SELECT id,data FROM phase8_notifications
EXCEPT SELECT id,data FROM notifications;
CREATE TEMP TABLE phase8_broadcast_id_missing AS
SELECT id FROM phase8_broadcasts EXCEPT SELECT id FROM broadcasts;
CREATE TEMP TABLE phase8_broadcast_id_extra AS
SELECT id FROM broadcasts EXCEPT SELECT id FROM phase8_broadcasts;
CREATE TEMP TABLE phase8_broadcast_state_mismatch AS
SELECT id,status,sent_at,sent_count FROM phase8_broadcasts
EXCEPT SELECT id,status,sent_at,sent_count FROM broadcasts;

DO `$`$
DECLARE mismatch BIGINT;
BEGIN
    SELECT count(*) INTO mismatch FROM phase8_notifications;
    IF mismatch <> (SELECT count(*) FROM notifications) THEN
        RAISE EXCEPTION 'notification UUID total mismatch: source %, target %', mismatch, (SELECT count(*) FROM notifications);
    END IF;
    SELECT count(*) INTO mismatch FROM phase8_notification_id_missing;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'notification UUIDs missing: %', mismatch; END IF;
    SELECT count(*) INTO mismatch FROM phase8_notification_id_extra;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'notification UUIDs extra: %', mismatch; END IF;
    SELECT count(*) INTO mismatch FROM phase8_notification_state_mismatch;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'notification read state mismatch: %', mismatch; END IF;
    SELECT count(*) INTO mismatch FROM phase8_notification_payload_mismatch;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'notification JSON payload mismatch: %', mismatch; END IF;

    SELECT count(*) INTO mismatch FROM phase8_broadcasts;
    IF mismatch <> (SELECT count(*) FROM broadcasts) THEN
        RAISE EXCEPTION 'broadcast UUID total mismatch: source %, target %', mismatch, (SELECT count(*) FROM broadcasts);
    END IF;
    SELECT count(*) INTO mismatch FROM phase8_broadcast_id_missing;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'broadcast UUIDs missing: %', mismatch; END IF;
    SELECT count(*) INTO mismatch FROM phase8_broadcast_id_extra;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'broadcast UUIDs extra: %', mismatch; END IF;
    SELECT count(*) INTO mismatch FROM phase8_broadcast_state_mismatch;
    IF mismatch <> 0 THEN RAISE EXCEPTION 'broadcast sent state mismatch: %', mismatch; END IF;
END
`$`$;
COMMIT;
"@ | Set-Content -Encoding utf8 $sql

    & psql $TargetDatabaseUrl --set=ON_ERROR_STOP=1 --file $sql
    if ($LASTEXITCODE -ne 0) { throw 'target import/reconciliation failed' }
    Write-Host "PASS: $Mode backfill and SQL reconciliation verified UUIDs, read state, broadcast sent state, and JSON payloads."
    if ($LegacyWriterActive) {
        Write-Host 'Legacy-writer state sync was enabled for this pre-cutover run (is_read/read_at only).'
    } else {
        Write-Host 'Existing rows were not state-updated; use -LegacyWriterActive only before Gateway cutover.'
    }
}
finally {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
}
