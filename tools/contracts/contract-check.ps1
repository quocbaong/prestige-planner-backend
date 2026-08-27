$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$contracts = Join-Path $root 'contracts'
$lintErrors = [System.Collections.Generic.List[string]]::new()
$breakingErrors = [System.Collections.Generic.List[string]]::new()

function Require-Text([string]$file, [string]$text) {
    if (-not (Select-String -Path $file -Pattern ([regex]::Escape($text)) -Quiet)) {
        $lintErrors.Add("$file is missing '$text'")
    }
}

foreach ($file in Get-ChildItem (Join-Path $contracts 'openapi') -Filter *.yaml) {
    Require-Text $file.FullName 'openapi:'
    Require-Text $file.FullName 'info:'
    Require-Text $file.FullName 'paths:'
}
$gatewayOpenapi = Join-Path $contracts 'openapi\gateway-service.yaml'
$gatewayText = Get-Content $gatewayOpenapi -Raw
$gatewayPaths = [regex]::Matches($gatewayText, '(?m)^  (?<path>/[^:]+):\s*$') |
    ForEach-Object { $_.Groups['path'].Value }
if ($gatewayPaths.Count -lt 76) {
    $lintErrors.Add("Gateway OpenAPI exposes only $($gatewayPaths.Count) paths; expected the 76-path Phase 13 public surface")
}
foreach ($requiredPath in @(
    '/api/v1/auth/login',
    '/api/v1/auth/register',
    '/api/v1/users/profile',
    '/api/v1/events',
    '/api/v1/organizer/events',
    '/api/v1/organizer/events/{eventId}/ticket-types',
    '/api/v1/events/{eventId}/registrations/register',
    '/api/v1/organizer/finance/overview',
    '/api/v1/notifications',
    '/api/v1/admin/broadcast',
    '/api/v1/admin/settings/security',
    '/api/v1/admin/settings/branding',
    '/api/v1/admin/settings/event',
    '/api/v1/admin/settings/payment',
    '/api/v1/admin/settings/notification'
)) {
    if ($gatewayPaths -notcontains $requiredPath) {
        $lintErrors.Add("Gateway OpenAPI is missing public path '$requiredPath'")
    }
}
$operationIds = [regex]::Matches($gatewayText, 'operationId:\s*(?<id>[A-Za-z0-9_-]+)') |
    ForEach-Object { $_.Groups['id'].Value }
foreach ($duplicate in $operationIds | Group-Object | Where-Object Count -gt 1) {
    $lintErrors.Add("Gateway OpenAPI has duplicate operationId '$($duplicate.Name)'")
}
foreach ($errorField in @('required: [code, message, correlationId, details]',
        'code: {type: string}', 'correlationId: {type: string}',
        'details: {type: array, items: {type: string}}')) {
    Require-Text $gatewayOpenapi $errorField
}
$asyncapi = Join-Path $contracts 'asyncapi\prestige-planner-events.yaml'
Require-Text $asyncapi 'asyncapi: 2.6.0'
Require-Text $asyncapi 'prestige-planner.order-created.events.v1:'
Require-Text $asyncapi 'schemaVersion:'
$eventAsyncapi = Join-Path $contracts 'asyncapi\\event-service-events.yaml'
Require-Text $eventAsyncapi 'asyncapi: 2.6.0'
foreach ($eventType in @('EventCreated','EventApprovalRequested','EventApproved','EventPublished','EventCancelled','EventCompleted')) {
    Require-Text $eventAsyncapi $eventType
}
$eventOpenapi = Join-Path $contracts 'openapi\\event-service.yaml'
foreach ($path in @('/api/v1/events:','/api/v1/organizer/events:','/publish:','/submit-approval:','/toggle-sales:','/metrics:','/api/v1/admin/settings/event:')) {
    Require-Text $eventOpenapi $path
}

$schemaPath = Join-Path $contracts 'schemas\event-envelope.schema.json'
$schema = Get-Content $schemaPath -Raw | ConvertFrom-Json
foreach ($required in (Get-Content (Join-Path $contracts 'compatibility-baseline\asyncapi-v1.required.txt') | Where-Object { $_ -and -not $_.StartsWith('#') })) {
    if ($schema.required -notcontains $required) { $breakingErrors.Add("event envelope v1 removed required field '$required'") }
}
$example = Get-Content (Join-Path $contracts 'examples\event-envelope.json') -Raw | ConvertFrom-Json
foreach ($required in $schema.required) {
    if ($null -eq $example.$required) { $lintErrors.Add("event envelope example is missing '$required'") }
}

if ($env:CONTRACT_USE_EXTERNAL_CLI -eq '1') {
    foreach ($file in Get-ChildItem (Join-Path $contracts 'openapi') -Filter *.yaml) {
        & npx.cmd --yes @redocly/cli lint $file.FullName
        if ($LASTEXITCODE -ne 0) { $lintErrors.Add("Redocly OpenAPI lint failed: $($file.Name)") }
    }
    & npx.cmd --yes @asyncapi/cli validate $asyncapi
    if ($LASTEXITCODE -ne 0) { $lintErrors.Add('AsyncAPI CLI validation failed') }
    & npx.cmd --yes @asyncapi/cli validate $eventAsyncapi
    if ($LASTEXITCODE -ne 0) { $lintErrors.Add('Event Service AsyncAPI CLI validation failed') }
}
if ($breakingErrors.Count -gt 0) { $breakingErrors | ForEach-Object { [Console]::Error.WriteLine($_) }; exit 11 }
if ($lintErrors.Count -gt 0) { $lintErrors | ForEach-Object { [Console]::Error.WriteLine($_) }; exit 10 }
Write-Output 'PASS: OpenAPI structural lint, AsyncAPI lint and v1 compatibility check'
exit 0
