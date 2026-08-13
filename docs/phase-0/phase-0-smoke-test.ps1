param(
  [string]$BaseUrl = "http://localhost:8080/api/v1",
  [string]$OrganizerEmail = $env:SMOKE_ORGANIZER_EMAIL,
  [string]$OrganizerPassword = $env:SMOKE_ORGANIZER_PASSWORD,
  [string]$AttendeeEmail = $env:SMOKE_ATTENDEE_EMAIL,
  [string]$AttendeePassword = $env:SMOKE_ATTENDEE_PASSWORD
)
$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($OrganizerEmail) -or [string]::IsNullOrWhiteSpace($OrganizerPassword) -or
    [string]::IsNullOrWhiteSpace($AttendeeEmail) -or [string]::IsNullOrWhiteSpace($AttendeePassword)) {
  throw "Set SMOKE_ORGANIZER_EMAIL/SMOKE_ORGANIZER_PASSWORD and SMOKE_ATTENDEE_EMAIL/SMOKE_ATTENDEE_PASSWORD; no user is created by this script."
}
function Invoke-Json($Method, $Path, $Body, $Token) {
  $headers = @{'X-Correlation-ID' = [guid]::NewGuid().ToString()}
  if ($Token) { $headers.Authorization = "Bearer $Token" }
  $params = @{Method=$Method; Uri="$BaseUrl$Path"; Headers=$headers; ContentType='application/json'; UseBasicParsing=$true}
  if ($Body) { $params.Body = ($Body | ConvertTo-Json -Depth 10) }
  Invoke-WebRequest @params
}
function Login($Email, $Password) {
  $response = Invoke-Json POST '/auth/login' @{email=$Email; password=$Password} $null
  ($response.Content | ConvertFrom-Json).accessToken
}
$organizer = Login $OrganizerEmail $OrganizerPassword
$attendee = Login $AttendeeEmail $AttendeePassword
Invoke-Json GET '/organizer/dashboard/overview' $null $organizer | Out-Null
Invoke-Json GET '/organizer/finance/overview' $null $organizer | Out-Null
Invoke-Json GET '/organizer/events' $null $organizer | Out-Null
Invoke-Json GET '/attendee/registrations' $null $attendee | Out-Null
Invoke-Json GET '/events' $null $null | Out-Null
Write-Output 'PASS: organizer/attendee login, public event read, organizer event/dashboard/finance read, attendee registration read.'
Write-Output 'MANUAL/fixture-dependent: create event, registration/purchase, confirm payment mock, QR rendering, report export.'
Write-Output 'Authorization probes are automated by SecurityAuthorizationTest (401/403/200).'
