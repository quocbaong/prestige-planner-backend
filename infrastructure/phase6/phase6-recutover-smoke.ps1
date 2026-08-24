[CmdletBinding()]
param(
    [string]$Gateway = 'http://localhost:8080',
    [Parameter(Mandatory = $true)][string]$AttendeeToken,
    [Parameter(Mandatory = $true)][string]$OrganizerToken,
    [Parameter(Mandatory = $true)][string]$OtherOrganizerToken,
    [Parameter(Mandatory = $true)][Guid]$EventId,
    [string]$EvidenceFile = '.\infrastructure\phase6\evidence\final\recutover-commerce-smoke.json'
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$script:Client = [System.Net.Http.HttpClient]::new()
$script:Client.Timeout = [TimeSpan]::FromSeconds(45)
$script:Evidence = [ordered]@{
    phase = 6
    purpose = 're-cutover commerce smoke'
    capturedAt = [DateTime]::UtcNow.ToString('o')
    gitCommit = ((& git rev-parse HEAD 2>$null | Out-String).Trim())
    gateway = $Gateway
    eventId = $EventId.ToString()
    steps = @()
    summary = [ordered]@{ passed = 0; failed = 0 }
    paymentProvider = 'MOCK'
    realPaymentProviderCalled = $false
    result = 'FAIL'
}

function Sanitize([object]$Value) {
    if ($null -eq $Value) { return $null }
    $text = [string]$Value
    $text = [regex]::Replace($text, '(?i)Bearer\s+[^\s,]+', 'Bearer [REDACTED]')
    $text = [regex]::Replace($text, '(?i)(authorization|x-service-token|password|secret|api[_-]?key|jwt)[^,;\r\n]*', '$1=[REDACTED]')
    $text = [regex]::Replace($text, '(?i)(postgres(?:ql)?://[^:@/]+:)[^@/]+@', '$1[REDACTED]@')
    $text = [regex]::Replace($text, '(?i)QR-[A-Za-z0-9-]+', 'QR-[REDACTED]')
    if ($text.Length -gt 240) { $text = $text.Substring(0, 240) + '...' }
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

function Header-Value([object]$Headers, [string]$Name) {
    foreach ($key in $Headers.Keys) { if ([string]$key -ieq $Name) { return $Headers[$key] } }
    return $null
}

function Invoke-Api {
    param(
        [Parameter(Mandatory = $true)][ValidateSet('GET','POST')][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$Token,
        [object]$Body,
        [switch]$Binary
    )
    $correlationId = [Guid]::NewGuid().ToString()
    $url = if ($Path -match '^https?://') { $Path } else { $Gateway.TrimEnd('/') + '/' + $Path.TrimStart('/') }
    $started = [DateTime]::UtcNow
    $request = $null; $response = $null
    try {
        $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method), $url)
        [void]$request.Headers.TryAddWithoutValidation('X-Correlation-Id', $correlationId)
        if (-not [string]::IsNullOrWhiteSpace($Token)) { [void]$request.Headers.TryAddWithoutValidation('Authorization', "Bearer $Token") }
        if ($null -ne $Body) {
            $request.Content = [System.Net.Http.StringContent]::new(($Body | ConvertTo-Json -Depth 20 -Compress), [Text.Encoding]::UTF8, 'application/json')
        }
        $response = $script:Client.SendAsync($request).GetAwaiter().GetResult()
        $bytes = $response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
        $headers = [ordered]@{}
        foreach ($header in $response.Headers) { $headers[$header.Key] = ($header.Value -join ',') }
        foreach ($header in $response.Content.Headers) { $headers[$header.Key] = ($header.Value -join ',') }
        $raw = if ($Binary) { $null } else { [Text.Encoding]::UTF8.GetString($bytes) }
        $bodyValue = if ($Binary) { $bytes } elseif ([string]::IsNullOrWhiteSpace($raw)) { $null } else { try { $raw | ConvertFrom-Json } catch { $null } }
        return [pscustomobject]@{ StatusCode = [int]$response.StatusCode; Headers = $headers; Body = $bodyValue; RawBody = $raw; DurationMs = [int](([DateTime]::UtcNow - $started).TotalMilliseconds); CorrelationId = $correlationId; Url = $url }
    } catch {
        return [pscustomobject]@{ StatusCode = 0; Headers = @{}; Body = $null; RawBody = $null; DurationMs = [int](([DateTime]::UtcNow - $started).TotalMilliseconds); CorrelationId = $correlationId; Url = $url; Error = (Sanitize $_.Exception.Message) }
    } finally {
        if ($response) { $response.Dispose() }
        if ($request) { $request.Dispose() }
    }
}

function Assert-Value([string]$Name, [object]$Expected, [object]$Actual, [bool]$Passed) {
    $record = [ordered]@{ name = $Name; expected = Sanitize $Expected; actual = Sanitize $Actual; result = if ($Passed) { 'PASS' } else { 'FAIL' } }
    if ($script:CurrentStep) { $script:CurrentStep.assertions += ,([pscustomobject]$record) }
    if ($Passed) { $script:Evidence.summary.passed++ } else { $script:Evidence.summary.failed++; throw "Assertion failed: $Name" }
}
function Assert-Equal([object]$Expected, [object]$Actual, [string]$Name) { Assert-Value $Name $Expected $Actual ($Expected -eq $Actual) }
function Assert-Status($Response, [int[]]$Expected, [string]$Name) { $actual = if ($Response) { [int]$Response.StatusCode } else { 0 }; Assert-Value $Name ($Expected -join ', ') $actual ($Expected -contains $actual) }
function Assert-True([bool]$Condition, [string]$Name, [object]$Expected = $true, [object]$Actual = $Condition) { Assert-Value $Name $Expected $Actual $Condition }
function Assert-NotNull([object]$Actual, [string]$Name) { Assert-True ($null -ne $Actual -and [string]$Actual -ne '') $Name 'not-null' ([bool]($null -ne $Actual -and [string]$Actual -ne '')) }
function Add-Step([string]$Name, [object]$Response, [string]$Result, [string]$ErrorMessage = $null) {
    $step = [ordered]@{ name = $Name; statusCode = if ($Response) { [int]$Response.StatusCode } else { $null }; durationMs = if ($Response) { [int]$Response.DurationMs } else { $null }; correlationId = if ($Response) { [string]$Response.CorrelationId } else { $null }; assertions = if ($script:CurrentStep) { @($script:CurrentStep.assertions) } else { @() }; result = $Result }
    if ($ErrorMessage) { $step.error = Sanitize $ErrorMessage }
    $script:Evidence.steps += ,([pscustomobject]$step)
}
function Run-Step([string]$Name, [scriptblock]$Action) {
    $script:CurrentStep = [ordered]@{ name = $Name; assertions = @() }; $response = $null
    try { $response = & $Action; Add-Step $Name $response 'PASS'; return $response }
    catch { Add-Step $Name $response 'FAIL' $_.Exception.Message; throw }
    finally { $script:CurrentStep = $null }
}
function Get-JwtClaims([string]$Token) {
    $part = $Token.Split('.')[1].Replace('-', '+').Replace('_', '/'); while (($part.Length % 4) -ne 0) { $part += '=' }; return ([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($part)) | ConvertFrom-Json)
}

function Wait-GatewayReady([int]$TimeoutSeconds = 90) {
    $until = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $health = Invoke-Api GET '/actuator/health/readiness' $null $null
        if ($health.StatusCode -eq 200 -and (Get-Property $health.Body 'status') -eq 'UP') { return }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $until)
    throw 'Gateway readiness did not return UP after re-cutover'
}
try {
    Wait-GatewayReady
    $attendee = Get-JwtClaims $AttendeeToken
    $organizer = Get-JwtClaims $OrganizerToken
    $other = Get-JwtClaims $OtherOrganizerToken
    Run-Step 'identity-contract' {
        Assert-True ((Get-Property $attendee 'role') -eq 'ATTENDEE') 'Attendee role' 'ATTENDEE' (Get-Property $attendee 'role')
        Assert-True ((Get-Property $organizer 'role') -eq 'ORGANIZER') 'Organizer role' 'ORGANIZER' (Get-Property $organizer 'role')
        Assert-True ((Get-Property $organizer 'userId') -ne (Get-Property $other 'userId')) 'Distinct organizers' $true $true
        [pscustomobject]@{ StatusCode = 200; DurationMs = 0; CorrelationId = [Guid]::NewGuid().ToString() }
    } | Out-Null

    $read = Run-Step 'preserved-attendee-registration' {
        $r = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken
        Assert-Status $r @(200) 'Attendee registrations read'
        $matches = @(As-Array $r.Body | Where-Object { [string](Get-Property $_ 'eventId') -eq $EventId.ToString() })
        Assert-True ($matches.Count -eq 1) 'No duplicate registration after re-cutover' 1 $matches.Count
        $registration = $matches[0]
        Assert-Equal 'CONFIRMED' (Get-Property $registration 'status') 'Registration remains confirmed'
        $script:RegistrationId = [Guid]::Parse([string](Get-Property $registration 'id'))
        $r
    }

    $detail = Run-Step 'preserved-ticket-contract' {
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/registrations/{1}" -f $EventId,$script:RegistrationId) $OrganizerToken
        Assert-Status $r @(200) 'Organizer registration detail after re-cutover'
        $tickets = @(As-Array (Get-Property $r.Body 'tickets'))
        Assert-True ($tickets.Count -eq 1) 'No duplicate ticket after re-cutover' 1 $tickets.Count
        $ticket = $tickets[0]
        Assert-Equal 'USED' (Get-Property $ticket 'status') 'Check-in status preserved'
        Assert-NotNull (Get-Property $ticket 'checkedInAt') 'checkedInAt preserved'
        Assert-NotNull (Get-Property $ticket 'ticketCode') 'ticketCode preserved'
        Assert-NotNull (Get-Property $ticket 'qrCodeToken') 'qrCodeToken preserved'
        Assert-NotNull (Get-Property $ticket 'qrImageUrl') 'qrImageUrl preserved'
        $script:CheckedInAt = [string](Get-Property $ticket 'checkedInAt')
        $script:QrToken = [string](Get-Property $ticket 'qrCodeToken')
        $script:QrUrl = [string](Get-Property $ticket 'qrImageUrl')
        $script:TicketCode = [string](Get-Property $ticket 'ticketCode')
        $r
    }

    Run-Step 'metrics-reports-after-re-cutover' {
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-metrics" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Ticket metrics after re-cutover'
        Assert-True ([int](Get-Property $r.Body 'soldTickets') -ge 1) 'Sold quantity remains non-zero' '>= 1' (Get-Property $r.Body 'soldTickets')
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-metrics" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Order metrics after re-cutover'
        Assert-True ([int](Get-Property $r.Body 'registrationCount') -ge 1) 'Registration metric remains non-zero' '>= 1' (Get-Property $r.Body 'registrationCount')
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-report" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Ticket report after re-cutover'
        Assert-Equal 'Ticket' (Get-Property $r.Body 'owner') 'Ticket report owner'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-report" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Order report after re-cutover'
        Assert-Equal 'Order' (Get-Property $r.Body 'owner') 'Order report owner'
        $r
    } | Out-Null

    Run-Step 'static-qr-preserved' {
        Assert-True ($script:QrUrl -notmatch 'api\.qrserver\.com') 'No external QR server' $true $true
        $first = Invoke-Api GET $script:QrUrl $null $null -Binary
        Assert-Status $first @(200) 'QR download after re-cutover'
        Assert-True ((Header-Value $first.Headers 'Content-Type') -like 'image/png*') 'QR remains PNG' 'image/png' (Header-Value $first.Headers 'Content-Type')
        $second = Invoke-Api GET $script:QrUrl $null $null -Binary
        Assert-Status $second @(200) 'Second QR download after re-cutover'
        $hash = [Security.Cryptography.SHA256]::Create()
        Assert-Equal ([Convert]::ToBase64String($hash.ComputeHash($first.Body))) ([Convert]::ToBase64String($hash.ComputeHash($second.Body))) 'QR image identity remains stable'
        $first
    } | Out-Null

    Run-Step 'wrong-owner-and-check-in-boundary' {
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-report" -f $EventId) $OtherOrganizerToken
        Assert-Status $r @(403) 'Wrong organizer remains rejected'
        $r = Invoke-Api POST '/api/v1/tickets/check-in' $OrganizerToken @{ eventId = $EventId.ToString(); token = $script:QrToken }
        Assert-Status $r @(409) 'Repeated check-in remains rejected'
        $r = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken
        Assert-Status $r @(200) 'Read after repeated check-in'
        $ticket = @((As-Array $r.Body | Where-Object { [string](Get-Property $_ 'id') -eq $script:RegistrationId.ToString() } | Select-Object -First 1) | ForEach-Object { @(As-Array (Get-Property $_ 'tickets')) })[0]
        Assert-Equal $script:CheckedInAt ([string](Get-Property $ticket 'checkedInAt')) 'checkedInAt remains unchanged'
        $events = Invoke-Api GET '/api/v1/organizer/events' $OrganizerToken
        Assert-Status $events @(200) 'Organizer events for wrong-event check'
        $wrong = @(As-Array $events.Body | Where-Object { [string](Get-Property $_ 'id') -ne $EventId.ToString() }) | Select-Object -First 1
        Assert-NotNull $wrong 'Wrong event fixture exists'
        $r = Invoke-Api POST '/api/v1/tickets/check-in' $OrganizerToken @{ eventId = [string](Get-Property $wrong 'id'); token = $script:QrToken }
        Assert-Status $r @(404) 'Wrong event remains rejected'
        $r
    } | Out-Null

    $script:Evidence.result = 'PASS'
} catch {
    $script:Evidence.result = 'FAIL'
    $script:Evidence.failure = Sanitize $_.Exception.Message
    Write-Error ("Phase 6 re-cutover smoke failed: " + (Sanitize $_.Exception.Message))
} finally {
    $parent = Split-Path -Parent $EvidenceFile
    if ($parent) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
    $script:Evidence | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath $EvidenceFile -Encoding UTF8
    if ($script:Client) { $script:Client.Dispose() }
}

if ($script:Evidence.result -ne 'PASS') { exit 1 }
Write-Output ("PASS: Phase 6 re-cutover smoke completed with $($script:Evidence.summary.passed) assertions")
