# Opens a public HTTPS address for the local gateway so PayOS can deliver real webhooks to this laptop.
#
# Uses a Cloudflare quick tunnel: no account, no token, no domain -- but the address is random and dies
# with the process. So every run rewrites the single PAYOS_WEBHOOK_URL line in .env and recreates
# payment-service, which registers the new address with PayOS on startup. Ctrl+C closes the tunnel; the
# dead address left in .env is harmless (registration retries are logged, signed webhooks still work).
#
# Never use this with the production PayOS channel: a channel holds one webhook URL, last registrar wins.
param(
    [string]$Gateway = 'http://localhost:8080',
    [int]$TimeoutSeconds = 120
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
$webhookPath = '/api/v1/payments/webhooks/PAYOS'

$cloudflared = (Get-Command cloudflared -ErrorAction SilentlyContinue).Source
if (-not $cloudflared) { $cloudflared = "${env:ProgramFiles(x86)}\cloudflared\cloudflared.exe" }
if (-not (Test-Path $cloudflared)) { throw 'cloudflared not found. Install it: winget install Cloudflare.cloudflared' }
if (-not (Test-Path $envFile)) { throw ".env not found at $envFile -- this script only edits an existing .env, never creates one" }

$log = Join-Path $env:TEMP 'payos-local-tunnel.log'
Remove-Item $log -ErrorAction SilentlyContinue
$tunnel = Start-Process -FilePath $cloudflared -PassThru -NoNewWindow `
    -ArgumentList @('tunnel', '--no-autoupdate', '--url', $Gateway) -RedirectStandardError $log

try {
    # 1. Wait for the random trycloudflare address.
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $base = $null
    while (-not $base) {
        if ($tunnel.HasExited) { throw "cloudflared exited early; see $log" }
        if ((Get-Date) -gt $deadline) { throw "No tunnel address after $TimeoutSeconds s; see $log" }
        Start-Sleep -Seconds 1
        $m = Select-String -Path $log -Pattern 'https://[a-z0-9-]+\.trycloudflare\.com' -ErrorAction SilentlyContinue |
            Select-Object -First 1
        if ($m) { $base = $m.Matches[0].Value }
    }
    $url = $base + $webhookPath
    Write-Host "Tunnel: $base -> $Gateway"

    # 2. PayOS rejects an address it cannot reach, so wait until the tunnel answers from the Internet.
    while ($true) {
        if ((Get-Date) -gt $deadline) { throw "Tunnel $base never became reachable" }
        try { Invoke-WebRequest -Uri "$base/actuator/health" -UseBasicParsing -TimeoutSec 5 | Out-Null; break }
        catch { if ($_.Exception.Response) { break } }   # any HTTP answer means the tunnel is up
        Start-Sleep -Seconds 2
    }

    # 3. Rewrite only the PAYOS_WEBHOOK_URL line; keep every other byte (CRLF, no BOM). Backup outside the repo.
    $bytes = [IO.File]::ReadAllBytes($envFile)
    [IO.File]::WriteAllBytes((Join-Path $env:TEMP 'prestige-planner.env.bak'), $bytes)
    $text = (New-Object Text.UTF8Encoding $false).GetString($bytes)
    $newline = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
    $lines = $text -split [regex]::Escape($newline)
    $hits = @(0..($lines.Count - 1) | Where-Object { $lines[$_] -match '^PAYOS_WEBHOOK_URL=' })
    if ($hits.Count -gt 1) { throw '.env has more than one PAYOS_WEBHOOK_URL line; fix it by hand first' }
    if ($hits.Count -eq 1) { $lines[$hits[0]] = "PAYOS_WEBHOOK_URL=$url" }
    else {
        $tail = if ($lines[-1] -eq '') { $lines.Count - 1 } else { $lines.Count }
        $lines = @($lines[0..($tail - 1)]) + "PAYOS_WEBHOOK_URL=$url" + @($lines[$tail..($lines.Count - 1)])
    }
    [IO.File]::WriteAllText($envFile, ($lines -join $newline), (New-Object Text.UTF8Encoding $false))
    Write-Host 'Updated PAYOS_WEBHOOK_URL in .env'

    # 4. Recreate payment-service so it reads the new value and registers it with PayOS.
    $since = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    docker compose --project-directory $root --profile all up -d --no-deps --force-recreate payment-service
    if ($LASTEXITCODE -ne 0) { throw 'docker compose failed to recreate payment-service' }

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ($true) {
        $out = (docker compose --project-directory $root logs --since $since payment-service 2>&1 | Out-String)
        if ($out -match 'Registered PayOS webhook') { Write-Host "PayOS webhook registered: $url" -ForegroundColor Green; break }
        if ((Get-Date) -gt $deadline) {
            Write-Warning 'payment-service has not registered the webhook yet (it retries every 30 s). Check: docker compose logs payment-service'
            break
        }
        Start-Sleep -Seconds 3
    }

    Write-Host 'Tunnel is open. Leave this window running while you pay by QR; press Ctrl+C to close it.'
    Wait-Process -Id $tunnel.Id
}
finally {
    if (-not $tunnel.HasExited) { Stop-Process -Id $tunnel.Id -Force }
    Write-Host 'Tunnel closed.'
}
