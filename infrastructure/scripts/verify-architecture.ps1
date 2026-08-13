$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$serviceDirs = @("auth-service","user-service","event-service","ticket-service","order-service","payment-service","marketplace-service","notification-service","chat-service","ai-service","gateway-service")
$violations = @()
foreach ($service in $serviceDirs) {
  $pom = Get-Content (Join-Path $root "$service/pom.xml") -Raw
  $dependencyBlock = [regex]::Match($pom, '(?s)<dependencies>.*?</dependencies>').Value
  if ($dependencyBlock -match "legacy-monolith|<artifactId>.*-service</artifactId>") { $violations += "$service/pom.xml contains a forbidden service dependency" }
  $javaFiles = Get-ChildItem (Join-Path $root "$service/src") -Recurse -Filter *.java -ErrorAction SilentlyContinue
  foreach ($file in $javaFiles) {
    $source = Get-Content $file.FullName -Raw
    if ($source -match "com.eventhub|com.prestigeplanner.(auth|user|event|ticket|order|payment|marketplace|notification|chat|ai|gateway).(entity|repository)") {
      $violations += "$($file.FullName) imports legacy or another service domain boundary"
    }
  }
}
if ($violations.Count -gt 0) { $violations | ForEach-Object { Write-Error $_ }; exit 1 }
Write-Output "PASS: service dependency/source boundary rules"
