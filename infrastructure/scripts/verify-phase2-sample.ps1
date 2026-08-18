$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Push-Location $root

function Invoke-CoreSql([string]$sql) {
    return (docker-compose.exe --profile all exec -T core-postgres `
        psql -U order_owner -d orderdb -tA -v ON_ERROR_STOP=1 -c $sql).Trim()
}

function Wait-ForEventState([string]$eventId, [string]$orderId, [int]$minimumDeliveries) {
    $sql = "select " +
        "(select count(*) from sample_order where id = '$orderId')," +
        "(select count(*) from outbox_event where event_id = '$eventId' and published_at is not null)," +
        "(select count(*) from inbox_event where event_id = '$eventId')," +
        "coalesce((select delivery_count from inbox_event where event_id = '$eventId'), 0)," +
        "(select count(*) from sample_order_side_effect where source_event_id = '$eventId');"

    for ($attempt = 0; $attempt -lt 120; $attempt++) {
        $result = Invoke-CoreSql $sql
        $parts = $result.Split('|')
        if ($parts.Count -eq 5 -and
            [int]$parts[0] -eq 1 -and [int]$parts[1] -eq 1 -and
            [int]$parts[2] -eq 1 -and [int]$parts[3] -ge $minimumDeliveries -and
            [int]$parts[4] -eq 1) {
            return $result
        }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out waiting for event $eventId; last state was '$result'"
}

function Wait-ForDistributedTrace([string]$traceId) {
    for ($attempt = 0; $attempt -lt 120; $attempt++) {
        try {
            $traceResponse = Invoke-WebRequest -Uri "http://localhost:3200/api/traces/$traceId" -UseBasicParsing
            $trace = $traceResponse.Content | ConvertFrom-Json
            $serviceNames = @($trace.batches |
                ForEach-Object { $_.resource.attributes } |
                Where-Object { $_.key -eq 'service.name' } |
                ForEach-Object { $_.value.stringValue } |
                Select-Object -Unique)
            $spanIds = @($trace.batches |
                ForEach-Object { $_.scopeSpans } |
                ForEach-Object { $_.spans } |
                ForEach-Object { $_.spanId } |
                Where-Object { $_ } |
                Select-Object -Unique)
            if ($serviceNames -contains 'gateway-service' -and
                $serviceNames -contains 'order-service' -and
                $spanIds.Count -ge 4) {
                return $spanIds.Count
            }
        } catch { }
        Start-Sleep -Milliseconds 500
    }
    throw "Timed out waiting for distributed trace $traceId in Tempo."
}

function Wait-ForGateway {
    for ($attempt = 0; $attempt -lt 180; $attempt++) {
        try {
            $health = Invoke-RestMethod 'http://localhost:8080/actuator/health/readiness'
            if ($health.status -eq 'UP') { return }
        } catch { }
        Start-Sleep -Seconds 1
    }
    throw 'Gateway readiness endpoint did not become UP within 180 seconds.'
}

try {
    docker-compose.exe --profile all up -d --build
    if ($LASTEXITCODE -ne 0) {
        throw "Docker Compose failed to start the Phase 2 stack (exit code $LASTEXITCODE). Run 'docker-compose --profile all ps' and inspect the unhealthy service logs."
    }
    Wait-ForGateway
    Invoke-CoreSql 'ALTER TABLE inbox_event ADD COLUMN IF NOT EXISTS delivery_count INTEGER NOT NULL DEFAULT 1;' | Out-Null

    $correlationId = "verify-$([guid]::NewGuid())"
    $body = '{"description":"phase2-verification"}'
    $response = Invoke-RestMethod -Method Post -Uri 'http://localhost:8080/internal/phase2/trace/sample-orders' `
        -Headers @{ 'X-Correlation-Id' = $correlationId } -ContentType 'application/json' -Body $body
    if (-not $response.orderId -or -not $response.eventId -or -not $response.traceId) {
        throw 'Gateway response must contain orderId, eventId and traceId.'
    }

    $initial = Wait-ForEventState $response.eventId $response.orderId 1
    Write-Output "Initial event state: $initial"

    Invoke-RestMethod -Method Post `
        -Uri "http://localhost:8080/internal/phase2/trace/sample-events/$($response.eventId)/replay" `
        -Headers @{ 'X-Correlation-Id' = $correlationId } | Out-Null

    $duplicate = Wait-ForEventState $response.eventId $response.orderId 2
    Write-Output "Duplicate event state: $duplicate"
    $spanCount = Wait-ForDistributedTrace $response.traceId
    Write-Output "Distributed trace: traceId=$($response.traceId), distinctSpans=$spanCount"
    Write-Output "PASS: Gateway -> REST -> Outbox -> Kafka -> Inbox; duplicate event produced one side effect (eventId=$($response.eventId))"
} finally {
    Pop-Location
}
