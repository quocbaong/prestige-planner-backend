param(
  [string]$RepositoryRoot = "",
  [string]$AllowlistPath = ""
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($RepositoryRoot)) {
  $RepositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
}
$root = (Resolve-Path $RepositoryRoot).Path

if ([string]::IsNullOrWhiteSpace($AllowlistPath)) {
  $AllowlistPath = Join-Path $root "scripts\jpa-persistence-allowlist.txt"
}

$serviceDirs = @(
  "auth-service", "user-service", "event-service", "ticket-service",
  "order-service", "payment-service", "marketplace-service",
  "notification-service", "gateway-service"
)
$polyglotServiceDirs = @("chat-service")
$pythonServiceDirs = @("ai-service")
$persistenceServices = @(
  "auth-service", "user-service", "event-service", "order-service",
  "ticket-service", "payment-service", "notification-service"
)
$violations = [System.Collections.Generic.List[string]]::new()

function Relative-RepoPath([string]$path) {
  $full = [IO.Path]::GetFullPath($path)
  $rootUri = New-Object Uri(($root.TrimEnd("\") + "\"))
  $fileUri = New-Object Uri($full)
  $relative = [Uri]::UnescapeDataString($rootUri.MakeRelativeUri($fileUri).ToString())
  return $relative.Replace("/", "/")
}

function Add-Violation([string]$message) {
  $violations.Add($message)
}

function Read-Allowlist {
  if (-not (Test-Path -LiteralPath $AllowlistPath -PathType Leaf)) {
    Add-Violation "missing persistence allowlist: $(Relative-RepoPath $AllowlistPath)"
    return @()
  }
  return @(
    Get-Content -LiteralPath $AllowlistPath |
      ForEach-Object { $_.Trim() } |
      Where-Object { $_ -and -not $_.StartsWith("#") }
  )
}

function Is-RepositoryPackage([string]$relativePath) {
  return $relativePath -match "(^|/)src/main/java/.*/repository/"
}

$allowlist = Read-Allowlist
$allowlistSet = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
foreach ($entry in $allowlist) {
  if (-not $allowlistSet.Add($entry)) {
    Add-Violation "duplicate persistence allowlist entry: $entry"
  }
  if ($entry -match "\.\.|^/" -or $entry -notmatch "^[^/]+/src/main/java/.+\.java$") {
    Add-Violation "invalid persistence allowlist entry: $entry"
  }
  $entryAbsolute = Join-Path $root ($entry.Replace("/", "\"))
  if (-not (Test-Path -LiteralPath $entryAbsolute -PathType Leaf)) {
    Add-Violation "allowlist entry does not exist: $entry"
  }
}

# Preserve the existing service/dependency boundary checks.
foreach ($service in $serviceDirs) {
  $serviceRoot = Join-Path $root $service
  $pomPath = Join-Path $serviceRoot "pom.xml"
  if (-not (Test-Path -LiteralPath $pomPath -PathType Leaf)) {
    Add-Violation "missing module POM: $service/pom.xml"
    continue
  }
  $pom = Get-Content -LiteralPath $pomPath -Raw
  $dependencyBlock = [regex]::Match($pom, '(?s)<dependencies>.*?</dependencies>').Value
  if ($dependencyBlock -match "legacy-monolith|<artifactId>.*-service</artifactId>") {
    Add-Violation "$service/pom.xml contains a forbidden service dependency"
  }
}

# Chat is intentionally outside the Maven reactor. Keep an explicit
# polyglot boundary check so removing its POM cannot remove its guardrails.
function Assert-ChatContains([string]$text, [string]$label, [string]$pattern) {
  if ($text -notmatch $pattern) { Add-Violation "$label is missing required marker: $pattern" }
}

foreach ($service in $polyglotServiceDirs) {
  $serviceRoot = Join-Path $root $service
  $packagePath = Join-Path $serviceRoot "package.json"
  $lockPath = Join-Path $serviceRoot "package-lock.json"
  $dockerfilePath = Join-Path $serviceRoot "Dockerfile"
  $readmePath = Join-Path $serviceRoot "README.md"
  $healthTestPath = Join-Path $serviceRoot "test\health.test.js"
  foreach ($required in @($packagePath, $lockPath, $dockerfilePath, $readmePath, $healthTestPath)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
      Add-Violation "Chat polyglot skeleton is missing: $(Relative-RepoPath $required)"
    }
  }

  if (Test-Path -LiteralPath $serviceRoot -PathType Container) {
    $chatFiles = Get-ChildItem -LiteralPath $serviceRoot -Recurse -File |
      Where-Object { $_.FullName -notmatch "[\\/]node_modules[\\/]" }
    foreach ($file in $chatFiles) {
      $relative = Relative-RepoPath $file.FullName
      if ($file.Extension -in @(".java", ".class", ".jar") -or $file.Name -eq "pom.xml") {
        Add-Violation "Chat must not contain Java/Maven artifacts: $relative"
      }
      $text = Get-Content -LiteralPath $file.FullName -Raw -ErrorAction SilentlyContinue
      if ($file.Extension -ne ".md" -and $text -match "org\.springframework|spring\.application|SpringBootTest|<project\b|DynamoDB|Prisma|TypeORM|Sequelize|JDBC|EntityManager|JWT_SECRET") {
        Add-Violation "Chat contains a forbidden dependency/config marker: $relative"
      }
    }
  }

  if (Test-Path -LiteralPath $packagePath -PathType Leaf) {
    try { $chatPackage = Get-Content -LiteralPath $packagePath -Raw | ConvertFrom-Json }
    catch { Add-Violation "Chat package.json is invalid JSON"; $chatPackage = $null }
    if ($null -ne $chatPackage) {
      if ($chatPackage.dependencies.express -notmatch "(^|[^0-9])4\.") {
        Add-Violation "Chat must use Express 4"
      }
      if ($chatPackage.scripts.test -notmatch "node --test" -or $chatPackage.scripts.lint -notmatch "lint") {
        Add-Violation "Chat package.json must define node test and lint scripts"
      }
    }
  }

  if (Test-Path -LiteralPath $dockerfilePath -PathType Leaf) {
    $dockerfile = Get-Content -LiteralPath $dockerfilePath -Raw
    Assert-ChatContains $dockerfile "Chat Node 20 base image" 'node:20-alpine'
    Assert-ChatContains $dockerfile "Chat reproducible install" 'npm ci'
    Assert-ChatContains $dockerfile "Chat non-root runtime" 'USER chat'
    Assert-ChatContains $dockerfile "Chat container port" 'EXPOSE 8080'
    Assert-ChatContains $dockerfile "Chat healthcheck" '/actuator/health/readiness'
  }
}

# AI is a separate Python runtime boundary. Keep this check independent from
# Chat so each polyglot service retains its own dependency and security rules.
function Assert-PythonContains([string]$text, [string]$label, [string]$pattern) {
  if ($text -notmatch $pattern) { Add-Violation "$label is missing required marker: $pattern" }
}

foreach ($service in $pythonServiceDirs) {
  $serviceRoot = Join-Path $root $service
  $required = @(
    "Dockerfile", ".dockerignore", ".gitignore", ".env.example", "README.md",
    "requirements.txt", "requirements-dev.txt", "pyproject.toml",
    "app\__init__.py", "app\main.py", "app\config.py",
    "app\api\__init__.py", "app\api\health.py",
    "app\middleware\__init__.py", "app\middleware\correlation_id.py",
    "app\observability\__init__.py", "app\observability\logging.py",
    "app\observability\metrics.py", "tests\__init__.py", "tests\test_config.py",
    "tests\test_health.py", "tests\test_logging.py"
  )
  foreach ($relative in $required) {
    if (-not (Test-Path -LiteralPath (Join-Path $serviceRoot $relative) -PathType Leaf)) {
      Add-Violation "AI Python skeleton is missing: $service/$relative"
    }
  }

  if (Test-Path -LiteralPath $serviceRoot -PathType Container) {
    $pythonFiles = Get-ChildItem -LiteralPath $serviceRoot -Recurse -File -Force -ErrorAction SilentlyContinue |
      Where-Object {
        $_.FullName -notmatch "[\\/](target|\.venv|__pycache__|\.pytest_cache|\.ruff_cache|\.git)[\\/]" -and
        $_.Extension -notin @('.pyc', '.pyo')
      }
    foreach ($file in $pythonFiles) {
      $relative = Relative-RepoPath $file.FullName
      if ($file.Name -eq '.env' -or $file.Extension -in @('.java', '.class', '.jar') -or $file.Name -eq 'pom.xml') {
        Add-Violation "AI must not contain generated secrets or Java/Maven artifacts: $relative"
      }
      $text = Get-Content -LiteralPath $file.FullName -Raw -ErrorAction SilentlyContinue
      if (($file.Extension -ne '.md' -and $relative -notmatch '^ai-service/contracts/.*\.json$') -and $text -match '(?i)org\.springframework|spring\.application|SpringBootTest|<project\b|sqlalchemy|sqlmodel|psycopg|asyncpg|alembic|pymongo|motor|boto3|botocore|redis|kafka|openai|anthropic|google-generativeai|langchain|llama[-_]index|transformers|pytorch|tensorflow|Socket\.IO|socket\.io') {
        Add-Violation "AI contains a forbidden dependency or feature marker: $relative"
      }
      if (($file.Extension -ne '.md' -and $relative -notmatch '^ai-service/contracts/.*\.json$') -and $relative -notmatch '^ai-service/tests/' -and $text -match '(?i)\bembedding\b|\bvector(store)?\b|\brag\b|\brecommend(ation)?\b|\bforecast(ing)?\b|\bsentiment\b|\bcopilot\b|\bagent\b') {
        Add-Violation "AI contains a forbidden feature marker: $relative"
      }
      if (($file.Extension -ne '.md' -and $relative -notmatch '^ai-service/contracts/.*\.json$') -and $text -match '(?i)legacy-monolith|auth-service|user-service|event-service|ticket-service|order-service|payment-service|notification-service|marketplace-service|chat-service|DATABASE_URL|DB_PASSWORD|KAFKA_|REDIS_|AWS_|MODEL_API_KEY|OPENAI_API_KEY') {
        Add-Violation "AI contains a legacy/service dependency or business credential marker: $relative"
      }
    }
  }

  $requirements = Join-Path $serviceRoot 'requirements.txt'
  if (Test-Path -LiteralPath $requirements -PathType Leaf) {
    $requirementLines = Get-Content -LiteralPath $requirements |
      Where-Object { $_.Trim() -and -not $_.Trim().StartsWith('#') }
    foreach ($line in $requirementLines) {
      if ($line.Trim() -notmatch '^[A-Za-z0-9_.-]+==\d+(\.\d+){1,3}$') {
        Add-Violation "AI production requirement is not exactly pinned: $service/requirements.txt: $line"
      }
    }
  }

  $dockerfilePath = Join-Path $serviceRoot 'Dockerfile'
  if (Test-Path -LiteralPath $dockerfilePath -PathType Leaf) {
    $dockerfile = Get-Content -LiteralPath $dockerfilePath -Raw
    Assert-PythonContains $dockerfile 'AI Python 3.12 runtime' 'python:3\.12-slim'
    Assert-PythonContains $dockerfile 'AI production dependency install' 'pip install.*requirements\.txt'
    Assert-PythonContains $dockerfile 'AI non-root runtime' '(?m)^USER ai\s*$'
    Assert-PythonContains $dockerfile 'AI container port' '(?m)^EXPOSE 8080\s*$'
    Assert-PythonContains $dockerfile 'AI readiness healthcheck' '/actuator/health/readiness'
    Assert-PythonContains $dockerfile 'AI direct Uvicorn entrypoint' '"uvicorn"'
  }
}

$composePath = Join-Path $root 'docker-compose.yml'
if (Test-Path -LiteralPath $composePath -PathType Leaf) {
  $compose = Get-Content -LiteralPath $composePath -Raw
  Assert-PythonContains $compose 'Gateway AI service URL' 'AI_SERVICE_URL:\s*\$\{AI_SERVICE_URL:-http://ai-service:8080\}'
  Assert-PythonContains $compose 'Gateway AI route disabled default' 'ROUTE_AI_SERVICE_ENABLED:\s*\$\{ROUTE_AI_SERVICE_ENABLED:-false\}'
}

$productionFiles = [System.Collections.Generic.List[object]]::new()
foreach ($service in $serviceDirs) {
  $sourceRoot = Join-Path $root "$service/src/main/java"
  if (-not (Test-Path -LiteralPath $sourceRoot -PathType Container)) { continue }
  Get-ChildItem -LiteralPath $sourceRoot -Recurse -File -Filter *.java | ForEach-Object {
    $productionFiles.Add([pscustomobject]@{
      Relative = Relative-RepoPath $_.FullName
      Absolute = $_.FullName
      Source = Get-Content -LiteralPath $_.FullName -Raw
    })
  }
}

$forbiddenPattern = '(?m)\b(JdbcTemplate|NamedParameterJdbcTemplate|EntityManager)\b|@PersistenceContext'
$actualForbidden = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
foreach ($file in $productionFiles) {
  if ($file.Source -match $forbiddenPattern) {
    [void]$actualForbidden.Add($file.Relative)
    if (-not $allowlistSet.Contains($file.Relative)) {
      Add-Violation "forbidden persistence API outside allowlist: $($file.Relative)"
    }
  }
}

foreach ($entry in $allowlist) {
  $file = $productionFiles | Where-Object Relative -ieq $entry | Select-Object -First 1
  if ($null -eq $file) {
    Add-Violation "allowlist entry is not production Java: $entry"
    continue
  }
  if ($file.Source -notmatch '\bJdbcTemplate\b') {
    Add-Violation "stale persistence allowlist entry (no JdbcTemplate remains): $entry"
  }
}

# Native JPA SQL must remain behind a repository boundary. Existing direct
# JDBC SQL is tolerated only as part of the explicit transitional baseline.
foreach ($file in $productionFiles) {
  if ($file.Source -match '(?i)nativeQuery\s*=\s*true' -and -not (Is-RepositoryPackage $file.Relative)) {
    Add-Violation "nativeQuery=true outside repository package: $($file.Relative)"
  }

  $hasSql = $file.Source -match '(?im)\b(select\s+.+\s+from|insert\s+into|update\s+\w+\s+set|delete\s+from)\b'
  if ($hasSql -and -not (Is-RepositoryPackage $file.Relative) -and -not $allowlistSet.Contains($file.Relative)) {
    Add-Violation "native SQL outside repository package: $($file.Relative)"
  }
}

# Services use opaque UUIDs instead of JPA relationships across bounded
# contexts. Keep relationship annotations out of production microservices.
foreach ($file in $productionFiles) {
  if ($file.Source -match '@(ManyToOne|OneToMany|OneToOne|ManyToMany|JoinColumn|JoinTable)') {
    Add-Violation "JPA relationship annotation requires explicit architecture review: $($file.Relative)"
  }
}

function Assert-Contains([string]$text, [string]$label, [string]$pattern) {
  if ($text -notmatch $pattern) { Add-Violation "$label is missing required marker: $pattern" }
}

function Assert-ContainsAny([string]$text, [string]$label, [string[]]$needles) {
  foreach ($needle in $needles) {
    if ($text.Contains($needle)) { return }
  }
  Add-Violation "$label is missing all expected markers: $($needles -join ', ')"
}

function Assert-ContainsNone([string]$text, [string]$label, [string[]]$needles) {
  foreach ($needle in $needles) {
    if ($text.Contains($needle)) { Add-Violation "$label contains forbidden marker '$needle'" }
  }
}

function Effective-Config([string]$service, [string]$profile) {
  $resourceRoot = Join-Path $root "$service/src/main/resources"
  $paths = @(
    (Join-Path $resourceRoot "application.yml"),
    (Join-Path $resourceRoot "application-$profile.yml")
  )
  return (($paths | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
      ForEach-Object { Get-Content -LiteralPath $_ -Raw }) -join "`n")
}

# Order/Ticket base profiles intentionally have DataSource auto-configuration
# disabled. Their persistence-enabled Docker/production profiles are checked.
$profilesByService = @{
  "auth-service" = @("prod", "docker")
  "user-service" = @("prod", "docker")
  "event-service" = @("prod", "docker")
  "order-service" = @("prod", "docker")
  "ticket-service" = @("prod", "docker")
  "payment-service" = @("prod", "docker")
  "notification-service" = @("prod", "docker")
}

foreach ($service in $persistenceServices) {
  $pom = Get-Content -LiteralPath (Join-Path $root "$service/pom.xml") -Raw
  Assert-Contains $pom "$service Flyway dependency" '<artifactId>flyway-core</artifactId>'
  Assert-Contains $pom "$service PostgreSQL Flyway dependency" '<artifactId>flyway-database-postgresql</artifactId>'

  foreach ($profile in $profilesByService[$service]) {
    $config = Effective-Config $service $profile
    Assert-Contains $config "$service/$profile datasource" '(?m)^\s+datasource:'
    Assert-Contains $config "$service/$profile Flyway" '(?m)^\s+flyway:'
    Assert-Contains $config "$service/$profile Flyway location" 'classpath:db/migration'
    Assert-Contains $config "$service/$profile ddl-auto" '(?m)ddl-auto:\s*validate\s*$'
    $profilePath = Join-Path $root "$service/src/main/resources/application-$profile.yml"
    if (Test-Path -LiteralPath $profilePath -PathType Leaf) {
      $profileText = Get-Content -LiteralPath $profilePath -Raw
      if ($profileText -match '(?m)flyway:\s*\r?\n\s+enabled:\s*(false|\$\{[^}]+:false\})') {
        Add-Violation "$service/$profile disables Flyway while persistence is active"
      }
    }
  }
}

foreach ($service in @("order-service", "ticket-service")) {
  $basePath = Join-Path $root "$service/src/main/resources/application.yml"
  $base = Get-Content -LiteralPath $basePath -Raw
  Assert-Contains $base "$service base DataSource exclusion" 'org\.springframework\.boot\.autoconfigure\.jdbc\.DataSourceAutoConfiguration'
  if ($base -match '(?m)^\s+datasource:') {
    Add-Violation "$service base profile unexpectedly enables a datasource"
  }
}

# Preserve the existing database ownership boundary checks.
$ticketConfig = (Get-ChildItem -LiteralPath (Join-Path $root 'ticket-service/src/main/resources') -Filter 'application*.yml' |
    ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }) -join "`n"
$orderConfig = (Get-ChildItem -LiteralPath (Join-Path $root 'order-service/src/main/resources') -Filter 'application*.yml' |
    ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }) -join "`n"

Assert-ContainsAny $ticketConfig 'ticket-service datasource URL' @('TICKET_DATABASE_URL')
Assert-ContainsAny $ticketConfig 'ticket-service datasource username' @('TICKET_DB_USERNAME')
Assert-ContainsAny $ticketConfig 'ticket-service datasource password' @('TICKET_DB_PASSWORD')
Assert-ContainsAny $ticketConfig 'ticket-service database name' @('ticket_db')
Assert-ContainsNone $ticketConfig 'ticket-service database credentials' @(
  'ORDER_DATABASE_URL', 'ORDER_DB_', 'SPRING_DATASOURCE_',
  'LEGACY_DATABASE_URL', 'LEGACY_DB_', 'legacydb', 'legacy_owner'
)

Assert-ContainsAny $orderConfig 'order-service datasource URL' @('ORDER_DATABASE_URL')
Assert-ContainsAny $orderConfig 'order-service datasource username' @('ORDER_DB_USERNAME')
Assert-ContainsAny $orderConfig 'order-service datasource password' @('ORDER_DB_PASSWORD')
Assert-ContainsAny $orderConfig 'order-service database name' @('order_db')
Assert-ContainsNone $orderConfig 'order-service database credentials' @(
  'TICKET_DATABASE_URL', 'TICKET_DB_', 'SPRING_DATASOURCE_',
  'LEGACY_DATABASE_URL', 'LEGACY_DB_', 'legacydb', 'legacy_owner'
)

if ($violations.Count -gt 0) {
  $violations | ForEach-Object { Write-Error $_ -ErrorAction Continue }
  exit 1
}

$transitionalCount = @($actualForbidden | Where-Object { $allowlistSet.Contains($_) }).Count
Write-Output "PASS: service boundaries, JPA persistence guardrails, Flyway/ddl-auto profiles"
Write-Output "TRANSITIONAL_JDBC_ALLOWLIST_ENTRIES=$transitionalCount"
