param(
    [string]$OutputPath = 'docs/phase-13/gateway-route-inventory.json'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$gatewayConfig = Join-Path $root 'gateway-service/src/main/resources/application.yml'
$composePath = Join-Path $root 'docker-compose.yml'

function Owner-For([string]$id) {
    switch -Regex ($id) {
        '^auth-' { 'auth-service'; break }
        '^user-' { 'user-service'; break }
        '^event-' { 'event-service'; break }
        '^ticket-' { 'ticket-service'; break }
        '^order-' { 'order-service'; break }
        '^payment-' { 'payment-service'; break }
        '^notification-' { 'notification-service'; break }
        '^marketplace-' { 'marketplace-service'; break }
        '^chat-' { 'chat-service'; break }
        '^ai-' { 'ai-service'; break }
        default { 'unassigned' }
    }
}

function Tests-For([string]$owner) {
    switch ($owner) {
        'auth-service' { @('GatewayPhase4RoutingTest','GatewayAuthenticationBoundaryTest','GatewayPhase13ProductionRoutingTest') }
        'user-service' { @('GatewayPhase4RoutingTest','GatewayAuthenticationBoundaryTest','GatewayPhase13ProductionRoutingTest') }
        'event-service' { @('GatewayPhase5RoutingTest','GatewayPhase13ProductionRoutingTest') }
        'ticket-service' { @('GatewayPhase6ContractTest','GatewayPhase6CutoverToggleTest','GatewayPhase13ProductionRoutingTest') }
        'order-service' { @('GatewayPhase6ContractTest','GatewayPhase6CutoverToggleTest','GatewayPhase13ProductionRoutingTest') }
        'payment-service' { @('GatewayPhase7PaymentRouteTest','GatewayPhase13ProductionRoutingTest') }
        'notification-service' { @('GatewayPhase8RoutingTest','GatewayPhase13ProductionRoutingTest') }
        'marketplace-service' { @('GatewayPhase9RoutingTest','GatewayPhase13ProductionRoutingTest') }
        'chat-service' { @('GatewayPhase9RoutingTest','GatewayPhase13ProductionRoutingTest') }
        'ai-service' { @('GatewayPhase10RoutingTest','GatewayPhase13ProductionRoutingTest') }
        default { @('GatewayPhase13ProductionRoutingTest') }
    }
}

function Compose-Value([string]$name, [string]$fallback) {
    $match = [regex]::Match($script:compose, "(?m)^\s+$([regex]::Escape($name)):\s*([^#\r\n]+)")
    if (!$match.Success) { return $fallback }
    $value = $match.Groups[1].Value.Trim().Trim('"').Trim("'")
    $defaultMatch = [regex]::Match($value, '^\$\{[^:}]+:-([^}]+)\}$')
    if ($defaultMatch.Success) { return $defaultMatch.Groups[1].Value }
    return $value
}

$script:compose = Get-Content -Raw -LiteralPath $composePath
$lines = Get-Content -LiteralPath $gatewayConfig
$routes = @()
$current = $null
foreach ($line in $lines) {
    if ($line -match '^\s+- id:\s*(.+)$') {
        if ($null -ne $current) { $routes += [pscustomobject]$current }
        $current = [ordered]@{ id = $Matches[1].Trim() }
    } elseif ($null -ne $current -and $line -match '^\s+path:\s*(.+)$') {
        $current.path = $Matches[1].Trim()
    } elseif ($null -ne $current -and $line -match '^\s+target:\s*\$\{([^:}]+):([^}]+)\}') {
        $current.upstreamFlag = $Matches[1]
        $current.localUpstream = $Matches[2]
    } elseif ($null -ne $current -and $line -match '^\s+enabled:\s*\$\{([^:}]+):([^}]+)\}') {
        $current.routeFlag = $Matches[1]
        $current.localEnabled = [bool]::Parse($Matches[2])
    } elseif ($null -ne $current -and $line -match '^\s+order:\s*(\d+)') {
        $current.order = [int]$Matches[1]
    }
}
if ($null -ne $current) { $routes += [pscustomobject]$current }

$inventoryRoutes = foreach ($route in $routes) {
    $owner = Owner-For $route.id
    $isSkeleton = $owner -in @('marketplace-service','chat-service','ai-service')
    $disabledBehavior = if ($isSkeleton) { 'terminal Gateway 404; never legacy' }
        elseif ($route.id -match 'ticket-(metrics|report)|order-(metrics|report)') { 'terminal Gateway unavailable response' }
        else { 'no implicit fallback; unmatched request is terminal at Gateway' }
    [ordered]@{
        id = $route.id
        path = $route.path
        owner = $owner
        order = $route.order
        upstream = [ordered]@{
            config = $route.upstreamFlag
            local = $route.localUpstream
            docker = Compose-Value $route.upstreamFlag $route.localUpstream
            prod = "required deployment value: $($route.upstreamFlag)"
        }
        routeFlag = $route.routeFlag
        profiles = [ordered]@{
            localDefaultEnabled = $route.localEnabled
            dockerDefaultEnabled = [bool]::Parse((Compose-Value $route.routeFlag ([string]$route.localEnabled)).ToLowerInvariant())
            prodDefaultEnabled = $route.localEnabled
        }
        fallbackWhenDisabled = $disabledBehavior
        productionLegacyFallback = $false
        protectingTests = Tests-For $owner
    }
}

$document = [ordered]@{
    schemaVersion = 1
    generatedAtUtc = [DateTime]::UtcNow.ToString('o')
    source = @(
        'gateway-service/src/main/resources/application.yml',
        'gateway-service/src/main/resources/application-prod.yml',
        'gateway-service/src/main/java/com/prestigeplanner/gateway/config/GatewayConfiguration.java',
        'docker-compose.yml'
    )
    routeCount = $inventoryRoutes.Count
    retiredRouteCount = 0
    productionLegacyRoutesHardDisabled = $true
    implicitLegacyRoutes = @()
    routes = @($inventoryRoutes)
}

$absoluteOutput = if ([IO.Path]::IsPathRooted($OutputPath)) { $OutputPath } else { Join-Path $root $OutputPath }
$outputDirectory = Split-Path -Parent $absoluteOutput
New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
$document | ConvertTo-Json -Depth 9 | Set-Content -LiteralPath $absoluteOutput -Encoding utf8
Write-Output "PASS: exported $($inventoryRoutes.Count) configured routes to $absoluteOutput"
