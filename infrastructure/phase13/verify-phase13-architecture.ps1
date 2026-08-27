$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$violations = [System.Collections.Generic.List[string]]::new()

function Require-Match([string]$path, [string]$pattern, [string]$message) {
    $text = Get-Content -Raw -LiteralPath (Join-Path $root $path)
    if ($text -notmatch $pattern) { $script:violations.Add($message) }
}

Require-Match 'gateway-service/src/main/java/com/prestigeplanner/gateway/config/GatewayConfiguration.java' 'phase9-skeleton-disabled-' 'Marketplace/Chat disabled routes are not terminal at Gateway.'

$serviceRoots = @('auth-service','user-service','event-service','ticket-service','order-service','payment-service','marketplace-service','notification-service','chat-service','ai-service','gateway-service')
foreach ($service in $serviceRoots) {
    $path = Join-Path $root $service
    $scanRoots = @(
        (Join-Path $path 'src/main'),
        (Join-Path $path 'src'),
        (Join-Path $path 'app')
    ) | Where-Object { Test-Path -LiteralPath $_ }
    $sourceFiles = @($scanRoots | ForEach-Object { Get-ChildItem -LiteralPath $_ -Recurse -File -ErrorAction SilentlyContinue } |
        Where-Object { $_.FullName -notmatch '[\\/](target|node_modules|\.venv|\.pytest_cache|src[\\/]test)[\\/]' -and $_.Extension -in @('.java','.xml','.yml','.yaml','.json','.js','.py') })
    foreach ($file in $sourceFiles) {
        $relative = $file.FullName.Substring($root.Length + 1).Replace('\','/')
        $text = Get-Content -Raw -LiteralPath $file.FullName
        if ($text -match '(?i)legacy-monolith|localhost:8099|legacydb|legacy_owner|com\.eventhub') {
            $violations.Add("New service legacy dependency marker: $relative")
        }
    }
    $pom = Join-Path $path 'pom.xml'
    if (Test-Path -LiteralPath $pom) {
        $pomText = Get-Content -Raw -LiteralPath $pom
        $dependencies = [regex]::Match($pomText, '(?s)<dependencies>(.*?)</dependencies>').Groups[1].Value
        if ($dependencies -match '<artifactId>legacy-monolith</artifactId>') {
            $violations.Add("Service Maven dependency on legacy-monolith: $service/pom.xml")
        }
    }
}

$activeFiles = @(
    'pom.xml',
    'docker-compose.yml',
    'infrastructure/phase2/postgres/bootstrap-core-databases.sh',
    'infrastructure/phase2/observability/prometheus.yml'
)
foreach ($relative in $activeFiles) {
    $text = Get-Content -Raw -LiteralPath (Join-Path $root $relative)
    if ($text -match '(?i)legacy-monolith|localhost:8099|legacydb|legacy_owner|com\.eventhub') {
        $violations.Add("Retired runtime marker in active build/deploy/bootstrap: $relative")
    }
}

$allowlistText = @((Get-Content -LiteralPath (Join-Path $root 'infrastructure/architecture/jpa-persistence-allowlist.txt'))) -join "`n"
if ($allowlistText.Trim().Length -ne 0) {
    $violations.Add('JPA persistence JDBC allowlist is not empty.')
}

if ($violations.Count -gt 0) {
    Write-Output 'FAIL: Phase 13 architecture guardrail'
    $violations | Sort-Object -Unique | ForEach-Object { Write-Output "- $_" }
    exit 13
}
Write-Output 'PASS: retired runtime is absent from active code/build/deploy/bootstrap; skeleton boundaries and JPA allowlist satisfy Phase 13'
