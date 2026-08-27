$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$verifyScript = Join-Path $PSScriptRoot "verify-architecture.ps1"
$allowlistPath = Join-Path $repoRoot "infrastructure\architecture\jpa-persistence-allowlist.txt"

function Assert-Condition([bool]$condition, [string]$message) {
  if (-not $condition) { throw "GUARDRAIL TEST FAILED: $message" }
}

function Relative-RepoPath([string]$path) {
  $rootUri = New-Object Uri(($repoRoot.TrimEnd("\") + "\"))
  $fileUri = New-Object Uri([IO.Path]::GetFullPath($path))
  return [Uri]::UnescapeDataString($rootUri.MakeRelativeUri($fileUri).ToString()).Replace("/", "/")
}

$entries = @(
  Get-Content -LiteralPath $allowlistPath |
    ForEach-Object { $_.Trim() } |
    Where-Object { $_ -and -not $_.StartsWith("#") }
)
Assert-Condition ($entries.Count -eq 0) "Payment Service migration must leave the persistence allowlist empty"
Assert-Condition (@($entries | Sort-Object -Unique).Count -eq 0) "allowlist entries must be unique"

$forbiddenPattern = '(?m)\b(JdbcTemplate|NamedParameterJdbcTemplate|EntityManager)\b|@PersistenceContext'
$actualForbidden = @(
  Get-ChildItem -LiteralPath $repoRoot -Directory |
    Where-Object { $_.Name -ne "legacy-monolith" } |
    ForEach-Object {
      $javaRoot = Join-Path $_.FullName "src\main\java"
      if (Test-Path -LiteralPath $javaRoot) {
        Get-ChildItem -LiteralPath $javaRoot -Recurse -File -Filter *.java
      }
    } |
    Where-Object { (Get-Content -LiteralPath $_.FullName -Raw) -match $forbiddenPattern } |
    ForEach-Object { Relative-RepoPath $_.FullName }
)
Assert-Condition ($actualForbidden.Count -eq 0) "current forbidden API baseline must contain no files after Payment Service migration"
$allowlistMatchCount = if ($entries.Count -eq 0 -and $actualForbidden.Count -eq 0) {
  0
} else {
  @(Compare-Object -ReferenceObject @($entries | Sort-Object) -DifferenceObject @($actualForbidden | Sort-Object) -IncludeEqual -ExcludeDifferent).Count
}
Assert-Condition ($allowlistMatchCount -eq 0) "allowlist must exactly match current forbidden API files"

# Regression coverage for the Phase 9 polyglot boundary. Chat must remain
# checked even though it no longer has a Maven module.
$chatRoot = Join-Path $repoRoot "chat-service"
$chatRequired = @("package.json", "package-lock.json", "Dockerfile", "README.md", "test\health.test.js")
foreach ($relative in $chatRequired) {
  Assert-Condition (Test-Path -LiteralPath (Join-Path $chatRoot $relative) -PathType Leaf) "Chat skeleton must contain $relative"
}
Assert-Condition (-not (Test-Path -LiteralPath (Join-Path $chatRoot "pom.xml") -PathType Leaf)) "Chat must not contain pom.xml"
$chatPackage = Get-Content -LiteralPath (Join-Path $chatRoot "package.json") -Raw | ConvertFrom-Json
Assert-Condition ($chatPackage.dependencies.express -match "(^|[^0-9])4\.") "Chat must use Express 4"
Assert-Condition ($chatPackage.scripts.test -match "node --test") "Chat must use the Node test runner"
Assert-Condition (-not [string]::IsNullOrWhiteSpace([string]$chatPackage.scripts.lint)) "Chat must expose a lint script"
$chatFiles = Get-ChildItem -LiteralPath $chatRoot -Recurse -File |
  Where-Object { $_.FullName -notmatch "[\\/]node_modules[\\/]" -and $_.Name -ne "README.md" } |
  ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }
$chatText = $chatFiles -join "`n"
Assert-Condition ($chatText -notmatch "org\.springframework|spring\.application|SpringBootTest|<project\b|Socket\.IO|socket\.io|kafkajs|@aws-sdk|DynamoDB|Prisma|TypeORM|Sequelize|JDBC|EntityManager|JWT_SECRET|S3_BUCKET") "Chat must not contain Phase 9 Java, ORM, database, messaging, storage, or token dependencies"
Assert-Condition (-not (Get-ChildItem -LiteralPath $chatRoot -Recurse -File -ErrorAction SilentlyContinue |
  Where-Object { $_.Extension -in @('.java', '.class', '.jar') })) "Chat must not contain Java artifacts"

$nativeOutsideRepository = @(
  Get-ChildItem -LiteralPath $repoRoot -Directory |
    Where-Object { $_.Name -ne "legacy-monolith" } |
    ForEach-Object {
      $javaRoot = Join-Path $_.FullName "src\main\java"
      if (Test-Path -LiteralPath $javaRoot) { Get-ChildItem -LiteralPath $javaRoot -Recurse -File -Filter *.java }
    } |
    Where-Object {
      $source = Get-Content -LiteralPath $_.FullName -Raw
      $source -match '(?i)nativeQuery\s*=\s*true' -and $_.FullName -notmatch '[\\/]repository[\\/]'
    }
)
Assert-Condition ($nativeOutsideRepository.Count -eq 0) "nativeQuery=true must stay in repository packages"

  $notificationConfig = Get-Content -LiteralPath (Join-Path $repoRoot "notification-service/src/main/resources/application.yml") -Raw
Assert-Condition ($notificationConfig -match 'ddl-auto:\s*validate') "notification production config must validate schema"

foreach ($service in @("order-service", "ticket-service")) {
  $base = Get-Content -LiteralPath (Join-Path $repoRoot "$service/src/main/resources/application.yml") -Raw
  Assert-Condition ($base -match 'DataSourceAutoConfiguration') "$service base must retain DataSource exclusion"
  Assert-Condition ($base -notmatch '(?m)^\s+datasource:') "$service base must not enable DataSource"
  foreach ($profile in @("docker", "prod")) {
    $profileText = Get-Content -LiteralPath (Join-Path $repoRoot "$service/src/main/resources/application-$profile.yml") -Raw
    Assert-Condition ($profileText -match 'flyway:') "$service/$profile must configure Flyway"
    $effective = $base + "`n" + $profileText
    Assert-Condition ($effective -match 'ddl-auto:\s*validate') "$service/$profile must validate JPA schema"
  }
}

$ticketConfig = (Get-ChildItem -LiteralPath (Join-Path $repoRoot 'ticket-service/src/main/resources') -Filter 'application*.yml' |
    ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }) -join "`n"
$orderConfig = (Get-ChildItem -LiteralPath (Join-Path $repoRoot 'order-service/src/main/resources') -Filter 'application*.yml' |
    ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }) -join "`n"
Assert-Condition ($ticketConfig.Contains('TICKET_DATABASE_URL')) 'ticket-service must own its datasource URL'
Assert-Condition (-not $ticketConfig.Contains('ORDER_DATABASE_URL')) 'ticket-service must not reference order database'
Assert-Condition (-not $ticketConfig.Contains('SPRING_DATASOURCE_')) 'ticket-service must not use shared datasource credentials'
Assert-Condition ($orderConfig.Contains('ORDER_DATABASE_URL')) 'order-service must own its datasource URL'
Assert-Condition (-not $orderConfig.Contains('TICKET_DATABASE_URL')) 'order-service must not reference ticket database'
Assert-Condition (-not $orderConfig.Contains('SPRING_DATASOURCE_')) 'order-service must not use shared datasource credentials'

$powershellCommand = if (Get-Command pwsh -ErrorAction SilentlyContinue) { "pwsh" } else { "powershell" }
$verifyOutput = & $powershellCommand -NoProfile -ExecutionPolicy Bypass -File $verifyScript 2>&1
Assert-Condition ($LASTEXITCODE -eq 0) ("verify-architecture.ps1 must pass: " + ($verifyOutput -join "`n"))
Write-Output "PASS: architectural guardrail regression checks"
