param(
    [Parameter(Mandatory = $true)][string]$LegacyUrl,
    [Parameter(Mandatory = $true)][string]$PaymentUrl,
    [switch]$Apply,
    [switch]$Confirm
)

$ErrorActionPreference = 'Stop'
if ($Apply -and -not $Confirm) { throw 'Apply requires -Confirm' }

function Invoke-Psql([string]$url, [string]$sql) {
    $result = & psql $url --csv --tuples-only -c $sql
    if ($LASTEXITCODE -ne 0) { throw "psql failed for supplied connection" }
    return $result
}

function Canonical-Checksum([string[]]$rows) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    $bytes = [System.Text.Encoding]::UTF8.GetBytes(($rows -join "`n"))
    return ([System.BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant()
}

$transactionRows = @(Invoke-Psql $LegacyUrl @'
SELECT t.id,t.user_id, e.organizer_id,t.event_id,e.title,
       COALESCE(ap.display_name,u.email),u.email,t.registration_id,t.type,t.status,
       t.amount,t.fee,t.payment_method,t.currency,t.description,t.reference,
       t.created_at,t.updated_at
FROM transactions t
LEFT JOIN events e ON e.id=t.event_id
LEFT JOIN users u ON u.id=t.user_id
LEFT JOIN attendee_profiles ap ON ap.user_id=u.id
ORDER BY t.id
'@)
$withdrawalRows = @(Invoke-Psql $LegacyUrl @'
SELECT id,organizer_id,amount,bank_account,bank_name,account_owner,status,note,
       admin_note,processed_by,requested_at,processed_at,created_at,updated_at
FROM withdrawal_requests
ORDER BY id
'@)
$balanceRows = @(Invoke-Psql $LegacyUrl @'
WITH revenue AS (
  SELECT e.organizer_id, COALESCE(SUM(r.final_amount) FILTER (WHERE r.status='CONFIRMED'),0) AS total_revenue
  FROM events e LEFT JOIN registrations r ON r.event_id=e.id GROUP BY e.organizer_id
), adjustments AS (
  SELECT e.organizer_id,
    COALESCE(SUM(t.amount) FILTER (WHERE t.status='SUCCESS' AND t.type='PLATFORM_FEE'),0) AS platform_fee,
    COALESCE(SUM(t.amount) FILTER (WHERE t.status='SUCCESS' AND t.type='REFUND'),0) AS refund
  FROM events e LEFT JOIN transactions t ON t.event_id=e.id GROUP BY e.organizer_id
), pending AS (
  SELECT organizer_id, COALESCE(SUM(amount) FILTER (WHERE status IN ('PENDING','PROCESSING')),0) AS pending
  FROM withdrawal_requests GROUP BY organizer_id
)
SELECT p.user_id, COALESCE(r.total_revenue,0),
       COALESCE(r.total_revenue,0)-COALESCE(a.platform_fee,0)-COALESCE(a.refund,0)-COALESCE(w.pending,0),
       p.total_revenue, p.available_balance
FROM organizer_profiles p LEFT JOIN revenue r ON r.organizer_id=p.user_id
LEFT JOIN adjustments a ON a.organizer_id=p.user_id LEFT JOIN pending w ON w.organizer_id=p.user_id
ORDER BY p.user_id
'@)
$settings = @(Invoke-Psql $LegacyUrl @'
WITH defaults(setting_key,default_value) AS (
  VALUES ('finance.currency','VNĐ - Việt Nam Đồng'),
         ('finance.commissionRate','15'),
         ('finance.subscriptionPlan','NÂNG CAO'),
         ('api.stripeActive','true')
)
SELECT d.setting_key,COALESCE(s.setting_value,d.default_value)
FROM defaults d LEFT JOIN system_settings s ON s.setting_key=d.setting_key
ORDER BY d.setting_key
'@)

$transactionCount = [long]((Invoke-Psql $LegacyUrl "SELECT COUNT(*) FROM transactions" -join '').Trim())
$withdrawalCount = [long]((Invoke-Psql $LegacyUrl "SELECT COUNT(*) FROM withdrawal_requests" -join '').Trim())
$balanceCount = [long]((Invoke-Psql $LegacyUrl "SELECT COUNT(*) FROM organizer_profiles" -join '').Trim())
$settingsCount = [long]$settings.Count
$transactionChecksum = Canonical-Checksum $transactionRows
$withdrawalChecksum = Canonical-Checksum $withdrawalRows
$balanceChecksum = Canonical-Checksum $balanceRows
$settingsChecksum = Canonical-Checksum $settings
$transactionTotal = Invoke-Psql $LegacyUrl "SELECT COALESCE(SUM(amount),0) FROM transactions"
$withdrawalTotal = Invoke-Psql $LegacyUrl "SELECT COALESCE(SUM(amount),0) FROM withdrawal_requests"
$balanceTotal = Invoke-Psql $LegacyUrl "WITH x AS (SELECT e.organizer_id,COALESCE(SUM(r.final_amount) FILTER (WHERE r.status='CONFIRMED'),0) total FROM events e LEFT JOIN registrations r ON r.event_id=e.id GROUP BY e.organizer_id) SELECT COALESCE(SUM(total),0) FROM x"
$sourceTransactionTotal = ($transactionTotal -join '').Trim()
$sourceWithdrawalTotal = ($withdrawalTotal -join '').Trim()
$sourceBalanceTotal = ($balanceTotal -join '').Trim()

if (-not $Apply) {
    [pscustomobject]@{ mode='DRY_RUN'; transactions=$transactionCount; withdrawals=$withdrawalCount; balances=$balanceCount;
        settings=$settingsCount;
        transactionChecksum=$transactionChecksum; withdrawalChecksum=$withdrawalChecksum; balanceChecksum=$balanceChecksum;
        settingsChecksum=$settingsChecksum;
        transactionTotal=$sourceTransactionTotal; withdrawalTotal=$sourceWithdrawalTotal;
        balanceTotal=$sourceBalanceTotal } | ConvertTo-Json
    exit 0
}

# The operator is the only component with both connection strings. Payment
# itself never opens Legacy/Order/Ticket/User connections.
$transactionFile = [IO.Path]::GetTempFileName()
$withdrawalFile = [IO.Path]::GetTempFileName()
$balanceFile = [IO.Path]::GetTempFileName()
$settingsFile = [IO.Path]::GetTempFileName()
try {
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllLines($transactionFile, $transactionRows, $utf8NoBom)
    [IO.File]::WriteAllLines($withdrawalFile, $withdrawalRows, $utf8NoBom)
    [IO.File]::WriteAllLines($balanceFile, $balanceRows, $utf8NoBom)
    [IO.File]::WriteAllLines($settingsFile, $settings, $utf8NoBom)
    $tf = $transactionFile.Replace('\','/')
    $wf = $withdrawalFile.Replace('\','/')
    $bf = $balanceFile.Replace('\','/')
    $sf = $settingsFile.Replace('\','/')
    $sql = @"
BEGIN;
CREATE TEMP TABLE stage_transactions(id uuid,user_id uuid,organizer_id uuid,event_id uuid,event_title varchar(500),user_name varchar(200),user_email varchar(255),registration_id uuid,type varchar(30),status varchar(20),amount numeric(19,2),fee numeric(19,2),payment_method varchar(50),currency varchar(3),description varchar(500),reference varchar(200),created_at timestamptz,updated_at timestamptz);
\copy stage_transactions FROM '$tf' WITH (FORMAT csv, NULL '')
INSERT INTO transactions(id,user_id,organizer_id,event_id,event_title,user_name,user_email,registration_id,type,status,amount,fee,payment_method,currency,description,reference,created_at,updated_at)
SELECT * FROM stage_transactions ON CONFLICT (id) DO NOTHING;
CREATE TEMP TABLE stage_withdrawals(id uuid,organizer_id uuid,amount numeric(19,2),bank_account varchar(30),bank_name varchar(100),account_owner varchar(200),status varchar(20),note text,admin_note text,processed_by uuid,requested_at timestamptz,processed_at timestamptz,created_at timestamptz,updated_at timestamptz);
\copy stage_withdrawals FROM '$wf' WITH (FORMAT csv, NULL '')
INSERT INTO withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner,status,note,admin_note,processed_by,requested_at,processed_at,created_at,updated_at)
SELECT * FROM stage_withdrawals ON CONFLICT (id) DO NOTHING;
CREATE TEMP TABLE stage_balances(organizer_id uuid,total_revenue numeric(19,2),available_balance numeric(19,2),source_total_revenue numeric(19,2),source_available_balance numeric(19,2));
\copy stage_balances FROM '$bf' WITH (FORMAT csv, NULL '')
INSERT INTO organizer_finance_balances(organizer_id,total_revenue,available_balance,source_total_revenue,source_available_balance,backfilled_at)
SELECT organizer_id,total_revenue,available_balance,source_total_revenue,source_available_balance,now() FROM stage_balances
ON CONFLICT (organizer_id) DO UPDATE SET total_revenue=excluded.total_revenue,available_balance=excluded.available_balance,source_total_revenue=excluded.source_total_revenue,source_available_balance=excluded.source_available_balance,backfilled_at=now();
CREATE TEMP TABLE stage_settings(setting_key varchar(255),setting_value varchar(1000));
\copy stage_settings FROM '$sf' WITH (FORMAT csv, NULL '')
INSERT INTO payment_settings(setting_key,setting_value,owner,source_namespace)
SELECT setting_key,setting_value,'Payment',split_part(setting_key,'.',1) FROM stage_settings
ON CONFLICT (setting_key) DO UPDATE SET setting_value=excluded.setting_value,owner='Payment',source_namespace=excluded.source_namespace,updated_at=now();
INSERT INTO payment_migration_checkpoints(checkpoint_key,source_count,destination_count,source_checksum,destination_checksum,source_total,destination_total,status)
VALUES ('transactions',$transactionCount,0,'$transactionChecksum','',$sourceTransactionTotal,0,'PENDING'),
       ('withdrawals',$withdrawalCount,0,'$withdrawalChecksum','',$sourceWithdrawalTotal,0,'PENDING'),
       ('balances',$balanceCount,0,'$balanceChecksum','',$sourceBalanceTotal,0,'PENDING'),
       ('settings',$settingsCount,0,'$settingsChecksum','',0,0,'PENDING')
ON CONFLICT (checkpoint_key) DO UPDATE SET source_count=excluded.source_count,destination_count=excluded.destination_count,source_checksum=excluded.source_checksum,destination_checksum=excluded.destination_checksum,source_total=excluded.source_total,destination_total=excluded.destination_total,status=excluded.status,captured_at=now();
COMMIT;
"@
    $sqlFile = [IO.Path]::GetTempFileName(); $sql | Set-Content -LiteralPath $sqlFile -Encoding utf8
    & psql $PaymentUrl -v ON_ERROR_STOP=1 -f $sqlFile
    if ($LASTEXITCODE -ne 0) { throw 'Payment backfill failed' }
    $destinationTransactionRows = @(Invoke-Psql $PaymentUrl @'
SELECT id,user_id,organizer_id,event_id,event_title,user_name,user_email,registration_id,type,status,
       amount,fee,payment_method,currency,description,reference,created_at,updated_at
FROM transactions ORDER BY id
'@)
    $destinationWithdrawalRows = @(Invoke-Psql $PaymentUrl @'
SELECT id,organizer_id,amount,bank_account,bank_name,account_owner,status,note,
       admin_note,processed_by,requested_at,processed_at,created_at,updated_at
FROM withdrawal_requests ORDER BY id
'@)
    $destinationBalanceRows = @(Invoke-Psql $PaymentUrl @'
SELECT organizer_id,total_revenue,available_balance,source_total_revenue,source_available_balance
FROM organizer_finance_balances ORDER BY organizer_id
'@)
    $destinationSettingsRows = @(Invoke-Psql $PaymentUrl @'
SELECT setting_key,setting_value FROM payment_settings
WHERE setting_key IN ('finance.currency','finance.commissionRate','finance.subscriptionPlan','api.stripeActive')
ORDER BY setting_key
'@)
    $destinationTransactionChecksum = Canonical-Checksum $destinationTransactionRows
    $destinationWithdrawalChecksum = Canonical-Checksum $destinationWithdrawalRows
    $destinationBalanceChecksum = Canonical-Checksum $destinationBalanceRows
    $destinationSettingsChecksum = Canonical-Checksum $destinationSettingsRows
    $destinationTransactionTotal = (Invoke-Psql $PaymentUrl "SELECT COALESCE(SUM(amount),0) FROM transactions" -join '').Trim()
    $destinationWithdrawalTotal = (Invoke-Psql $PaymentUrl "SELECT COALESCE(SUM(amount),0) FROM withdrawal_requests" -join '').Trim()
    $destinationBalanceTotal = (Invoke-Psql $PaymentUrl "SELECT COALESCE(SUM(total_revenue),0) FROM organizer_finance_balances" -join '').Trim()
    $destinationTransactionCount = [long]((Invoke-Psql $PaymentUrl "SELECT COUNT(*) FROM transactions" -join '').Trim())
    $destinationWithdrawalCount = [long]((Invoke-Psql $PaymentUrl "SELECT COUNT(*) FROM withdrawal_requests" -join '').Trim())
    $destinationBalanceCount = [long]((Invoke-Psql $PaymentUrl "SELECT COUNT(*) FROM organizer_finance_balances" -join '').Trim())
    $destinationSettingsCount = [long]((Invoke-Psql $PaymentUrl "SELECT COUNT(*) FROM payment_settings WHERE setting_key IN ('finance.currency','finance.commissionRate','finance.subscriptionPlan','api.stripeActive')" -join '').Trim())
    if ($destinationTransactionCount -ne $transactionCount -or $destinationTransactionChecksum -ne $transactionChecksum) {
        throw "Transaction reconciliation failed: count/checksum mismatch"
    }
    if ([decimal]$destinationTransactionTotal -ne [decimal]$sourceTransactionTotal) {
        throw "Transaction reconciliation failed: amount total mismatch"
    }
    if ($destinationWithdrawalCount -ne $withdrawalCount -or $destinationWithdrawalChecksum -ne $withdrawalChecksum) {
        throw "Withdrawal reconciliation failed: count/checksum mismatch"
    }
    if ([decimal]$destinationWithdrawalTotal -ne [decimal]$sourceWithdrawalTotal) {
        throw "Withdrawal reconciliation failed: amount total mismatch"
    }
    if ($destinationBalanceCount -ne $balanceCount -or $destinationBalanceChecksum -ne $balanceChecksum) {
        throw "Balance reconciliation failed: count/checksum mismatch"
    }
    if ([decimal]$destinationBalanceTotal -ne [decimal]$sourceBalanceTotal) {
        throw "Balance reconciliation failed: amount total mismatch"
    }
    if ($destinationSettingsCount -ne $settingsCount -or $destinationSettingsChecksum -ne $settingsChecksum) {
        throw "Payment settings reconciliation failed: count/checksum mismatch"
    }
    # MATCH evidence is written only after count, canonical checksum, and amount totals were verified above.
    $verify = @"
BEGIN;
UPDATE payment_migration_checkpoints SET destination_count=$destinationTransactionCount,destination_checksum='$destinationTransactionChecksum',destination_total=$destinationTransactionTotal,status='MATCH',captured_at=now() WHERE checkpoint_key='transactions';
UPDATE payment_migration_checkpoints SET destination_count=$destinationWithdrawalCount,destination_checksum='$destinationWithdrawalChecksum',destination_total=$destinationWithdrawalTotal,status='MATCH',captured_at=now() WHERE checkpoint_key='withdrawals';
UPDATE payment_migration_checkpoints SET destination_count=$destinationBalanceCount,destination_checksum='$destinationBalanceChecksum',destination_total=$destinationBalanceTotal,status='MATCH',captured_at=now() WHERE checkpoint_key='balances';
UPDATE payment_migration_checkpoints SET destination_count=$destinationSettingsCount,destination_checksum='$destinationSettingsChecksum',status='MATCH',captured_at=now() WHERE checkpoint_key='settings';
INSERT INTO payment_reconciliation_manifest(id,checkpoint_key,source_system,source_count,destination_count,source_checksum,destination_checksum,source_total,destination_total,status,notes)
VALUES (gen_random_uuid(),'transactions','legacy-monolith',$transactionCount,$destinationTransactionCount,'$transactionChecksum','$destinationTransactionChecksum',$sourceTransactionTotal,$destinationTransactionTotal,'MATCH','Verified Phase 7 operator backfill'),
       (gen_random_uuid(),'withdrawals','legacy-monolith',$withdrawalCount,$destinationWithdrawalCount,'$withdrawalChecksum','$destinationWithdrawalChecksum',$sourceWithdrawalTotal,$destinationWithdrawalTotal,'MATCH','Verified withdrawal history backfill'),
       (gen_random_uuid(),'balances','legacy-monolith',$balanceCount,$destinationBalanceCount,'$balanceChecksum','$destinationBalanceChecksum',$sourceBalanceTotal,$destinationBalanceTotal,'MATCH','Verified recomputed projection; source profile values retained'),
       (gen_random_uuid(),'settings','legacy-monolith',$settingsCount,$destinationSettingsCount,'$settingsChecksum','$destinationSettingsChecksum',0,0,'MATCH','Verified Payment-owned settings inventory');
COMMIT;
"@
    $verifyFile = [IO.Path]::GetTempFileName(); $verify | Set-Content -LiteralPath $verifyFile -Encoding utf8
    & psql $PaymentUrl -v ON_ERROR_STOP=1 -f $verifyFile
    Remove-Item -LiteralPath $verifyFile -Force -ErrorAction SilentlyContinue
    if ($LASTEXITCODE -ne 0) { throw 'Payment reconciliation checkpoint update failed' }
    Write-Output 'PASS: Payment backfill applied; run the reconciliation query/checkpoint before enabling Gateway route.'
} finally {
    Remove-Item -LiteralPath $transactionFile,$withdrawalFile,$balanceFile,$settingsFile -Force -ErrorAction SilentlyContinue
}
