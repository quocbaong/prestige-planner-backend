param(
    [switch]$SkipMaven,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$compose = Join-Path $root 'docker-compose.yml'
$override = Join-Path ([IO.Path]::GetTempPath()) "prestige-planner-phase13-$PID.yml"
$evidence = Join-Path $PSScriptRoot 'evidence\local-docker'
$timestamp = [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ')
$log = Join-Path $evidence "gate-a-docker-$timestamp.log"

New-Item -ItemType Directory -Force -Path $evidence | Out-Null

@'
services:
  auth-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: auth-service/target/auth-service-1.0.0-SNAPSHOT.jar}
  user-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: user-service/target/user-service-1.0.0-SNAPSHOT.jar}
  event-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: event-service/target/event-service-1.0.0-SNAPSHOT.jar}
  ticket-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: ticket-service/target/ticket-service-1.0.0-SNAPSHOT.jar}
  order-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: order-service/target/order-service-1.0.0-SNAPSHOT.jar}
  payment-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: payment-service/target/payment-service-1.0.0-SNAPSHOT.jar}
  marketplace-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: marketplace-service/target/marketplace-service-1.0.0-SNAPSHOT.jar}
  notification-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: notification-service/target/notification-service-1.0.0-SNAPSHOT.jar}
  gateway-service:
    build:
      dockerfile: infrastructure/phase13/Dockerfile.java-artifact
      args: {JAR_FILE: gateway-service/target/gateway-service-1.0.0-SNAPSHOT.jar}
'@ | Set-Content -LiteralPath $override -Encoding utf8

function Step([string]$message) {
    $line = "[$([DateTime]::UtcNow.ToString('o'))] $message"
    Write-Output $line
    Add-Content -LiteralPath $log -Value $line
}

function Invoke-Checked([scriptblock]$command) {
    # Windows PowerShell 5 wraps any native stderr line (including harmless Maven/JVM
    # warnings) as NativeCommandError when the caller uses Stop. Capture both streams
    # under Continue and decide solely from the native process exit code.
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & $command 2>&1 | Tee-Object -FilePath $log -Append
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousPreference
    }
    if ($exitCode -ne 0) { throw "Command failed with exit code $exitCode. See $log" }
}

$applicationServices = @(
    'auth-service', 'user-service', 'event-service', 'ticket-service',
    'order-service', 'payment-service', 'marketplace-service',
    'notification-service', 'chat-service', 'ai-service', 'gateway-service'
)
$javaModules = @(
    'auth-service', 'user-service', 'event-service', 'ticket-service',
    'order-service', 'payment-service', 'marketplace-service',
    'notification-service', 'gateway-service'
)
$javaModuleList = $javaModules -join ','
$runtimeServices = @(
    'core-postgres', 'core-db-bootstrap', 'payment-postgres',
    'payment-db-bootstrap', 'kafka', 'kafka-topic-bootstrap', 'redis',
    'mailpit'
) + $applicationServices

Push-Location $root
try {
    Step 'Docker daemon preflight'
    Invoke-Checked { docker info --format 'Docker server {{.ServerVersion}}' }

    Step 'Validate every active Compose profile and the Gate A override'
    foreach ($profile in @('core','commerce','communication','ai','observability','all')) {
        Invoke-Checked { docker compose -f $compose --profile $profile config --quiet }
    }
    Invoke-Checked { docker compose -f $compose -f $override --profile all config --quiet }

    $jdk21 = 'C:\Program Files\Java\jdk-21'
    if (!(Test-Path -LiteralPath $jdk21)) { throw "JDK 21 not found at $jdk21" }
    $env:JAVA_HOME = $jdk21
    $env:Path = "$jdk21\bin;$env:Path"

    if (!$SkipMaven) {
        Step 'Run the full Maven reactor with Docker available to Testcontainers and package its artifacts'
        Invoke-Checked { mvn clean package }

        $blockingSkipped = @()
        $allowedConditionalTests = @(
            'com.prestigeplanner.order.integration.OrderServiceLocalPostgresIntegrationTest',
            'com.prestigeplanner.ticket.integration.TicketServiceLocalPostgresIntegrationTest'
        )
        Get-ChildItem -LiteralPath $root -Directory | ForEach-Object {
            $reportDirectory = Join-Path $_.FullName 'target\surefire-reports'
            if (Test-Path -LiteralPath $reportDirectory) {
                Get-ChildItem -LiteralPath $reportDirectory -Filter 'TEST-*.xml' -File
            }
        } | ForEach-Object {
                [xml]$report = Get-Content -LiteralPath $_.FullName
                if ([int]$report.testsuite.skipped -gt 0) {
                    $suiteName = [string]$report.testsuite.name
                    $skipMessage = [string]$report.testsuite.testcase.skipped.message
                    $isApprovedLocalConditional = $allowedConditionalTests -contains $suiteName `
                        -and [int]$report.testsuite.skipped -eq 1 `
                        -and $skipMessage -match 'phase6\.postgres\.integration'
                    if ($isApprovedLocalConditional) {
                        "CONDITIONAL SKIP ALLOWED: $suiteName ($skipMessage)" |
                            Tee-Object -FilePath $log -Append
                    } else {
                        $blockingSkipped += "$($_.FullName.Substring($root.Length + 1)): $($report.testsuite.skipped) skipped"
                    }
                }
            }
        if ($blockingSkipped.Count -gt 0) {
            $blockingSkipped | Tee-Object -FilePath $log -Append
            throw 'Maven completed with an unapproved skipped test; persistence/Testcontainers evidence is incomplete.'
        }
    } elseif (!$SkipBuild) {
        Step 'Package active Java artifacts from the verified reactor; avoid container-side Maven downloads'
        Invoke-Checked { mvn -pl $javaModuleList -am package -DskipTests }
    }

    if (!$SkipBuild) {
        foreach ($module in $javaModules) {
            $jar = Join-Path $root "$module\target\$module-1.0.0-SNAPSHOT.jar"
            if (!(Test-Path -LiteralPath $jar)) {
                throw "Expected verified Java artifact is missing: $jar"
            }
        }

        Step 'Build every active application image from host-verified artifacts'
        Invoke-Checked { docker compose -f $compose -f $override --profile all build @applicationServices }
    }

    Step 'Remove only retired local monolith containers; preserve images and every volume'
    $retiredContainers = @(docker ps -aq `
        --filter 'label=com.docker.compose.project=prestige-planner-phase4' `
        --filter 'label=com.docker.compose.service=legacy-monolith')
    if ($retiredContainers.Count -gt 0) {
        Invoke-Checked { docker rm -f @retiredContainers }
    }

    Step 'Start the retired-monolith-free owner stack'
    Invoke-Checked { docker compose -f $compose -f $override --profile all up -d --wait --wait-timeout 600 @runtimeServices }

    $activeServiceNames = @(docker compose -f $compose -f $override --profile all config --services)
    if ($activeServiceNames -contains 'legacy-monolith') { throw 'Retired monolith remains in active Compose services.' }

    Step 'Capture service state and health'
    Invoke-Checked { docker compose -f $compose -f $override --profile all ps @runtimeServices }

    Step 'Smoke Gateway readiness and verify disabled skeleton boundaries do not fall back'
    $ready = Invoke-RestMethod -Uri 'http://localhost:8080/actuator/health/readiness' -TimeoutSec 20
    if ($ready.status -ne 'UP') { throw "Gateway readiness smoke failed with status '$($ready.status)'." }
    foreach ($path in @('/api/v1/marketplace','/api/v1/chat','/api/v1/ai')) {
        try {
            $response = Invoke-WebRequest -UseBasicParsing -Uri ("http://localhost:8080$path") -TimeoutSec 20
            $status = [int]$response.StatusCode
        } catch {
            $status = [int]$_.Exception.Response.StatusCode
        }
        if ($status -ne 404) { throw "Expected terminal 404 for $path but received $status" }
    }

    Step 'Restart Gateway and repeat readiness to prove route ownership survives restart'
    Invoke-Checked { docker compose -f $compose -f $override --profile all restart gateway-service }
    $deadline = [DateTime]::UtcNow.AddMinutes(3)
    do {
        Start-Sleep -Seconds 5
        try {
            $ready = Invoke-RestMethod -Uri 'http://localhost:8080/actuator/health/readiness' -TimeoutSec 10
            $isReady = $ready.status -eq 'UP'
        } catch { $isReady = $false }
    } until ($isReady -or [DateTime]::UtcNow -ge $deadline)
    if (!$isReady) { throw 'Gateway did not become ready after restart.' }

    Step 'Exercise Chat and AI graceful shutdown, restart and container health'
    Invoke-Checked { docker compose -f $compose -f $override --profile all stop -t 30 chat-service ai-service }
    foreach ($service in @('chat-service','ai-service')) {
        $containerId = docker compose -f $compose -f $override --profile all ps -aq $service
        if (!$containerId) { throw "$service container was not found after graceful stop." }
        $exitCode = docker inspect --format '{{.State.ExitCode}}' $containerId
        if ([int]$exitCode -ne 0) { throw "$service graceful shutdown returned exit code $exitCode." }
    }
    Invoke-Checked { docker compose -f $compose -f $override --profile all up -d --wait --wait-timeout 180 chat-service ai-service }

    Step 'Scan application logs for startup, Flyway and schema failures'
    $runtimeLog = docker compose -f $compose -f $override --profile all logs --no-color @applicationServices 2>&1
    $runtimeLog | Set-Content -LiteralPath (Join-Path $evidence "runtime-$timestamp.log") -Encoding utf8
    # Match actual failure records/messages, not logger names such as
    # FlywayExecutor/uvicorn.error or an empty JSON errorCode field.
    $blockingPattern = '"level"\s*:\s*"ERROR"|APPLICATION FAILED TO START|Schema-validation:\s*(missing|wrong|failed)|Exception in thread|Flyway.*(validation failed|migration failed|failed to)'
    $bad = @($runtimeLog | Select-String -Pattern $blockingPattern)
    if ($bad.Count -gt 0) {
        $bad | Tee-Object -FilePath $log -Append
        throw 'Runtime log scan found a blocking error.'
    }

    Step 'PASS: local Docker owner stack is healthy without legacy-monolith'
    Write-Output "Evidence log: $log"
    Write-Output 'This is local runtime evidence only; it is not production HA, backup, reconciliation, canary or credential-revocation evidence.'
} finally {
    Pop-Location
    if (Test-Path -LiteralPath $override) {
        Remove-Item -LiteralPath $override -Force
    }
}
