param(
    [Parameter(Mandatory=$true)][datetime]$DeltaFrom,
    [Parameter(Mandatory=$true)][switch]$ConfirmLegacyFrozen,
    [Parameter(Mandatory=$true)][string]$FreezeEvidenceFile,
    [string]$SnapshotDirectory = ".\infrastructure\phase6\evidence\cutover-$((Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ'))",
    [string]$EvidenceFile
)

$ErrorActionPreference = 'Stop'

$FreezeEvidenceFile = [IO.Path]::GetFullPath($FreezeEvidenceFile)
if (-not (Test-Path -LiteralPath $FreezeEvidenceFile)) { throw "Freeze evidence not found: $FreezeEvidenceFile" }
$freeze = Get-Content -Raw -LiteralPath $FreezeEvidenceFile | ConvertFrom-Json
if (-not $freeze.applied -or $freeze.mode -notin @('cutover','re-cutover')) { throw 'Freeze evidence must prove an applied cutover or re-cutover state' }
if ($freeze.state.LEGACY_TICKET_ORDER_WRITES_ENABLED -ne 'false' -or $freeze.state.TICKET_WRITES_ENABLED -ne 'true' -or $freeze.state.ORDER_WRITES_ENABLED -ne 'true') {
    throw 'Freeze evidence does not prove the expected Phase 6 writer state'
}
if (-not $ConfirmLegacyFrozen) { throw 'ConfirmLegacyFrozen is required before taking the rollback baseline' }
$legacy = if ($env:LEGACY_DATABASE_URL) { $env:LEGACY_DATABASE_URL } else { 'postgresql://legacy_owner:local-legacy-only@localhost:55432/legacydb' }
$SnapshotDirectory = [IO.Path]::GetFullPath($SnapshotDirectory)
New-Item -ItemType Directory -Path $SnapshotDirectory -Force | Out-Null

function Export-Ids([string]$table) {
    $file = Join-Path $SnapshotDirectory "$table.ids.csv"
    $escaped = $file.Replace("'", "''")
    & psql $legacy -v ON_ERROR_STOP=1 -c "\copy (SELECT id FROM $table ORDER BY id) TO '$escaped' WITH (FORMAT csv, HEADER false)" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "Baseline ID export failed: $table" }
    return $file
}
function Count-Rows([string]$table) {
    $value = & psql $legacy -At -v ON_ERROR_STOP=1 -c "SELECT count(*) FROM $table"
    if ($LASTEXITCODE -ne 0) { throw "Baseline count failed: $table" }
    return [long]($value -join '').Trim()
}

$tables = 'ticket_types','tickets','qr_codes','registrations'
$files = @{}
$counts = @{}
foreach ($table in $tables) {
    $files[$table] = Export-Ids $table
    $counts[$table] = Count-Rows $table
}
if (-not $EvidenceFile) { $EvidenceFile = Join-Path $SnapshotDirectory 'manifest.json' }
$manifest = [pscustomobject]@{
    phase = '6'
    purpose = 'cutover rollback baseline'
    deltaFrom = $DeltaFrom.ToUniversalTime().ToString('o')
    capturedAt = (Get-Date).ToUniversalTime().ToString('o')
    legacyWritesFrozen = $true
    freezeEvidence = (Resolve-Path $FreezeEvidenceFile).Path
    snapshotDirectory = $SnapshotDirectory
    files = [pscustomobject]$files
    counts = [pscustomobject]$counts
}
$manifest | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $EvidenceFile -Encoding UTF8
Write-Output "PASS: cutover rollback baseline captured at $SnapshotDirectory"
Write-Output "Manifest: $EvidenceFile"
