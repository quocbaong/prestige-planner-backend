[CmdletBinding()]
param(
    [string]$Gateway = 'http://localhost:8080',
    [Parameter(Mandatory = $true)][string]$AttendeeToken,
    [Parameter(Mandatory = $true)][string]$OrganizerToken,
    [Parameter(Mandatory = $true)][string]$OtherOrganizerToken,
    [Parameter(Mandatory = $true)][Guid]$EventId,
    [Parameter(Mandatory = $true)][Guid]$TicketTypeId,
    [string]$EvidenceFile = '.\infrastructure\phase6\evidence\phase6-commerce-smoke.json'
)

$ErrorActionPreference = 'Stop'
$scriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
Add-Type -AssemblyName System.Net.Http
$script:Client = New-Object System.Net.Http.HttpClient
$script:Client.Timeout = [TimeSpan]::FromSeconds(45)
$script:CurrentStep = $null
$script:TempFiles = [System.Collections.Generic.List[string]]::new()
$script:Evidence = [ordered]@{
    phase = 6
    capturedAt = [DateTime]::UtcNow.ToString('o')
    gitCommit = ((& git rev-parse HEAD 2>$null | Out-String).Trim())
    gateway = $Gateway
    eventId = $EventId.ToString()
    ticketTypeId = $TicketTypeId.ToString()
    registrationId = $null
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
    $text = [regex]::Replace($text, '(?i)QR-[A-Za-z0-9-]+', 'QR-[REDACTED]')
    if ($text.Length -gt 240) { $text = $text.Substring(0, 240) + '...' }
    return $text
}

function Get-Property([object]$Object, [string]$Name) {
    if ($null -eq $Object) { return $null }
    if ($Object -is [System.Collections.IDictionary] -and $Object.Contains($Name)) { return $Object[$Name] }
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
    foreach ($key in $Headers.Keys) {
        if ([string]$key -ieq $Name) { return $Headers[$key] }
    }
    return $null
}

function Invoke-Api {
    param(
        [Parameter(Mandatory = $true)][ValidateSet('GET','POST','PUT','DELETE')][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$Token,
        [object]$Body,
        [hashtable]$ExtraHeaders = @{},
        [switch]$Binary
    )
    $correlationId = [Guid]::NewGuid().ToString()
    $url = if ($Path -match '^https?://') { $Path } else { $Gateway.TrimEnd('/') + '/' + $Path.TrimStart('/') }
    $started = [DateTime]::UtcNow
    $request = $null
    $response = $null
    try {
        $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($Method), $url)
        [void]$request.Headers.TryAddWithoutValidation('X-Correlation-Id', $correlationId)
        if (-not [string]::IsNullOrWhiteSpace($Token)) {
            [void]$request.Headers.TryAddWithoutValidation('Authorization', "Bearer $Token")
        }
        foreach ($key in $ExtraHeaders.Keys) {
            [void]$request.Headers.TryAddWithoutValidation([string]$key, [string]$ExtraHeaders[$key])
        }
        if ($null -ne $Body) {
            $json = $Body | ConvertTo-Json -Depth 20 -Compress
            $request.Content = [System.Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, 'application/json')
        }
        $response = $script:Client.SendAsync($request).GetAwaiter().GetResult()
        $bytes = $response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
        $headers = [ordered]@{}
        foreach ($header in $response.Headers) { $headers[$header.Key] = ($header.Value -join ',') }
        foreach ($header in $response.Content.Headers) { $headers[$header.Key] = ($header.Value -join ',') }
        $raw = if ($Binary) { $null } else { [Text.Encoding]::UTF8.GetString($bytes) }
        $parsed = $null
        $parseError = $null
        if ($Binary) { $parsed = $bytes }
        elseif (-not [string]::IsNullOrWhiteSpace($raw)) {
            try { $parsed = $raw | ConvertFrom-Json }
            catch { $parseError = $_.Exception.Message }
        }
        return [pscustomobject]@{
            StatusCode = [int]$response.StatusCode
            Headers = $headers
            Body = $parsed
            RawBody = $raw
            ParseError = $parseError
            DurationMs = [int](([DateTime]::UtcNow - $started).TotalMilliseconds)
            CorrelationId = $correlationId
            Url = $url
        }
    } catch {
        return [pscustomobject]@{
            StatusCode = 0; Headers = @{}; Body = $null; RawBody = $null
            ParseError = (Sanitize $_.Exception.Message)
            DurationMs = [int](([DateTime]::UtcNow - $started).TotalMilliseconds)
            CorrelationId = $correlationId; Url = $url
        }
    } finally {
        if ($response) { $response.Dispose() }
        if ($request) { $request.Dispose() }
    }
}

function Assert-Value([string]$Name, [object]$Expected, [object]$Actual, [bool]$Passed) {
    $record = [ordered]@{ name = $Name; expected = Sanitize $Expected; actual = Sanitize $Actual; result = if ($Passed) { 'PASS' } else { 'FAIL' } }
    if ($script:CurrentStep) { $script:CurrentStep.assertions += ,([pscustomobject]$record) }
    if ($Passed) { $script:Evidence.summary.passed++ }
    else { $script:Evidence.summary.failed++; throw "Assertion failed: $Name (expected=$(Sanitize $Expected), actual=$(Sanitize $Actual))" }
}

function Assert-Status([object]$Response, [int[]]$Expected, [string]$Name) {
    $actual = if ($Response) { [int]$Response.StatusCode } else { 0 }
    Assert-Value $Name ($Expected -join ', ') $actual ($Expected -contains $actual)
}

function Assert-Equal([object]$Expected, [object]$Actual, [string]$Name) {
    $equal = if ($null -eq $Expected -or $null -eq $Actual) { $null -eq $Expected -and $null -eq $Actual } else { [string]$Expected -eq [string]$Actual }
    Assert-Value $Name $Expected $Actual $equal
}

function Assert-NotNull([object]$Actual, [string]$Name) {
    $valid = $null -ne $Actual -and [string]$Actual -ne ''
    Assert-Value $Name 'not-null' $valid $valid
}

function Assert-True([bool]$Condition, [string]$Name, [object]$Expected = $true, [object]$Actual = $Condition) {
    Assert-Value $Name $Expected $Actual $Condition
}

function Add-EvidenceStep([string]$Name, [object]$Response, [string]$Result, [string]$ErrorMessage = $null) {
    $step = [ordered]@{
        name = $Name
        statusCode = if ($Response) { [int]$Response.StatusCode } else { $null }
        observedStatus = if ($Response) { [int]$Response.StatusCode } else { $null }
        expectedCode = if ($script:CurrentStep -and $script:CurrentStep.expectedCode) { $script:CurrentStep.expectedCode } else { $null }
        durationMs = if ($Response) { [int]$Response.DurationMs } else { $null }
        correlationId = if ($Response) { [string]$Response.CorrelationId } else { $null }
        assertions = if ($script:CurrentStep) { @($script:CurrentStep.assertions) } else { @() }
        result = $Result
    }
    if ($ErrorMessage) { $step.error = Sanitize $ErrorMessage }
    $script:Evidence.steps += ,([pscustomobject]$step)
}

function Run-Step([string]$Name, [scriptblock]$Action) {
    $script:CurrentStep = [ordered]@{ name = $Name; assertions = @() }
    $response = $null
    try {
        $response = & $Action
        Add-EvidenceStep $Name $response 'PASS'
        return $response
    } catch {
        Add-EvidenceStep $Name $response 'FAIL' $_.Exception.Message
        throw
    } finally { $script:CurrentStep = $null }
}

function Get-JwtClaims([string]$Token) {
    $parts = $Token.Split('.')
    if ($parts.Length -lt 2) { throw 'JWT payload is missing' }
    $payload = $parts[1].Replace('-', '+').Replace('_', '/')
    while (($payload.Length % 4) -ne 0) { $payload += '=' }
    return ([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($payload)) | ConvertFrom-Json)
}

function Invoke-InternalTicketProbe {
    $payload = (@{ eventId = $EventId.ToString(); tickets = @() } | ConvertTo-Json -Compress)
    $command = "wget -S -O - --header='Content-Type: application/json' --post-data='$payload' http://localhost:8080/api/v1/internal/ticket-types/quote 2>&1"
    $output = (& .\infrastructure\phase6\phase6-compose.ps1 exec -T ticket-service sh -c $command 2>&1 | Out-String)
    $match = [regex]::Match($output, 'HTTP/[0-9.]+\s+(\d{3})')
    if (-not $match.Success) { throw 'Ticket internal probe returned no HTTP status' }
    return [pscustomobject]@{ StatusCode = [int]$match.Groups[1].Value; Headers = @{}; Body = $null; DurationMs = 0; CorrelationId = [Guid]::NewGuid().ToString() }
}

function Save-Binary([byte[]]$Bytes) {
    $file = Join-Path ([IO.Path]::GetTempPath()) ('phase6-qr-' + [Guid]::NewGuid().ToString('N') + '.png')
    [IO.File]::WriteAllBytes($file, $Bytes)
    $script:TempFiles.Add($file)
    return $file
}

function Decode-StaticQr([string]$ImageFile) {
    $javaCommand = Get-Command java -ErrorAction SilentlyContinue
    $javacCommand = Get-Command javac -ErrorAction SilentlyContinue
    $java = if ($javaCommand) { $javaCommand.Source } elseif ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { $null }
    $javac = if ($javacCommand) { $javacCommand.Source } elseif ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\javac.exe' } else { $null }
    if (-not $java -or -not (Test-Path $java)) { throw 'Java runtime is unavailable' }
    if (-not $javac -or -not (Test-Path $javac)) { throw 'Java compiler is unavailable' }
    $m2 = Join-Path $env:USERPROFILE '.m2\repository'
    if (-not (Test-Path (Join-Path $m2 'com\google\zxing\core\3.5.3\core-3.5.3.jar'))) { $m2 = 'D:\prestige-planner\.m2\repository' }
    $core = Join-Path $m2 'com\google\zxing\core\3.5.3\core-3.5.3.jar'
    $javase = Join-Path $m2 'com\google\zxing\javase\3.5.3\javase-3.5.3.jar'
    if (-not (Test-Path $core) -or -not (Test-Path $javase)) { throw 'ZXing 3.5.3 jars are unavailable' }
    $classes = Join-Path ([IO.Path]::GetTempPath()) ('phase6-qr-classes-' + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $classes -Force | Out-Null
    $script:TempFiles.Add($classes)
    $classpath = "$core;$javase"
    & $javac '-cp' $classpath '-d' $classes (Join-Path $scriptRoot 'Phase6QrDecoder.java')
    if ($LASTEXITCODE -ne 0) { throw 'ZXing helper compilation failed' }
    $decoded = (& $java '-cp' "$classes;$classpath" 'Phase6QrDecoder' $ImageFile | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($decoded)) { throw 'ZXing could not decode QR image' }
    return $decoded
}

try {
    $attendeeClaims = Get-JwtClaims $AttendeeToken
    $organizerClaims = Get-JwtClaims $OrganizerToken
    $otherOrganizerClaims = Get-JwtClaims $OtherOrganizerToken
    $attendeeId = [Guid]::Parse((Get-Property $attendeeClaims 'userId'))
    $organizerId = [Guid]::Parse((Get-Property $organizerClaims 'userId'))
    $otherOrganizerId = [Guid]::Parse((Get-Property $otherOrganizerClaims 'userId'))
    Assert-True ((Get-Property $attendeeClaims 'role') -eq 'ATTENDEE') 'Attendee JWT role' 'ATTENDEE' (Get-Property $attendeeClaims 'role')
    Assert-True ((Get-Property $organizerClaims 'role') -eq 'ORGANIZER') 'Organizer JWT role' 'ORGANIZER' (Get-Property $organizerClaims 'role')
    Assert-True ($organizerId -ne $otherOrganizerId) 'Organizer principals differ' $true ($organizerId -ne $otherOrganizerId)

    Run-Step 'gateway-readiness' {
        $r = Invoke-Api GET '/actuator/health/readiness'
        Assert-Status $r @(200) 'Gateway readiness'
        Assert-Equal 'UP' (Get-Property $r.Body 'status') 'Gateway is UP'
        $r
    } | Out-Null

    Run-Step 'route-owner-probe' {
        $r = Invoke-Api GET '/actuator/gateway/routes'
        Assert-Status $r @(200) 'Gateway routes'
        $routes = As-Array $r.Body
        $ticketRoute = $routes | Where-Object { (Get-Property $_ 'route_id') -eq 'ticket-service-event-ticket-types' } | Select-Object -First 1
        $orderRoute = $routes | Where-Object { (Get-Property $_ 'route_id') -eq 'order-service-event-registrations' } | Select-Object -First 1
        Assert-NotNull $ticketRoute 'Ticket route exists'
        Assert-True ((Get-Property $ticketRoute 'uri') -match 'ticket-service') 'Ticket route owner' 'ticket-service' (Get-Property $ticketRoute 'uri')
        Assert-NotNull $orderRoute 'Order route exists'
        Assert-True ((Get-Property $orderRoute 'uri') -match 'order-service') 'Order route owner' 'order-service' (Get-Property $orderRoute 'uri')
        $r
    } | Out-Null

    Run-Step 'event-preflight' {
        $ownedEvents = Invoke-Api GET '/api/v1/organizer/events' $OrganizerToken
        Assert-Status $ownedEvents @(200) 'Organizer event list for preflight'
        $ownedEvent = @(As-Array $ownedEvents.Body | Where-Object { [string](Get-Property $_ 'id') -eq $EventId.ToString() }) | Select-Object -First 1
        Assert-NotNull $ownedEvent 'Organizer owns event'
        $script:EventSlug = [string](Get-Property $ownedEvent 'slug')
        Assert-NotNull $script:EventSlug 'Event slug exists'
        $r = Invoke-Api GET ("/api/v1/events/{0}" -f $script:EventSlug) $AttendeeToken
        Assert-Status $r @(200) 'Event exists'
        Assert-Equal $EventId.ToString() ([string](Get-Property $r.Body 'id')) 'Event ID'
        Assert-Equal 'PUBLISHED' (Get-Property $r.Body 'status') 'Event published'
        $sales = Get-Property $r.Body 'isSalesActive'
        if ($null -eq $sales) { $sales = Get-Property $r.Body 'salesActive' }
        Assert-True ([bool]$sales) 'Event sale window open'
        $r
    } | Out-Null

    Run-Step 'ticket-and-order-readiness' {
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-types" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Ticket readiness'
        $type = As-Array $r.Body | Where-Object { [string](Get-Property $_ 'id') -eq $TicketTypeId.ToString() } | Select-Object -First 1
        Assert-NotNull $type 'Ticket type exists'
        Assert-Equal $EventId.ToString() ([string](Get-Property $type 'eventId')) 'Ticket type event'
        Assert-True ([bool](Get-Property $type 'isActive')) 'Ticket type active'
        $price = [decimal](Get-Property $type 'price')
        $maxPerOrder = [int](Get-Property $type 'maxPerOrder')
        Assert-True ($price -ge 0) 'Ticket price non-negative' '>= 0' $price
        Assert-True ($maxPerOrder -ge 0) 'Ticket max-per-order non-negative' '>= 0' $maxPerOrder
        $now = [DateTimeOffset]::UtcNow
        $saleStart = Get-Property $type 'saleStartDate'
        if (-not [string]::IsNullOrWhiteSpace([string]$saleStart)) {
            Assert-True ($now -ge ([DateTimeOffset]::Parse([string]$saleStart).ToUniversalTime())) 'Ticket sale window started' $true $saleStart
        }
        $saleEnd = Get-Property $type 'saleEndDate'
        if (-not [string]::IsNullOrWhiteSpace([string]$saleEnd)) {
            Assert-True ($now -lt ([DateTimeOffset]::Parse([string]$saleEnd).ToUniversalTime())) 'Ticket sale window open' $true $saleEnd
        }
        $remaining = [int](Get-Property $type 'totalQuantity') - [int](Get-Property $type 'soldQuantity')
        Assert-True ($remaining -ge 1) 'Ticket capacity available' '>= 1' $remaining
        $script:TicketType = $type
        $script:PreTypes = As-Array $r.Body
        $script:PreAttendee = $null
        $order = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken
        Assert-Status $order @(200) 'Order readiness'
        $script:PreAttendee = As-Array $order.Body
        $existing = @($script:PreAttendee | Where-Object { [string](Get-Property $_ 'eventId') -eq $EventId.ToString() })
        Assert-Equal 0 $existing.Count 'Smoke attendee has no existing registration'
        $r
    } | Out-Null

    Run-Step 'ownership-preflight' {
        $ticketReport = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-report" -f $EventId) $OrganizerToken
        Assert-Status $ticketReport @(200) 'Ticket owner check'
        Assert-Equal 'Ticket' (Get-Property $ticketReport.Body 'owner') 'Ticket report owner'
        $orderReport = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-report" -f $EventId) $OrganizerToken
        Assert-Status $orderReport @(200) 'Order owner check'
        Assert-Equal 'Order' (Get-Property $orderReport.Body 'owner') 'Order report owner'
        $events = Invoke-Api GET '/api/v1/organizer/events' $OrganizerToken
        Assert-Status $events @(200) 'Organizer event list'
        $otherEvent = As-Array $events.Body | Where-Object { [string](Get-Property $_ 'id') -ne $EventId.ToString() } | Select-Object -First 1
        Assert-NotNull $otherEvent 'Wrong-event fixture exists'
        $script:WrongEventId = [Guid]::Parse((Get-Property $otherEvent 'id'))
        $script:PreTicketMetrics = Get-Property $ticketReport.Body 'metrics'
        $script:PreOrderMetrics = Get-Property $orderReport.Body 'metrics'
        $ticketReport
    } | Out-Null

    Run-Step 'negative-security' {
        $r = Invoke-Api GET '/api/v1/attendee/registrations'
        Assert-Status $r @(401) 'Anonymous attendee request'
        $r = Invoke-Api POST ("/api/v1/organizer/events/{0}/ticket-types" -f $EventId) $null (@{name='phase6-negative';price=1;totalQuantity=1;maxPerOrder=1})
        Assert-Status $r @(401) 'Anonymous ticket type write'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/registrations" -f $EventId) $AttendeeToken
        Assert-Status $r @(403) 'Attendee organizer read'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-types" -f $EventId) $OtherOrganizerToken
        Assert-Status $r @(403) 'Other organizer event read'
        $fake = [Guid]::NewGuid().ToString()
        $r = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken $null @{ 'X-User-Id' = $fake }
        Assert-Status $r @(200) 'Forged identity header request'
        $forged = @((As-Array $r.Body) | Where-Object { [string](Get-Property $_ 'attendeeId') -eq $fake })
        Assert-Equal 0 $forged.Count 'Forged X-User-Id ignored'
        $r = Invoke-InternalTicketProbe
        Assert-Status $r @(401,403) 'Missing internal service token'
        $r
    } | Out-Null

    $registerBody = @{ tickets = @(@{ ticketTypeId = $TicketTypeId.ToString(); quantity = 1 }); notes = 'phase6 automated smoke' }
    $idempotencyKey = 'phase6-' + [Guid]::NewGuid().ToString()
    Run-Step 'register' {
        $r = Invoke-Api POST ("/api/v1/events/{0}/registrations/register" -f $EventId) $AttendeeToken $registerBody @{ 'Idempotency-Key' = $idempotencyKey }
        Assert-Status $r @(201) 'Registration created'
        $body = $r.Body
        Assert-NotNull (Get-Property $body 'id') 'Registration ID exists'
        Assert-Equal $EventId.ToString() ([string](Get-Property $body 'eventId')) 'Registration event'
        Assert-Equal $attendeeId.ToString() ([string](Get-Property $body 'attendeeId')) 'Registration principal'
        Assert-Equal 1 (@(As-Array (Get-Property $body 'tickets'))).Count 'Registration ticket quantity'
        $script:IsPaid = [decimal](Get-Property $script:TicketType 'price') -gt 0
        if ($script:IsPaid) {
            Assert-Equal 'PENDING' (Get-Property $body 'status') 'Paid registration pending'
            Assert-True ([string](Get-Property $body 'paymentUrl') -match '/api/v1/test/payment-mock-ui\?regId=') 'Mock payment URL contract'
        } else { Assert-Equal 'CONFIRMED' (Get-Property $body 'status') 'Free registration confirmed' }
        $script:RegistrationId = [Guid]::Parse((Get-Property $body 'id'))
        $script:Evidence.registrationId = $script:RegistrationId.ToString()
        $script:Registration = $body
        $r
    } | Out-Null

    Run-Step 'register-idempotency' {
        $r = Invoke-Api POST ("/api/v1/events/{0}/registrations/register" -f $EventId) $AttendeeToken $registerBody @{ 'Idempotency-Key' = $idempotencyKey }
        Assert-Status $r @(201) 'Repeated registration replay'
        Assert-Equal $script:RegistrationId.ToString() ([string](Get-Property $r.Body 'id')) 'Repeated registration ID'
        $read = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken
        Assert-Status $read @(200) 'Idempotency readback'
        Assert-Equal 1 (@(As-Array $read.Body | Where-Object { [string](Get-Property $_ 'eventId') -eq $EventId.ToString() }).Count) 'No duplicate registration'
        $r
    } | Out-Null

    if ($script:IsPaid) {
        Run-Step 'confirm' {
            $r = Invoke-Api POST ("/api/v1/events/{0}/registrations/{1}/confirm" -f $EventId,$script:RegistrationId) $AttendeeToken
            Assert-Status $r @(200) 'Registration confirmation'
            $script:Confirmed = $r.Body
            $r
        } | Out-Null
    } else { $script:Confirmed = $script:Registration }

    Run-Step 'confirmed-ticket-contract' {
        $body = $script:Confirmed
        Assert-Equal 'CONFIRMED' (Get-Property $body 'status') 'Confirmed status'
        Assert-NotNull (Get-Property $body 'confirmedAt') 'confirmedAt exists'
        $ticket = @(As-Array (Get-Property $body 'tickets'))[0]
        Assert-Equal 'ACTIVE' (Get-Property $ticket 'status') 'Ticket active'
        Assert-NotNull (Get-Property $ticket 'ticketCode') 'Ticket code exists'
        Assert-NotNull (Get-Property $ticket 'qrCodeToken') 'Static QR token exists'
        Assert-NotNull (Get-Property $ticket 'qrImageUrl') 'Static QR image URL exists'
        Assert-True ($null -eq (Get-Property $ticket 'checkedInAt')) 'checkedInAt initially null'
        $script:QrToken = [string](Get-Property $ticket 'qrCodeToken')
        $script:QrUrl = [string](Get-Property $ticket 'qrImageUrl')
        $script:TicketCode = [string](Get-Property $ticket 'ticketCode')
        [pscustomobject]@{ StatusCode = 200; DurationMs = 0; CorrelationId = [Guid]::NewGuid().ToString() }
    } | Out-Null

    Run-Step 'confirm-idempotency' {
        $before = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-metrics" -f $EventId) $OrganizerToken
        Assert-Status $before @(200) 'Metrics before confirmation retry'
        $r = Invoke-Api POST ("/api/v1/events/{0}/registrations/{1}/confirm" -f $EventId,$script:RegistrationId) $AttendeeToken
        Assert-Status $r @(200,409) 'Confirmation retry'
        if ($r.StatusCode -eq 200) {
            Assert-Equal $script:QrToken ([string](Get-Property (@(As-Array (Get-Property $r.Body 'tickets'))[0]) 'qrCodeToken')) 'QR token stable'
        }
        $after = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-metrics" -f $EventId) $OrganizerToken
        Assert-Status $after @(200) 'Metrics after confirmation retry'
        Assert-Equal (Get-Property $before.Body 'soldTickets') (Get-Property $after.Body 'soldTickets') 'Sold quantity stable'
        $r
    } | Out-Null

    Run-Step 'static-qr-download-and-decode' {
        Assert-True ($script:QrUrl -notmatch 'api\.qrserver\.com') 'No api.qrserver.com reference'
        $expected = "ticket://event/$EventId/ticket/$script:TicketCode"
        $first = Invoke-Api GET $script:QrUrl $null $null @{} -Binary
        Assert-Status $first @(200) 'QR download'
        Assert-True ((Header-Value $first.Headers 'Content-Type') -like 'image/png*') 'QR content type PNG'
        $firstFile = Save-Binary $first.Body
        Assert-Equal $expected (Decode-StaticQr $firstFile) 'QR content decodes correctly'
        $second = Invoke-Api GET $script:QrUrl $null $null @{} -Binary
        Assert-Status $second @(200) 'QR second download'
        $secondFile = Save-Binary $second.Body
        Assert-Equal $expected (Decode-StaticQr $secondFile) 'QR content remains unchanged'
        $hash = [Security.Cryptography.SHA256]::Create()
        Assert-Equal ([Convert]::ToBase64String($hash.ComputeHash($first.Body))) ([Convert]::ToBase64String($hash.ComputeHash($second.Body))) 'QR bytes remain unchanged'
        $first
    } | Out-Null

    Run-Step 'attendee-organizer-metrics-reports' {
        $r = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken
        Assert-Status $r @(200) 'Attendee registrations'
        $found = As-Array $r.Body | Where-Object { [string](Get-Property $_ 'id') -eq $script:RegistrationId.ToString() } | Select-Object -First 1
        Assert-NotNull $found 'Created registration found by attendee'
        Assert-Equal 'CONFIRMED' (Get-Property $found 'status') 'Attendee status'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/registrations" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Organizer registrations'
        Assert-True ($null -ne (As-Array $r.Body | Where-Object { [string](Get-Property $_ 'id') -eq $script:RegistrationId.ToString() })) 'Organizer registration found'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/registrations/{1}" -f $EventId,$script:RegistrationId) $OrganizerToken
        Assert-Status $r @(200) 'Organizer registration detail'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-metrics" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Ticket metrics'
        Assert-Equal ($script:PreTicketMetrics.soldTickets + 1) (Get-Property $r.Body 'soldTickets') 'Ticket metric increment'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/ticket-report" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Ticket report'
        Assert-Equal 'Ticket' (Get-Property $r.Body 'owner') 'Ticket report owner'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-metrics" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Order metrics'
        Assert-Equal 'Order' (Get-Property $r.Body 'owner') 'Order metrics owner'
        Assert-Equal ($script:PreOrderMetrics.registrationCount + 1) (Get-Property $r.Body 'registrationCount') 'Order metric increment'
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-report" -f $EventId) $OrganizerToken
        Assert-Status $r @(200) 'Order report'
        Assert-Equal 'Order' (Get-Property $r.Body 'owner') 'Order report owner'
        Assert-True ($null -ne (As-Array (Get-Property $r.Body 'registrations') | Where-Object { [string](Get-Property $_ 'registrationId') -eq $script:RegistrationId.ToString() })) 'Order report registration found'
        $r
    } | Out-Null

    Run-Step 'security-other-organizer-report' {
        $r = Invoke-Api GET ("/api/v1/organizer/events/{0}/order-report" -f $EventId) $OtherOrganizerToken
        Assert-Status $r @(403) 'Other organizer report rejected'
        $r
    } | Out-Null

    Run-Step 'check-in-first' {
        $r = Invoke-Api POST '/api/v1/tickets/check-in' $OrganizerToken @{ eventId = $EventId.ToString(); token = $script:QrToken }
        Assert-Status $r @(200) 'First check-in'
        Assert-Equal 'USED' (Get-Property $r.Body 'status') 'Ticket USED'
        Assert-NotNull (Get-Property $r.Body 'checkedInAt') 'checkedInAt exists'
        Assert-True ($null -eq (Get-Property $r.Body 'checkedInBy')) 'checkedInBy is principal-owned'
        $script:CheckedInAt = [string](Get-Property $r.Body 'checkedInAt')
        $r
    } | Out-Null

    Run-Step 'check-in-retry' {
        $r = Invoke-Api POST '/api/v1/tickets/check-in' $OrganizerToken @{ eventId = $EventId.ToString(); token = $script:QrToken }
        Assert-Status $r @(409) 'Duplicate check-in rejected'
        $read = Invoke-Api GET '/api/v1/attendee/registrations' $AttendeeToken
        Assert-Status $read @(200) 'Read after duplicate check-in'
        $found = As-Array $read.Body | Where-Object { [string](Get-Property $_ 'id') -eq $script:RegistrationId.ToString() } | Select-Object -First 1
        Assert-Equal $script:CheckedInAt ([string](Get-Property (@(As-Array (Get-Property $found 'tickets'))[0]) 'checkedInAt')) 'checkedInAt stable'
        $r
    } | Out-Null

    Run-Step 'check-in-wrong-event' {
        $r = Invoke-Api POST '/api/v1/tickets/check-in' $OrganizerToken @{ eventId = $script:WrongEventId.ToString(); token = $script:QrToken }
        Assert-Status $r @(404) 'Wrong event rejected'
        $r
    } | Out-Null

    $script:Evidence.result = 'PASS'
} catch {
    $script:Evidence.result = 'FAIL'
    $script:Evidence.failure = Sanitize $_.Exception.Message
    Write-Error ("Phase 6 commerce smoke failed: " + (Sanitize $_.Exception.Message))
} finally {
    $parent = Split-Path -Parent $EvidenceFile
    if ($parent) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
    $script:Evidence | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath $EvidenceFile -Encoding UTF8
    if ($script:Client) { $script:Client.Dispose() }
    foreach ($file in $script:TempFiles) { if (Test-Path $file) { Remove-Item -LiteralPath $file -Recurse -Force -ErrorAction SilentlyContinue } }
}

if ($script:Evidence.result -ne 'PASS') { exit 1 }
Write-Output ("PASS: Phase 6 commerce smoke completed with $($script:Evidence.summary.passed) assertions and evidence at $EvidenceFile")
