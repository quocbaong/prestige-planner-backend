$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$aiVenvPath = Join-Path $root 'ai-service\.venv'
$aiPython = Join-Path $aiVenvPath 'Scripts\python.exe'
Push-Location $root

function Set-Java21Home {
    $candidates = @(
        $env:JAVA_HOME,
        'C:\Program Files\Java\jdk-21',
        'C:\Program Files\Eclipse Adoptium\jdk-21'
    ) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }

    $javaHome = $candidates | Where-Object { Test-Path (Join-Path $_ 'bin\javac.exe') } | Select-Object -First 1
    if (-not $javaHome) {
        throw 'JDK 21 was not found. Install JDK 21 or set JAVA_HOME to its installation directory.'
    }
    $env:JAVA_HOME = $javaHome
    $env:Path = (Join-Path $javaHome 'bin') + ';' + $env:Path
    Write-Output "Using JAVA_HOME=$javaHome"
}

function Invoke-Gate([string]$name, [scriptblock]$command) {
    Write-Output "--- $name ---"
    & $command
    if ($LASTEXITCODE -ne 0) { throw "$name failed with exit code $LASTEXITCODE" }
}

function Initialize-AiEnvironment {
    if (-not (Test-Path -LiteralPath $aiPython -PathType Leaf)) {
        $pythonLauncher = Get-Command py -ErrorAction SilentlyContinue
        if (-not $pythonLauncher) {
            throw 'Python launcher was not found. Install Python 3.12 before running Phase 2 verification.'
        }
        & $pythonLauncher.Source -3.12 -m venv $aiVenvPath
        if ($LASTEXITCODE -ne 0) { throw "AI virtual environment creation failed with exit code $LASTEXITCODE" }
    }
    & $aiPython --version
}

function Wait-ForPrometheusTargets {
    for ($attempt = 0; $attempt -lt 120; $attempt++) {
        try {
            $targets = Invoke-RestMethod 'http://localhost:9090/api/v1/targets'
            $springTargets = @($targets.data.activeTargets | Where-Object { $_.labels.job -eq 'spring-services' })
            $chatTargets = @($targets.data.activeTargets | Where-Object { $_.labels.job -eq 'chat-service' })
            $aiTargets = @($targets.data.activeTargets | Where-Object { $_.labels.job -eq 'ai-service' })
            $requiredTargets = @($targets.data.activeTargets | Where-Object {
                $_.labels.job -in @('kafka', 'core-postgres', 'payment-postgres')
            })
            if ($springTargets.Count -eq 10 -and
                @($springTargets | Where-Object health -ne 'up').Count -eq 0 -and
                $chatTargets.Count -eq 1 -and @($chatTargets | Where-Object health -ne 'up').Count -eq 0 -and
                $aiTargets.Count -eq 1 -and @($aiTargets | Where-Object health -ne 'up').Count -eq 0 -and
                $requiredTargets.Count -eq 3 -and
                @($requiredTargets | Where-Object health -ne 'up').Count -eq 0) {
                Write-Output 'PASS: Prometheus has 10 healthy Spring targets, 1 Chat target, 1 AI target, and 3 healthy infrastructure exporters'
                return
            }
        } catch { }
        Start-Sleep -Milliseconds 500
    }
    throw 'Prometheus targets did not become healthy within 60 seconds.'
}

try {
    Set-Java21Home
    Invoke-Gate 'Architecture boundary' { powershell.exe -NoProfile -ExecutionPolicy Bypass -File infrastructure\scripts\verify-architecture.ps1 }
    Invoke-Gate 'Contract compatibility' { powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools\contracts\contract-check.ps1 }
    Invoke-Gate 'Maven reactor' { mvn.cmd verify }
    Invoke-Gate 'Chat npm ci' { npm.cmd --prefix chat-service ci }
    Invoke-Gate 'Chat npm test' { npm.cmd --prefix chat-service test }
    Invoke-Gate 'Chat npm lint' { npm.cmd --prefix chat-service run lint }
    Invoke-Gate 'AI virtual environment' { Initialize-AiEnvironment }
    Invoke-Gate 'AI dependency install' { & $aiPython -m pip install --disable-pip-version-check -r ai-service\requirements-dev.txt }
    Invoke-Gate 'AI Ruff check' { & $aiPython -m ruff check ai-service }
    Invoke-Gate 'AI Ruff format check' { & $aiPython -m ruff format --check ai-service }
    Invoke-Gate 'AI pytest' { & $aiPython -m pytest ai-service\tests }
    Invoke-Gate 'AI dependency audit' { & $aiPython -m pip_audit -r ai-service\requirements-dev.txt }
    Invoke-Gate 'Docker Compose config' { docker-compose.exe --profile all config --quiet }
    Invoke-Gate 'Outbox/Inbox and distributed trace' { powershell.exe -NoProfile -ExecutionPolicy Bypass -File infrastructure\scripts\verify-phase2-sample.ps1 }
    Invoke-Gate 'Database isolation' { powershell.exe -NoProfile -ExecutionPolicy Bypass -File infrastructure\scripts\verify-db-isolation.ps1 }

    $health = Invoke-RestMethod 'http://localhost:8080/internal/health/services'
    $down = @($health.PSObject.Properties | Where-Object Value -ne 'UP')
    if ($down.Count -gt 0) { throw "Gateway reports DOWN services: $($down.Name -join ', ')" }
    Write-Output 'PASS: Gateway reports every upstream UP'
    Wait-ForPrometheusTargets
    Write-Output 'PASS: Phase 2 communication and operations foundation'
} finally {
    Pop-Location
}
