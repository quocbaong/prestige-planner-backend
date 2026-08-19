param(
  [string]$BaseUrl='http://localhost:8080/api/v1',
  [string]$OrganizerEmail='organizer@test.com',
  [string]$Password='password123'
)
$ErrorActionPreference='Stop'
function Wait-Healthy($Service){$id=(docker compose --profile core ps -q $Service).Trim();if(!$id){throw "$Service container not found"};$deadline=(Get-Date).AddSeconds(90);do{$health=(docker inspect --format '{{.State.Health.Status}}' $id).Trim();if($health-eq'healthy'){return};Start-Sleep -Seconds 2}while((Get-Date)-lt$deadline);throw "$Service did not become healthy: $health"}
function Recreate($Service){docker compose --profile core up -d --force-recreate --no-deps $Service|Out-Null;if($LASTEXITCODE-ne 0){throw "Failed to recreate $Service"};Wait-Healthy $Service}
function Decode-Header($Token){$value=$Token.Split('.')[0].Replace('-','+').Replace('_','/');while($value.Length%4-ne 0){$value+='='};[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($value))|ConvertFrom-Json}
try {
  $env:ROUTE_AUTH_SERVICE_ENABLED='false';$env:ROUTE_USER_SERVICE_ENABLED='false';$env:ROUTE_USER_FEEDBACK_ENABLED='false'
  Recreate 'gateway-service'
  $env:LEGACY_IDENTITY_WRITES_ENABLED='true'
  Recreate 'legacy-monolith'
  $body=[Text.Encoding]::UTF8.GetBytes((@{email=$OrganizerEmail;password=$Password}|ConvertTo-Json))
  $login=Invoke-RestMethod -Method Post -Uri "$BaseUrl/auth/login" -ContentType 'application/json; charset=utf-8' -Body $body
  $header=Decode-Header $login.accessToken
  if($header.alg-ne'HS384'){throw "Expected legacy HS384 token, got $($header.alg)"}
  Invoke-WebRequest -UseBasicParsing -Uri "$BaseUrl/organizer/events" -Headers @{Authorization="Bearer $($login.accessToken)"}|Out-Null
  Write-Output 'PASS: rollback routes and legacy writer work with the retained HMAC contract.'
} finally {
  $env:LEGACY_IDENTITY_WRITES_ENABLED='false'
  try { Recreate 'legacy-monolith' } catch { Write-Error $_ }
  $env:ROUTE_AUTH_SERVICE_ENABLED='true';$env:ROUTE_USER_SERVICE_ENABLED='true';$env:ROUTE_USER_FEEDBACK_ENABLED='true'
  try { Recreate 'gateway-service' } catch { Write-Error $_ }
  Remove-Item Env:LEGACY_IDENTITY_WRITES_ENABLED,Env:ROUTE_AUTH_SERVICE_ENABLED,Env:ROUTE_USER_SERVICE_ENABLED,Env:ROUTE_USER_FEEDBACK_ENABLED -ErrorAction SilentlyContinue
  Write-Output 'RESTORED: legacy writer frozen; Phase 4 routes enabled; legacy and Gateway healthy.'
}