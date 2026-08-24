$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$serviceDirs = @("auth-service","user-service","event-service","ticket-service","order-service","payment-service","marketplace-service","notification-service","chat-service","ai-service","gateway-service")
$violations = @()

foreach ($service in $serviceDirs) {
  $pomPath = Join-Path $root "$service/pom.xml"
  $pom = Get-Content $pomPath -Raw
  $dependencyBlock = [regex]::Match($pom, '(?s)<dependencies>.*?</dependencies>').Value
  if ($dependencyBlock -match "legacy-monolith|<artifactId>.*-service</artifactId>") {
    $violations += "$service/pom.xml contains a forbidden service dependency"
  }
  $javaFiles = Get-ChildItem (Join-Path $root "$service/src") -Recurse -Filter *.java -ErrorAction SilentlyContinue
  foreach ($file in $javaFiles) {
    $source = Get-Content $file.FullName -Raw
    if ($source -match "com.eventhub|com.prestigeplanner.(auth|user|event|ticket|order|payment|marketplace|notification|chat|ai|gateway).(entity|repository)") {
      $violations += "$($file.FullName) imports legacy or another service domain boundary"
    }
  }
}

function Assert-ContainsAny([string]$text, [string]$label, [string[]]$needles) {
  foreach ($needle in $needles) {
    if ($text.Contains($needle)) { return }
  }
  $script:violations += "$label is missing all expected markers: $($needles -join ', ')"
}

function Assert-ContainsNone([string]$text, [string]$label, [string[]]$needles) {
  foreach ($needle in $needles) {
    if ($text.Contains($needle)) { $script:violations += "$label contains forbidden marker '$needle'" }
  }
}

$ticketConfig = (Get-ChildItem (Join-Path $root 'ticket-service/src/main/resources') -Filter 'application*.yml' | ForEach-Object { Get-Content $_.FullName -Raw }) -join ([Environment]::NewLine)
$orderConfig = (Get-ChildItem (Join-Path $root 'order-service/src/main/resources') -Filter 'application*.yml' | ForEach-Object { Get-Content $_.FullName -Raw }) -join ([Environment]::NewLine)

Assert-ContainsAny $ticketConfig 'ticket-service datasource URL' @('TICKET_DATABASE_URL')
Assert-ContainsAny $ticketConfig 'ticket-service datasource username' @('TICKET_DB_USERNAME')
Assert-ContainsAny $ticketConfig 'ticket-service datasource password' @('TICKET_DB_PASSWORD')
Assert-ContainsAny $ticketConfig 'ticket-service database name' @('ticket_db')
Assert-ContainsNone $ticketConfig 'ticket-service database credentials' @('ORDER_DATABASE_URL','ORDER_DB_','SPRING_DATASOURCE_','LEGACY_DATABASE_URL','LEGACY_DB_','legacydb','legacy_owner')

Assert-ContainsAny $orderConfig 'order-service datasource URL' @('ORDER_DATABASE_URL')
Assert-ContainsAny $orderConfig 'order-service datasource username' @('ORDER_DB_USERNAME')
Assert-ContainsAny $orderConfig 'order-service datasource password' @('ORDER_DB_PASSWORD')
Assert-ContainsAny $orderConfig 'order-service database name' @('order_db')
Assert-ContainsNone $orderConfig 'order-service database credentials' @('TICKET_DATABASE_URL','TICKET_DB_','SPRING_DATASOURCE_','LEGACY_DATABASE_URL','LEGACY_DB_','legacydb','legacy_owner')

if ($violations.Count -gt 0) {
  $violations | ForEach-Object { Write-Error $_ }
  exit 1
}
Write-Output "PASS: service dependency/source and Phase 6 datasource boundary rules"
