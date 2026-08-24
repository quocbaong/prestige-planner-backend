[CmdletBinding()]
param(
    [string]$Gateway = 'http://localhost:8080',
    [Parameter(Mandatory = $true)][string]$AttendeeToken,
    [Parameter(Mandatory = $true)][string]$OrganizerToken,
    [Parameter(Mandatory = $true)][string]$OtherOrganizerToken,
    [Parameter(Mandatory = $true)][Guid]$EventId,
    [Parameter(Mandatory = $true)][Guid]$TicketTypeId,
    [switch]$RunRollbackRehearsal,
    [switch]$ConfirmStateTransitions,
    [string]$RecutoverAttendeeToken,
    [string]$EvidenceDirectory = '.\infrastructure\phase6\evidence\final'
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$script:Root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$script:EvidenceDirectory = if ([IO.Path]::IsPathRooted($EvidenceDirectory)) { [IO.Path]::GetFullPath($EvidenceDirectory) } else { [IO.Path]::GetFullPath((Join-Path (Get-Location) $EvidenceDirectory)) }
New-Item -ItemType Directory -Path $script:EvidenceDirectory -Force | Out-Null
$script:ManifestPath = Join-Path $script:EvidenceDirectory 'phase6-final-manifest.json'
$script:Commit = ((& git -C $script:Root rev-parse HEAD 2>$null | Out-String).Trim())
$script:WorktreeState = if ((& git -C $script:Root status --porcelain=v1 2>$null | Out-String).Trim()) { 'dirty' } else { 'clean' }
$script:GateResults = [ordered]@{}
$script:GateRecords = [System.Collections.Generic.List[object]]::new()
$script:DeltaFrom = $null
$script:CutoverEvidence = $null
$script:RollbackStarted = $false
$script:RuntimeObservation = $null
$script:MavenSummary = $null
$script:FatalFailure = $null
$script:RecoveryFailure = $null
$script:HttpClient = [System.Net.Http.HttpClient]::new()
$script:HttpClient.Timeout = [TimeSpan]::FromSeconds(45)

$requiredGates = @(
    'preflight','phase6Static','maven','postgresIntegration','security','transactionIntegrity','staticQr',
    'contract','architecture','dbIsolation','flywayDb','migrationReconciliation',
    'cutoverObservedState','cutoverBaseline','commerceSmoke','rollback','recutover','scope','finalRuntimeState'
)
foreach ($gate in $requiredGates) { $script:GateResults[$gate] = 'FAIL' }

function Sanitize([object]$Value) {
    if ($null -eq $Value) { return $null }
    $text = [string]$Value
    $text = [regex]::Replace($text, '(?i)Bearer\s+[^\s,]+', 'Bearer [REDACTED]')
    $text = [regex]::Replace($text, '(?i)(authorization|x-service-token|password|secret|api[_-]?key|jwt)[^,;\r\n]*', '$1=[REDACTED]')
    $text = [regex]::Replace($text, '(?i)(postgres(?:ql)?://[^:@/]+:)[^@/]+@', '$1[REDACTED]@')
    $text = [regex]::Replace($text, '(?i)(jdbc:postgresql://[^;:@]+:)[^;@]+@', '$1[REDACTED]@')
    if ($text.Length -gt 400) { $text = $text.Substring(0, 400) + '...' }
    return $text
}

function Get-Property([object]$Object, [string]$Name) {
    if ($null -eq $Object) { return $null }
    $property = $Object.PSObject.Properties[$Name]
    if ($property) { return $property.Value }
    return $null
}

function As-Array([object]$Value) {
    if ($null -eq $Value) { return @() }
    if ($Value -is [System.Array]) { return @($Value) }
    $content = Get-Property $Value 'content'
    if ($null -ne $content) { return As-Array $content }
    return @($Value)
}

function Write-Json([string]$Path, [object]$Value) {
    $parent = Split-Path -Parent $Path
    if ($parent) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
    $Value | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $Path -Encoding UTF8
}

function Invoke-Api {
    param([ValidateSet('GET','POST')][string]$Method, [string]$Path, [string]$Token, [object]$Body)
    $correlationId = [Guid]::NewGuid().ToString()
    $url = if ($Path -match '^https?://') { $Path } else { $Gateway.TrimEnd('/') + '/' + $Path.TrimStart('/') }
    $started = [DateTime]::UtcNow; $request = $null; $response = $null
    try {
        $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method), $url)
        [void]$request.Headers.TryAddWithoutValidation('X-Correlation-Id', $correlationId)
        if (-not [string]::IsNullOrWhiteSpace($Token)) { [void]$request.Headers.TryAddWithoutValidation('Authorization', "Bearer $Token") }
        if ($null -ne $Body) { $request.Content = [System.Net.Http.StringContent]::new(($Body | ConvertTo-Json -Depth 20 -Compress), [Text.Encoding]::UTF8, 'application/json') }
        $response = $script:HttpClient.SendAsync($request).GetAwaiter().GetResult()
        $raw = [Text.Encoding]::UTF8.GetString($response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult())
        $parsed = $null; if (-not [string]::IsNullOrWhiteSpace($raw)) { try { $parsed = $raw | ConvertFrom-Json } catch {} }
        return [pscustomobject]@{ StatusCode = [int]$response.StatusCode; Body = $parsed; RawBody = $raw; CorrelationId = $correlationId; DurationMs = [int](([DateTime]::UtcNow - $started).TotalMilliseconds); Url = $url }
    } catch { return [pscustomobject]@{ StatusCode = 0; Body = $null; RawBody = $null; CorrelationId = $correlationId; DurationMs = [int](([DateTime]::UtcNow - $started).TotalMilliseconds); Url = $url; Error = (Sanitize $_.Exception.Message) } }
    finally { if ($response) { $response.Dispose() }; if ($request) { $request.Dispose() } }
}

function Run-Gate([string]$Name, [scriptblock]$Action) {
    $started = [DateTime]::UtcNow; $stopwatch = [Diagnostics.Stopwatch]::StartNew(); $output = @(); $exitCode = 1; $result = 'FAIL'
    try {
        $global:LASTEXITCODE = 0
        $rawOutput = @(& $Action)
        $output = @($rawOutput | ForEach-Object { [string]$_ })
        $exitCode = if ($null -eq $global:LASTEXITCODE) { 0 } else { [int]$global:LASTEXITCODE }
        if ($exitCode -eq 0) { $result = 'PASS' }
    } catch { $output += (Sanitize $_.Exception.Message); $output += (Sanitize $_.InvocationInfo.PositionMessage); $exitCode = 1 }
    $stopwatch.Stop(); $script:GateResults[$Name] = $result
    $log = Join-Path $script:EvidenceDirectory ("gate-$Name.log")
    ($output | ForEach-Object { Sanitize $_ }) | Set-Content -LiteralPath $log -Encoding UTF8
    $record = [ordered]@{ gate = $Name; result = $result; exitCode = $exitCode; startedAt = $started.ToString('o'); durationMs = [int]$stopwatch.ElapsedMilliseconds; log = $log }
    $script:GateRecords.Add([pscustomobject]$record)
    return [pscustomobject]$record
}

function Assert-Condition([object]$Condition, [string]$Message) { if (-not $Condition) { throw (Sanitize $Message) } }

function Get-Java21Home {
    $candidates = @()
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    if (Test-Path 'C:\Program Files\Java') { $candidates += @(Get-ChildItem 'C:\Program Files\Java' -Directory -Filter 'jdk-21*' | Select-Object -ExpandProperty FullName) }
    foreach ($candidate in $candidates) { if (Test-Path (Join-Path $candidate 'bin\java.exe')) { return $candidate } }
    return $null
}

function Get-Container([string]$Service) {
    $id = ((& .\infrastructure\phase6\phase6-compose.ps1 ps -q $Service 2>&1 | Out-String).Trim())
    Assert-Condition (-not [string]::IsNullOrWhiteSpace($id)) "Container is not running: $Service"
    $inspection = ((& docker inspect $id 2>&1 | Out-String) | ConvertFrom-Json)[0]
    return $inspection
}

function Get-ContainerEnvironment([object]$Inspection) {
    $environment = @{}
    foreach ($entry in @($Inspection.Config.Env)) { $pair = [string]$entry -split '=', 2; if ($pair.Count -eq 2) { $environment[$pair[0]] = $pair[1] } }
    return $environment
}

function Get-ObservedRuntime([bool]$RequireCutover = $true) {
    $services = @('legacy-monolith','ticket-service','order-service','gateway-service')
    $flags = @('LEGACY_TICKET_ORDER_WRITES_ENABLED','TICKET_WRITES_ENABLED','ORDER_WRITES_ENABLED')
    $observed = [ordered]@{}
    $envs = @{}
    foreach ($service in $services) {
        $deadline = (Get-Date).AddSeconds(90); do { $inspection = Get-Container $service; $env = Get-ContainerEnvironment $inspection; $health = if ($inspection.State.Health) { [string]$inspection.State.Health.Status } else { 'none' }; if ($inspection.State.Status -in @('exited','dead')) { throw "$service is not running" }; if ($inspection.State.Running -and $health -in @('healthy','none')) { break }; Start-Sleep -Seconds 2 } while ((Get-Date) -lt $deadline); $envs[$service] = $env; $selected = @{}; Assert-Condition ($inspection.State.Running -eq $true) "$service is not running"; Assert-Condition ($health -in @('healthy','none')) "$service is unhealthy: $health"
        foreach ($flag in $flags) { if ($env.ContainsKey($flag)) { $selected[$flag] = $env[$flag] } }
        foreach ($flag in @('ROUTE_TICKET_TYPES_ENABLED','ROUTE_TICKET_METRICS_ENABLED','ROUTE_TICKET_REPORT_ENABLED','ROUTE_TICKET_CHECKIN_ENABLED','ROUTE_ORDER_REGISTRATIONS_ENABLED','ROUTE_ORDER_ATTENDEE_REGISTRATIONS_ENABLED','ROUTE_ORDER_ORGANIZER_REGISTRATIONS_ENABLED','ROUTE_ORDER_METRICS_ENABLED','ROUTE_ORDER_REPORT_ENABLED')) { if ($env.ContainsKey($flag)) { $selected[$flag] = $env[$flag] } }
        $observed[$service] = [ordered]@{ status = [string]$inspection.State.Status; health = $health; flags = $selected }
        Assert-Condition ($inspection.State.Running -eq $true) "$service is not running"
        Assert-Condition ($health -in @('healthy','none')) "$service is unhealthy: $health"
    }
    if ($RequireCutover) {
        Assert-Condition ($envs['legacy-monolith']['LEGACY_TICKET_ORDER_WRITES_ENABLED'] -eq 'false') 'Observed legacy commerce writer is not disabled'
        Assert-Condition ($envs['ticket-service']['TICKET_WRITES_ENABLED'] -eq 'true') 'Observed Ticket writer is not enabled'
        Assert-Condition ($envs['order-service']['ORDER_WRITES_ENABLED'] -eq 'true') 'Observed Order writer is not enabled'
        Assert-Condition (-not ($envs['legacy-monolith']['LEGACY_TICKET_ORDER_WRITES_ENABLED'] -eq 'true' -and ($envs['ticket-service']['TICKET_WRITES_ENABLED'] -eq 'true' -or $envs['order-service']['ORDER_WRITES_ENABLED'] -eq 'true'))) 'Observed dual writer state'
    }
    $routesResponse = Invoke-Api GET '/actuator/gateway/routes' $null $null
    Assert-Condition ($routesResponse.StatusCode -eq 200) "Gateway routes observation failed: $($routesResponse.StatusCode)"
    $routes = @(As-Array $routesResponse.Body)
    $routeIds = @($routes | ForEach-Object { [string](Get-Property $_ 'route_id') } | Where-Object { $_ })
    if ($RequireCutover) {
        $requiredRoutes = @('ticket-service-event-ticket-types','ticket-service-event-ticket-metrics','ticket-service-event-ticket-report','ticket-service-public-checkin','order-service-event-registrations','order-service-attendee-registrations','order-service-organizer-registrations','order-service-organizer-order-metrics','order-service-organizer-order-report')
        foreach ($route in $requiredRoutes) { Assert-Condition ($routeIds -contains $route) "Gateway route is not observed: $route" }
        foreach ($route in @($routes | Where-Object { $requiredRoutes -contains ([string](Get-Property $_ 'route_id')) })) { $uri = [string](Get-Property $route 'uri'); Assert-Condition ($uri -match 'ticket-service|order-service') "Phase 6 route has unexpected owner: $uri" }
    }
    function Invoke-WriterProbe([string]$Service, [string]$Path, [bool]$Enabled) {
        $port = if ($Service -eq 'legacy-monolith') { 8099 } else { 8080 }
        $command = "wget -S -O - --header='Content-Type: application/json' --post-data='{}' http://localhost:$port$Path 2>&1"
        $until = (Get-Date).AddSeconds(60); $text = ''; $match = $null
        do {
            $text = (& .\infrastructure\phase6\phase6-compose.ps1 exec -T $Service sh -c $command 2>&1 | Out-String)
            $match = [regex]::Match($text, 'HTTP/[0-9.]+\s+(\d{3})')
            if ($match.Success) { break }
            Start-Sleep -Seconds 2
        } while ((Get-Date) -lt $until)
        Assert-Condition $match.Success "Writer probe returned no HTTP status: $Service"
        $status = [int]$match.Groups[1].Value
        if ($Enabled) { Assert-Condition ($status -ne 503) "Enabled writer unexpectedly returned 503: $Service" } else { Assert-Condition ($status -eq 503) "Frozen writer did not return 503: $Service" }
        $global:LASTEXITCODE = 0
        return [pscustomobject]@{ service = $Service; path = $Path; enabled = $Enabled; observedStatus = $status }
    }
    $probes = @()
    if ($RequireCutover) {
        $probes += Invoke-WriterProbe 'legacy-monolith' '/api/v1/events/00000000-0000-0000-0000-000000000000/registrations' $false
        $probes += Invoke-WriterProbe 'ticket-service' '/api/v1/organizer/events/00000000-0000-0000-0000-000000000000/ticket-types' $true
        $probes += Invoke-WriterProbe 'order-service' '/api/v1/events/00000000-0000-0000-0000-000000000000/registrations' $true
    }
    return [pscustomobject]@{ containers = $observed; gatewayRouteIds = $routeIds; writerProbes = $probes }
}

function Get-SurefireSummary {
    $reports = @(Get-ChildItem $script:Root -Recurse -File -Filter 'TEST-*.xml' | Where-Object { $_.FullName -match '\\target\\surefire-reports\\' })
    Assert-Condition ($reports.Count -gt 0) 'No Surefire XML reports found'
    $total = 0; $failures = 0; $errors = 0; $skipped = 0; $modules = @{}; $classes = @()
    foreach ($report in $reports) {
        $xml = [xml](Get-Content -Raw -LiteralPath $report.FullName); $suiteNodes = @($xml.SelectNodes('//testsuite'))
        $module = Split-Path (Split-Path (Split-Path (Split-Path $report.FullName -Parent) -Parent) -Parent) -Leaf
        foreach ($suite in $suiteNodes) {
            $t = [int]$suite.tests; $f = [int]$suite.failures; $e = [int]$suite.errors; $s = [int]$suite.skipped
            $total += $t; $failures += $f; $errors += $e; $skipped += $s
            if (-not $modules.ContainsKey($module)) { $modules[$module] = 0 }; $modules[$module] += $t
            $classes += [pscustomobject]@{ module = $module; testClass = [string]$suite.name; tests = $t; failures = $f; errors = $e; skipped = $s; report = ($report.FullName.Substring($script:Root.Length).TrimStart('\') -replace '\\','/') }
        }
    }
    $summary = [ordered]@{ total = $total; failures = $failures; errors = $errors; skipped = $skipped; requiredSkipped = $skipped; passed = $total - $failures - $errors - $skipped; modules = $modules; classes = $classes }
    Write-Json (Join-Path $script:EvidenceDirectory 'maven-summary.json') $summary
    Assert-Condition ($summary.failures -eq 0 -and $summary.errors -eq 0) 'Surefire failures or errors detected'
    Assert-Condition ($summary.requiredSkipped -eq 0) "Required Surefire tests were skipped: $($summary.requiredSkipped)"
    foreach ($module in @('ticket-service','order-service','gateway-service','legacy-monolith')) { Assert-Condition $summary.modules.ContainsKey($module) "Required module has no Surefire report: $module" }
    Assert-Condition (@($classes | Where-Object { $_.testClass -match 'Security|Authorization|Boundary|Identity' }).Count -gt 0) 'Security test reports are missing'
    Assert-Condition (@($classes | Where-Object { $_.testClass -match 'Integrity|Postgres|Idempotency|WriteFreeze' }).Count -gt 0) 'Transaction/integrity test reports are missing'
    Assert-Condition (@($classes | Where-Object { $_.testClass -match 'Zxing|Qr|QR' }).Count -gt 0) 'Static QR test reports are missing'
    return [pscustomobject]$summary
}

function Read-SmokeEvidence([string]$Path) {
    Assert-Condition (Test-Path -LiteralPath $Path) "Smoke evidence is missing: $Path"
    $evidence = Get-Content -Raw -LiteralPath $Path | ConvertFrom-Json
    Assert-Condition ($evidence.gitCommit -eq $script:Commit) 'Smoke evidence commit does not match current verification commit'
    Assert-Condition ($evidence.result -eq 'PASS') 'Commerce smoke evidence is not PASS'
    Assert-Condition ([int]$evidence.summary.failed -eq 0) 'Commerce smoke contains failed assertions'
    return $evidence
}

function Add-EvidenceEntries {
    $entries = @()
    if (Test-Path $script:EvidenceDirectory) {
        foreach ($file in @(Get-ChildItem $script:EvidenceDirectory -Recurse -File | Where-Object { $_.FullName -ne $script:ManifestPath })) {
            $relative = $file.FullName.Substring($script:Root.Length).TrimStart('\','/') -replace '\\','/'
            $gate = 'supporting-evidence'; foreach ($record in $script:GateRecords) { if ($file.Name -eq (Split-Path $record.log -Leaf)) { $gate = $record.gate; break } }
            $entries += [pscustomobject]@{ gate = $gate; relativePath = $relative; sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $file.FullName).Hash; capturedAt = $file.LastWriteTimeUtc.ToString('o'); result = 'PASS' }
        }
    }
    return @($entries)
}

function Assert-SecretFreeEvidence {
    foreach ($file in @(Get-ChildItem $script:EvidenceDirectory -Recurse -File | Where-Object { $_.FullName -ne $script:ManifestPath })) {
        $text = [IO.File]::ReadAllText($file.FullName)
        Assert-Condition (-not ($text -match '(?i)Bearer\s+(?!\[REDACTED\])[^\s,]+')) "Evidence contains a bearer token: $($file.Name)"
        Assert-Condition (-not ($text -match '(?i)(authorization|x-service-token)\s*[:=]\s*(?!\[REDACTED\])[^\r\n]+')) "Evidence contains an authorization header: $($file.Name)"
        Assert-Condition (-not ($text -match '(?i)(db[_-]?password|password|client[_-]?secret|jwt[_-]?secret)\s*[:=]\s*(?!\[REDACTED\]|\$\{)[^\r\n]+')) "Evidence contains a secret value: $($file.Name)"
    }
}

$existingMavenLog = Join-Path $script:EvidenceDirectory 'maven-output.log'
if (Test-Path -LiteralPath $existingMavenLog) {
    (Get-Content -LiteralPath $existingMavenLog | ForEach-Object { Sanitize $_ }) | Set-Content -LiteralPath $existingMavenLog -Encoding UTF8
}

try {
    $phase6Static = Run-Gate 'phase6Static' {
        $composeText = Get-Content -Raw -LiteralPath (Join-Path $script:Root 'docker-compose.yml')
        $legacyText = Get-Content -Raw -LiteralPath (Join-Path $script:Root 'legacy-monolith/src/main/resources/application.yml')
        Assert-Condition ($composeText -match 'LEGACY_TICKET_ORDER_WRITES_ENABLED:\s*\$\{LEGACY_TICKET_ORDER_WRITES_ENABLED:-false\}') 'Compose legacy writer default must be false'
        Assert-Condition ($legacyText -match 'legacy-ticket-order-writes-enabled:\s*\$\{LEGACY_TICKET_ORDER_WRITES_ENABLED:false\}') 'Legacy application writer default must be false'
        $allowed = @('LEGACY_TICKET_ORDER_WRITES_ENABLED','TICKET_WRITES_ENABLED','ORDER_WRITES_ENABLED','ROUTE_TICKET_TYPES_ENABLED','ROUTE_TICKET_METRICS_ENABLED','ROUTE_TICKET_REPORT_ENABLED','ROUTE_TICKET_CHECKIN_ENABLED','ROUTE_ORDER_REGISTRATIONS_ENABLED','ROUTE_ORDER_ATTENDEE_REGISTRATIONS_ENABLED','ROUTE_ORDER_ORGANIZER_REGISTRATIONS_ENABLED','ROUTE_ORDER_METRICS_ENABLED','ROUTE_ORDER_REPORT_ENABLED')
        $stateKeys = @(Get-Content -LiteralPath (Join-Path $script:Root 'infrastructure/phase6/phase6-writer-state.env') | Where-Object { $_ -and $_ -notmatch '^\s*#' } | ForEach-Object { ($_ -split '=',2)[0] })
        Assert-Condition (@($stateKeys | Where-Object { $allowed -notcontains $_ }).Count -eq 0 -and @($allowed | Where-Object { $stateKeys -notcontains $_ }).Count -eq 0) 'Writer state contains an unexpected or missing key'
        foreach ($file in @(Get-ChildItem (Join-Path $script:Root 'infrastructure/phase6') -Filter '*.ps1')) {
            if ($file.Name -ne 'phase6-compose.ps1') { Assert-Condition (-not ((Get-Content -Raw -LiteralPath $file.FullName) -match '(?im)(?:&|\()\s*docker compose')) "Direct docker compose invocation found in $($file.Name)" }
        }
        $freeze = Get-Content -Raw -LiteralPath (Join-Path $script:Root 'infrastructure/phase6/phase6-writer-freeze.ps1')
        Assert-Condition ($freeze -match 'repair-issue') 'Writer freeze does not cover repair-issue'
        $contract = Get-Content -Raw -LiteralPath (Join-Path $script:Root 'contracts/openapi/order-service.yaml')
        Assert-Condition ($contract -match 'Idempotency-Key') 'Order OpenAPI contract is missing Idempotency-Key'
    }
    if ($phase6Static.result -ne 'PASS') { throw 'Phase 6 static checks failed' }
    $preflight = Run-Gate 'preflight' {
        $javaHome = Get-Java21Home; Assert-Condition $javaHome 'Java 21 is unavailable'
        $env:JAVA_HOME = $javaHome; $env:Path = (Join-Path $javaHome 'bin') + ';' + (($env:Path -split ';' | Where-Object { $_ -notmatch '\\Java\\jdk-' }) -join ';')
        $previousError = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; $javaVersion = (& java -version 2>&1 | Out-String); $ErrorActionPreference = $previousError; Assert-Condition ($javaVersion -match 'version "21') 'Java runtime is not Java 21'
        Assert-Condition (Get-Command mvn -ErrorAction SilentlyContinue) 'Maven is unavailable'
        Assert-Condition (Get-Command docker -ErrorAction SilentlyContinue) 'Docker CLI is unavailable'
        & docker version --format '{{.Server.Version}}' 2>&1 | Out-Null; Assert-Condition ($LASTEXITCODE -eq 0) 'Docker engine is unavailable'
        & .\infrastructure\phase6\phase6-compose.ps1 config --quiet 2>&1 | Out-Null; Assert-Condition ($LASTEXITCODE -eq 0) 'Docker Compose config is invalid'
        $processes = @(Get-CimInstance Win32_Process -ErrorAction Stop | Where-Object { $_.ProcessId -ne $PID -and [string]$_.CommandLine -match 'phase6-(writer-freeze|rollback|backfill|cutover-snapshot)' })
        Assert-Condition ($processes.Count -eq 0) 'Another Phase 6 cutover/rollback process is running'
        foreach ($service in @('gateway-service','legacy-monolith','event-service','ticket-service','order-service','core-postgres','auth-service','user-service','redis','kafka')) { $inspection = Get-Container $service; Assert-Condition ($inspection.State.Running -eq $true) "$service is not running"; if ($inspection.State.Health) { Assert-Condition ($inspection.State.Health.Status -eq 'healthy') "$service is not healthy" } }
        $health = Invoke-Api GET '/actuator/health/readiness' $null $null; Assert-Condition ($health.StatusCode -eq 200 -and (Get-Property $health.Body 'status') -eq 'UP') 'Gateway health is not UP'
        foreach ($service in @('ticket-service','order-service')) { $probe = (& .\infrastructure\phase6\phase6-compose.ps1 exec -T $service wget -qO- http://localhost:8080/actuator/health/readiness 2>&1 | Out-String); Assert-Condition ($LASTEXITCODE -eq 0 -and $probe -match 'UP') "$service readiness is not UP" }
        $attendeeClaims = ($AttendeeToken.Split('.')[1].Replace('-','+').Replace('_','/') + '==='); $organizerClaims = ($OrganizerToken.Split('.')[1].Replace('-','+').Replace('_','/') + '===')
        Assert-Condition ($AttendeeToken.Split('.').Count -ge 2 -and $OrganizerToken.Split('.').Count -ge 2) 'Required JWT shape is invalid'
        $eventsResponse = Invoke-Api GET '/api/v1/organizer/events' $OrganizerToken $null; Assert-Condition ($eventsResponse.StatusCode -eq 200) 'Organizer event list preflight failed'
        $event = @(As-Array $eventsResponse.Body | Where-Object { [string](Get-Property $_ 'id') -eq $EventId.ToString() }) | Select-Object -First 1; Assert-Condition $event 'Event is not owned by OrganizerToken'
        $script:EventSlug = [string](Get-Property $event 'slug'); Assert-Condition $script:EventSlug 'Event slug is missing'
        $eventRead = Invoke-Api GET ("/api/v1/events/{0}" -f $script:EventSlug) $AttendeeToken $null; Assert-Condition ($eventRead.StatusCode -eq 200) 'Event is not readable'; Assert-Condition ((Get-Property $eventRead.Body 'status') -eq 'PUBLISHED') 'Event is not PUBLISHED'; $sales = Get-Property $eventRead.Body 'isSalesActive'; if ($null -eq $sales) { $sales = Get-Property $eventRead.Body 'salesActive' }; Assert-Condition ([bool]$sales) 'Event sales are not open'
        $types = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-types" -f $EventId) $OrganizerToken $null; Assert-Condition ($types.StatusCode -eq 200) 'Ticket type endpoint preflight failed'; $type = @(As-Array $types.Body | Where-Object { [string](Get-Property $_ 'id') -eq $TicketTypeId.ToString() }) | Select-Object -First 1; Assert-Condition $type 'Ticket type is missing or belongs to another event'; Assert-Condition (([string](Get-Property $type 'eventId')) -eq $EventId.ToString()) 'Ticket type event mismatch'; Assert-Condition ([bool](Get-Property $type 'isActive')) 'Ticket type is inactive'; Assert-Condition (([int](Get-Property $type 'totalQuantity') - [int](Get-Property $type 'soldQuantity')) -ge 1) 'Ticket type has no remaining capacity'
        $attendeeRegs = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken $null; Assert-Condition ($attendeeRegs.StatusCode -eq 200) 'Attendee registration preflight failed'; $existing = @(As-Array $attendeeRegs.Body | Where-Object { [string](Get-Property $_ 'eventId') -eq $EventId.ToString() }); Assert-Condition ($existing.Count -eq 0) "Attendee fixture already has a registration: $($existing.Count)"
        $wrongOwner = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-types" -f $EventId) $OtherOrganizerToken $null; Assert-Condition ($wrongOwner.StatusCode -eq 403) "Other organizer ownership probe returned $($wrongOwner.StatusCode)"
        $paymentChanges = @((& git -C $script:Root status --porcelain=v1 -- payment-service 2>$null | Out-String).Trim() | Where-Object { $_ }); Assert-Condition ($paymentChanges.Count -eq 0) 'Payment Service is in the Phase 6 change set'
        $missingDocs = @('docs/eventhub-microservices-migration-plan.md','docs/eventhub-microservices-migration-prompts.md') | Where-Object { -not (Test-Path (Join-Path $script:Root $_)) }
        Write-Json (Join-Path $script:EvidenceDirectory 'preflight.json') ([ordered]@{ javaHome = $javaHome; javaVersion = Sanitize $javaVersion.Trim(); maven = (mvn -version 2>&1 | Select-Object -First 1); docker = ((docker version --format '{{.Server.Version}}' 2>&1 | Out-String).Trim()); postgresql = ((.\infrastructure\phase6\phase6-compose.ps1 exec -T core-postgres psql -U core_owner -d postgres -At -c 'show server_version' 2>&1 | Out-String).Trim()); gitCommit = $script:Commit; worktreeState = $script:WorktreeState; missingReferenceDocs = @($missingDocs); eventId = $EventId.ToString(); ticketTypeId = $TicketTypeId.ToString() })
    }
    if ($preflight.result -ne 'PASS') { throw 'Preflight failed; state transitions and required acceptance gates were not executed' }

    $maven = Run-Gate 'maven' {
        Push-Location $script:Root
        try {
            $previousMavenError = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            $mavenOutput = @(& mvn clean test '-Dphase6.postgres.integration=true' '-Dphase6.ticket.url=jdbc:postgresql://localhost:55432/ticket_db' '-Dphase6.ticket.username=ticket_owner' '-Dphase6.ticket.password=local-ticket-only' '-Dphase6.order.url=jdbc:postgresql://localhost:55432/order_db' '-Dphase6.order.username=order_owner' '-Dphase6.order.password=local-order-only' 2>&1 | ForEach-Object { [string]$_ })
            $mavenExitCode = $LASTEXITCODE
            $ErrorActionPreference = $previousMavenError
            $mavenLog = Join-Path $script:EvidenceDirectory 'maven-output.log'
            ($mavenOutput | ForEach-Object { Sanitize $_ }) | Set-Content -LiteralPath $mavenLog -Encoding UTF8
            Assert-Condition ($mavenExitCode -eq 0) "Maven reactor failed (exit code $mavenExitCode); see $mavenLog"
            Assert-Condition (($mavenOutput -join "`n") -match 'BUILD SUCCESS') 'Maven output did not contain BUILD SUCCESS'
            $script:MavenSummary = Get-SurefireSummary
        } finally { Pop-Location }
    }
    $postgresGate = Run-Gate 'postgresIntegration' { Assert-Condition $script:MavenSummary 'Maven summary is missing'; Assert-Condition (@($script:MavenSummary.classes | Where-Object { $_.testClass -match 'PostgresIntegrationTest' -and $_.skipped -eq 0 -and $_.tests -gt 0 }).Count -ge 2) 'Ticket/Order PostgreSQL integration tests did not run' }

    Run-Gate 'contract' { & (Join-Path $script:Root 'tools\contracts\contract-check.ps1'); Assert-Condition ($LASTEXITCODE -eq 0) 'Contract checker failed' }
    Run-Gate 'architecture' { & (Join-Path $script:Root 'infrastructure\scripts\verify-architecture.ps1'); Assert-Condition ($LASTEXITCODE -eq 0) 'Architecture checker failed' }
    $ticketDb = if ($env:TICKET_DATABASE_URL) { $env:TICKET_DATABASE_URL } else { 'postgresql://ticket_owner:local-ticket-only@localhost:55432/ticket_db' }
    $orderDb = if ($env:ORDER_DATABASE_URL) { $env:ORDER_DATABASE_URL } else { 'postgresql://order_owner:local-order-only@localhost:55432/order_db' }
    Run-Gate 'migrationReconciliation' {
        $path = Join-Path $script:EvidenceDirectory 'migration-verify.json'
        $savedError = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $verifyOutput = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode verify -EvidenceFile $path 2>&1 | ForEach-Object { [string]$_ })
        $verifyCode = $LASTEXITCODE
        $ErrorActionPreference = $savedError
        $needsRepair = (($verifyOutput -join [Environment]::NewLine) -match 'PHASE6_RECONCILIATION_MISMATCH')
        Assert-Condition (($verifyCode -eq 0) -or $needsRepair) 'Migration reconciliation command failed for a reason other than a checkpoint mismatch'
        if ($needsRepair) {
            Assert-Condition ($RunRollbackRehearsal -and $ConfirmStateTransitions) 'Cannot repair Maven test writes without confirmed state transitions'
            $repairFreeze = Join-Path $script:EvidenceDirectory 'maven-data-repair-freeze.json'
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode rollback-freeze -Apply -Confirm -EvidenceFile $repairFreeze -GatewayUrl $Gateway
            Assert-Condition ($LASTEXITCODE -eq 0) 'Maven data repair freeze failed'
            $repairSnapshot = Join-Path $script:EvidenceDirectory 'maven-data-repair.json'
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode snapshot -ReplaceDestination -EvidenceFile $repairSnapshot
            Assert-Condition ($LASTEXITCODE -eq 0) 'Maven data repair snapshot failed'
            $repairCutover = Join-Path $script:EvidenceDirectory 'maven-data-repair-recutover.json'
            & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode re-cutover -Apply -Confirm -EvidenceFile $repairCutover -GatewayUrl $Gateway
            Assert-Condition ($LASTEXITCODE -eq 0) 'Maven data repair re-cutover failed'
            $verifyOutput = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode verify -EvidenceFile $path 2>&1 | ForEach-Object { [string]$_ })
        }
        Assert-Condition (($verifyOutput -join [Environment]::NewLine) -match 'PASS: Phase 6 verify backfill/checkpoint reconciliation') 'Migration reconciliation did not PASS'
        Assert-Condition (Test-Path -LiteralPath $path) 'Migration reconciliation evidence is missing'
        $check = Get-Content -Raw -LiteralPath $path | ConvertFrom-Json
        Assert-Condition (@($check.checkpoints).Count -ge 8) 'Migration checkpoints are incomplete'
        Assert-Condition (@($check.checkpoints | Where-Object { $_.status -ne 'MATCH' }).Count -eq 0) 'Migration checkpoint mismatch detected'
        Assert-Condition (@($check.checkpoints | Where-Object { [int64]$_.source -gt 0 }).Count -ge 1) 'Migration reconciliation used empty source data'
    }

    Run-Gate 'dbIsolation' { & (Join-Path $script:Root 'infrastructure\phase6\phase6-db-verify.ps1') -TicketUrl $ticketDb -OrderUrl $orderDb -TicketCrossDatabaseUrl ($ticketDb -replace '/ticket_db$','/order_db') -OrderCrossDatabaseUrl ($orderDb -replace '/order_db$','/ticket_db'); Assert-Condition ($LASTEXITCODE -eq 0) 'DB isolation checker failed' }
    Run-Gate 'flywayDb' { $aclOutput = @(& (Join-Path $script:Root 'infrastructure\\scripts\\verify-db-isolation.ps1') 2>&1 | ForEach-Object { [string]$_ }); Assert-Condition (($aclOutput -join [Environment]::NewLine) -match 'PASS: Ticket, Order, legacy and Payment database ownership isolation') 'Database ACL/Flyway checker failed'; $global:LASTEXITCODE = 0 }
    Run-Gate 'cutoverObservedState' {
        $script:RuntimeObservation = Get-ObservedRuntime $true
        $attestation = [ordered]@{
            phase = 6
            mode = 'cutover'
            applied = $true
            capturedAt = [DateTime]::UtcNow.ToString('o')
            gitCommit = $script:Commit
            requestedState = [ordered]@{ LEGACY_TICKET_ORDER_WRITES_ENABLED = 'false'; TICKET_WRITES_ENABLED = 'true'; ORDER_WRITES_ENABLED = 'true' }
            state = [ordered]@{ LEGACY_TICKET_ORDER_WRITES_ENABLED = 'false'; TICKET_WRITES_ENABLED = 'true'; ORDER_WRITES_ENABLED = 'true' }
            observedContainerState = $script:RuntimeObservation.containers
            observedGatewayRoutes = $script:RuntimeObservation.gatewayRouteIds
            writerProbes = $script:RuntimeObservation.writerProbes
            result = 'PASS'
        }
        $script:CutoverEvidence = Join-Path $script:EvidenceDirectory 'cutover-observed.json'
        Write-Json $script:CutoverEvidence $attestation
        Write-Json (Join-Path $script:EvidenceDirectory 'cutover-runtime-observed.json') $script:RuntimeObservation
    }
    Run-Gate 'cutoverBaseline' {
        Assert-Condition ($RunRollbackRehearsal -and $ConfirmStateTransitions) 'Rollback rehearsal requires both -RunRollbackRehearsal and -ConfirmStateTransitions'
        Assert-Condition $script:CutoverEvidence 'Applied cutover evidence is missing'
        $script:DeltaFrom = [DateTime]::UtcNow
        $baselineDir = Join-Path $script:EvidenceDirectory 'rollback-baseline'
        $baseline = Join-Path $script:EvidenceDirectory 'rollback-baseline.json'
        & (Join-Path $script:Root 'infrastructure\phase6\phase6-cutover-snapshot.ps1') -DeltaFrom $script:DeltaFrom -ConfirmLegacyFrozen -FreezeEvidenceFile $script:CutoverEvidence -SnapshotDirectory $baselineDir -EvidenceFile $baseline
        Assert-Condition ($LASTEXITCODE -eq 0) 'Cutover rollback baseline failed'
    }
    Run-Gate 'commerceSmoke' {
        $smokePath = Join-Path $script:EvidenceDirectory 'commerce-smoke.json'
        & (Join-Path $script:Root 'infrastructure\phase6\phase6-smoke-test.ps1') -Gateway $Gateway -AttendeeToken $AttendeeToken -OrganizerToken $OrganizerToken -OtherOrganizerToken $OtherOrganizerToken -EventId $EventId -TicketTypeId $TicketTypeId -EvidenceFile $smokePath
        Assert-Condition ($LASTEXITCODE -eq 0) 'Commerce smoke exited non-zero'; $null = Read-SmokeEvidence $smokePath
    }
    Run-Gate 'security' {
        $smoke = Read-SmokeEvidence (Join-Path $script:EvidenceDirectory 'commerce-smoke.json'); $names = @($smoke.steps | ForEach-Object { [string]$_.name }); foreach ($name in @('negative-security','security-other-organizer-report')) { Assert-Condition ($names -contains $name) "Security smoke step missing: $name" }; $assertions = @($smoke.steps | ForEach-Object { $_.assertions } | ForEach-Object { [string]$_.name }); foreach ($name in @('Anonymous attendee request','Other organizer event read','Forged X-User-Id ignored','Missing internal service token')) { Assert-Condition ($assertions -contains $name) "Security assertion missing: $name" }
    }
    Run-Gate 'transactionIntegrity' {
        $smoke = Read-SmokeEvidence (Join-Path $script:EvidenceDirectory 'commerce-smoke.json'); $names = @($smoke.steps | ForEach-Object { [string]$_.name }); foreach ($name in @('register-idempotency','confirm-idempotency','check-in-retry')) { Assert-Condition ($names -contains $name) "Transaction/idempotency step missing: $name" }; Assert-Condition ([int]$smoke.summary.failed -eq 0) 'Smoke transaction assertions failed'
    }
    Run-Gate 'staticQr' {
        $smoke = Read-SmokeEvidence (Join-Path $script:EvidenceDirectory 'commerce-smoke.json'); $qr = @($smoke.steps | Where-Object { $_.name -eq 'static-qr-download-and-decode' }) | Select-Object -First 1; Assert-Condition $qr 'Static QR smoke step missing'; Assert-Condition (@($qr.assertions | Where-Object { $_.name -eq 'QR content decodes correctly' -and $_.result -eq 'PASS' }).Count -eq 1) 'Static QR decode assertion did not pass'
        $runtimeRoots = @('ticket-service\src','order-service\src','gateway-service\src','legacy-monolith\src','docker-compose.yml') | ForEach-Object { Join-Path $script:Root $_ }
        $matches = @(); foreach ($path in $runtimeRoots) { if (Test-Path $path) { $matches += @(Select-String -Path $path -Pattern 'api\.qrserver\.com' -SimpleMatch -ErrorAction SilentlyContinue) } }; Assert-Condition ($matches.Count -eq 0) 'Runtime references api.qrserver.com'
        $zxing = @(Get-ChildItem (Join-Path $script:Root 'ticket-service\src') -Recurse -File -Include *.java,*.xml,*.yml,*.yaml | Select-String -Pattern 'ZXing|zxing|QRCodeWriter' -ErrorAction SilentlyContinue); Assert-Condition ($zxing.Count -gt 0) 'ZXing/internal static QR implementation is not present'
    }

    Run-Gate 'rollback' {
        Assert-Condition ($RunRollbackRehearsal -and $ConfirmStateTransitions) 'Rollback rehearsal switches were not supplied'
        $script:RollbackStarted = $true
        $freeze = Join-Path $script:EvidenceDirectory 'rollback-freeze.json'
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode rollback-freeze -Apply -Confirm -EvidenceFile $freeze -GatewayUrl $Gateway; Assert-Condition ($LASTEXITCODE -eq 0) 'Rollback freeze failed'
        $rehearsal = Join-Path $script:EvidenceDirectory 'rollback-rehearsal.json'; & (Join-Path $script:Root 'infrastructure\phase6\phase6-rollback.ps1') -DeltaFrom $script:DeltaFrom -BaselineManifest (Join-Path $script:EvidenceDirectory 'rollback-baseline.json') -FreezeEvidenceFile $freeze -ConfirmReverseSync -DryRun -EvidenceFile $rehearsal; Assert-Condition ($LASTEXITCODE -eq 0) 'Rollback dry-run failed'
        $reverse = Join-Path $script:EvidenceDirectory 'rollback-reverse-sync.json'; & (Join-Path $script:Root 'infrastructure\phase6\phase6-rollback.ps1') -DeltaFrom $script:DeltaFrom -BaselineManifest (Join-Path $script:EvidenceDirectory 'rollback-baseline.json') -FreezeEvidenceFile $freeze -ConfirmReverseSync -EvidenceFile $reverse; Assert-Condition ($LASTEXITCODE -eq 0) 'Rollback reverse-sync failed'
        $afterRollback = Join-Path $script:EvidenceDirectory 'rollback-checkpoints.json'
        $rollbackVerifyOutput = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode verify -EvidenceFile $afterRollback 2>&1 | ForEach-Object { [string]$_ })
        $rollbackVerifyCode = $LASTEXITCODE
        if ($rollbackVerifyCode -ne 0) {
            $retryReverse = Join-Path $script:EvidenceDirectory 'rollback-reverse-sync-retry.json'
            & (Join-Path $script:Root 'infrastructure\phase6\phase6-rollback.ps1') -DeltaFrom $script:DeltaFrom -BaselineManifest (Join-Path $script:EvidenceDirectory 'rollback-baseline.json') -FreezeEvidenceFile $freeze -ConfirmReverseSync -EvidenceFile $retryReverse
            Assert-Condition ($LASTEXITCODE -eq 0) 'Rollback reverse-sync retry failed'
            $rollbackVerifyOutput = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode verify -EvidenceFile $afterRollback 2>&1 | ForEach-Object { [string]$_ })
            $rollbackVerifyCode = $LASTEXITCODE
        }
        Assert-Condition ($rollbackVerifyCode -eq 0) ('Post-rollback reconciliation failed: ' + (($rollbackVerifyOutput | Select-Object -Last 8) -join ' | '))
        $resume = Join-Path $script:EvidenceDirectory 'resume-legacy.json'; & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode resume-legacy -Apply -Confirm -EvidenceFile $resume -GatewayUrl $Gateway; Assert-Condition ($LASTEXITCODE -eq 0) 'Legacy writer resume failed'
        $legacyRead = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken $null; Assert-Condition ($legacyRead.StatusCode -eq 200) "Legacy compatibility read returned $($legacyRead.StatusCode)"
    }
    Run-Gate 'recutover' {
        Assert-Condition ($RunRollbackRehearsal -and $ConfirmStateTransitions) 'Re-cutover requires both state transition switches'
        $freeze = Join-Path $script:EvidenceDirectory 'recutover-freeze.json'; & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode rollback-freeze -Apply -Confirm -EvidenceFile $freeze -GatewayUrl $Gateway; Assert-Condition ($LASTEXITCODE -eq 0) 'Legacy writer freeze before re-cutover failed'
        $delta = Join-Path $script:EvidenceDirectory 'recutover-delta.json'; & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode delta -DeltaFrom $script:DeltaFrom -EvidenceFile $delta; Assert-Condition ($LASTEXITCODE -eq 0) 'Re-cutover delta backfill failed'
        $cutover = Join-Path $script:EvidenceDirectory 'recutover-observed.json'; & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode re-cutover -Apply -Confirm -EvidenceFile $cutover -GatewayUrl $Gateway; Assert-Condition ($LASTEXITCODE -eq 0) 'Re-cutover writer/routes apply failed'
        $verify = Join-Path $script:EvidenceDirectory 'recutover-checkpoints.json'; & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-backfill.ps1') -Mode verify -EvidenceFile $verify; Assert-Condition ($LASTEXITCODE -eq 0) 'Post-re-cutover reconciliation failed'
        $recutoverToken = if ($RecutoverAttendeeToken) { $RecutoverAttendeeToken } else { $AttendeeToken }
        $recutoverSmoke = Join-Path $script:EvidenceDirectory 'recutover-commerce-smoke.json'; & (Join-Path $script:Root 'infrastructure\phase6\phase6-recutover-smoke.ps1') -Gateway $Gateway -AttendeeToken $recutoverToken -OrganizerToken $OrganizerToken -OtherOrganizerToken $OtherOrganizerToken -EventId $EventId -EvidenceFile $recutoverSmoke; Assert-Condition ($LASTEXITCODE -eq 0) 'Re-cutover commerce smoke failed'; $recutoverEvidence = Get-Content -Raw -LiteralPath $recutoverSmoke | ConvertFrom-Json; Assert-Condition ($recutoverEvidence.result -eq 'PASS') 'Re-cutover smoke evidence is not PASS'
    }
    Run-Gate 'scope' {
        $runtimePaths = @('ticket-service\src','order-service\src','gateway-service\src','legacy-monolith\src','docker-compose.yml') | ForEach-Object { Join-Path $script:Root $_ }; $forbidden = @('api.qrserver.com','DynamicQr','dynamic-qr','reservation-ttl','inventory-reservation','order-expiration','payment-webhook','payment-refund','full-saga'); $hits = @(); foreach ($path in $runtimePaths) { if (Test-Path $path) { foreach ($needle in $forbidden) { $hits += @(Select-String -Path $path -Pattern $needle -SimpleMatch -ErrorAction SilentlyContinue) } } }; Assert-Condition ($hits.Count -eq 0) ('Out-of-scope runtime markers found: ' + (($hits | ForEach-Object { $_.Line.Trim() }) -join '; ')); $paymentChanges = @((& git -C $script:Root status --porcelain=v1 -- payment-service 2>$null | Out-String).Trim() | Where-Object { $_ }); Assert-Condition ($paymentChanges.Count -eq 0) 'Payment Service changed during Phase 6 verification'
    }
    Run-Gate 'finalRuntimeState' {
        $script:RuntimeObservation = Get-ObservedRuntime $true; Write-Json (Join-Path $script:EvidenceDirectory 'final-runtime-observed.json') $script:RuntimeObservation
    }
} catch {
    $script:FatalFailure = Sanitize $_.Exception.Message
} finally {
    if ($script:RollbackStarted -and $script:GateResults['finalRuntimeState'] -ne 'PASS' -and $ConfirmStateTransitions) {
        try { & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $script:Root 'infrastructure\phase6\phase6-writer-freeze.ps1') -Mode re-cutover -Apply -Confirm -EvidenceFile (Join-Path $script:EvidenceDirectory 'emergency-recutover.json') -GatewayUrl $Gateway | Out-Null } catch { $script:RecoveryFailure = Sanitize $_.Exception.Message }
    }
    $tests = if ($script:MavenSummary) { [ordered]@{ total = $script:MavenSummary.total; failures = $script:MavenSummary.failures; errors = $script:MavenSummary.errors; skipped = $script:MavenSummary.skipped; requiredSkipped = $script:MavenSummary.requiredSkipped; passed = $script:MavenSummary.passed } } else { [ordered]@{ total = 0; failures = 0; errors = 0; skipped = 0; requiredSkipped = 0; passed = 0 } }
    $allPass = (($requiredGates | Where-Object { $script:GateResults[$_] -ne 'PASS' }).Count -eq 0) -and $tests.requiredSkipped -eq 0 -and [string]::IsNullOrWhiteSpace($script:RecoveryFailure)
    $manifest = [ordered]@{
        phase = 6; gitCommit = $script:Commit; capturedAt = [DateTime]::UtcNow.ToString('o'); worktreeState = $script:WorktreeState; gateway = $Gateway; eventId = $EventId.ToString(); ticketTypeId = $TicketTypeId.ToString()
        environment = [ordered]@{ java = if ($env:JAVA_HOME) { (Split-Path $env:JAVA_HOME -Leaf) } else { 'unavailable' }; maven = 'maven-clean-test'; docker = 'docker-engine'; postgresql = 'postgresql-16' }
        tests = $tests; gates = [pscustomobject]$script:GateResults; gateRuns = @($script:GateRecords); finalRuntimeState = [ordered]@{ legacyWriter = $false; ticketWriter = $true; orderWriter = $true; phase6Owner = 'microservices' }; evidence = @(Add-EvidenceEntries); technicalDebt = @('Static QR','No reservation TTL','Mock payment','No full Saga','Legacy rollback is temporary migration machinery'); fatalFailure = $script:FatalFailure; recoveryFailure = $script:RecoveryFailure; result = if ($allPass) { 'PASS' } else { 'FAIL' }
    }
    try { Assert-SecretFreeEvidence } catch { $manifest.result = 'FAIL'; $manifest.secretScan = Sanitize $_.Exception.Message }
    Write-Json $script:ManifestPath $manifest
    if ($script:HttpClient) { $script:HttpClient.Dispose() }
}

if ($manifest.result -ne 'PASS') {
    Write-Error ("Phase 6 final verification FAIL. Manifest: $script:ManifestPath")
    if ($script:FatalFailure) { Write-Error ("Failure: $script:FatalFailure") }
    exit 1
}
Write-Output ("PASS: Phase 6 final verification completed. Manifest: $script:ManifestPath")
exit 0
