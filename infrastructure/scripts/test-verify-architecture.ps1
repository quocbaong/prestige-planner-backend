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

# Regression coverage for the independent Python AI boundary. The mutation is
# restored in finally, so this test does not leave a repository change behind.
$aiRoot = Join-Path $repoRoot "ai-service"
$aiRequired = @(
  "requirements.txt", "requirements-dev.txt", "pyproject.toml", "Dockerfile", "README.md",
  "app\main.py", "app\config.py", "app\api\health.py",
  "app\middleware\correlation_id.py", "app\observability\logging.py", "tests\test_config.py",
  "tests\test_health.py", "tests\test_logging.py"
)
foreach ($relative in $aiRequired) {
  Assert-Condition (Test-Path -LiteralPath (Join-Path $aiRoot $relative) -PathType Leaf) "AI Python skeleton must contain $relative"
}
Assert-Condition (-not (Test-Path -LiteralPath (Join-Path $aiRoot "pom.xml") -PathType Leaf)) "AI must not contain pom.xml"
Assert-Condition (-not (Get-ChildItem -LiteralPath $aiRoot -Recurse -File -ErrorAction SilentlyContinue |
  Where-Object { $_.FullName -notmatch "[\\/]target[\\/]" -and $_.Extension -in @('.java', '.class', '.jar') })) "AI must not contain Java artifacts"
$aiDockerfile = Get-Content -LiteralPath (Join-Path $aiRoot "Dockerfile") -Raw
Assert-Condition ($aiDockerfile -match 'python:3\.12-slim') "AI must use Python 3.12 slim"
Assert-Condition ($aiDockerfile -match '(?m)^USER ai\s*$') "AI must run as non-root ai user"
Assert-Condition ($aiDockerfile -match '/actuator/health/readiness') "AI Dockerfile must define readiness healthcheck"
$aiProductionFiles = Get-ChildItem -LiteralPath $aiRoot -Recurse -File -Force -ErrorAction SilentlyContinue |
  Where-Object { $_.FullName -notmatch "[\\/](target|\.venv|__pycache__|\.pytest_cache|\.ruff_cache|\.git)[\\/]" }
$aiText = ($aiProductionFiles | Where-Object { $_.Name -ne 'README.md' -and $_.FullName -notmatch "[\\/]tests[\\/]" } |
  ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }) -join "`n"
Assert-Condition ($aiText -notmatch '(?i)sqlalchemy|sqlmodel|psycopg|asyncpg|alembic|pymongo|motor|boto3|redis|kafka|openai|anthropic|langchain|transformers|tensorflow|\bembedding\b|\brag\b|\bcopilot\b|\bagent\b|org\.springframework|<project\b') "AI must not contain forbidden persistence/provider/framework markers"

$composeText = Get-Content -LiteralPath (Join-Path $repoRoot "docker-compose.yml") -Raw
Assert-Condition ($composeText -match 'AI_SERVICE_URL:\s*\$\{AI_SERVICE_URL:-http://ai-service:8080\}') "Gateway Compose must target the AI container when explicitly enabled"
Assert-Condition ($composeText -match 'ROUTE_AI_SERVICE_ENABLED:\s*\$\{ROUTE_AI_SERVICE_ENABLED:-false\}') "Gateway Compose must keep the AI route disabled by default"

$phase2Verifier = Get-Content -LiteralPath (Join-Path $repoRoot "infrastructure\scripts\verify-phase2.ps1") -Raw
Assert-Condition ($phase2Verifier -match "ai-service\\\.venv") "Phase 2 verification must use the AI virtual environment"
Assert-Condition ($phase2Verifier -notmatch '(?m)AI (Ruff|pytest|dependency audit).*\{\s*py\s+-3\.12') "AI verification tools must not run from global Python"

$aiMainPath = Join-Path $aiRoot "app\main.py"
$aiMainOriginal = [IO.File]::ReadAllText($aiMainPath)
try {
  [IO.File]::WriteAllText($aiMainPath, $aiMainOriginal + "`nimport sqlalchemy`n", [Text.UTF8Encoding]::new($false))
  $verifyCommand = if (Get-Command pwsh -ErrorAction SilentlyContinue) { "pwsh" } else { "powershell" }
  $previousErrorAction = $ErrorActionPreference
  $ErrorActionPreference = "Continue"
  & $verifyCommand -NoProfile -ExecutionPolicy Bypass -File $verifyScript *> $null
  $mutationExitCode = $LASTEXITCODE
  $ErrorActionPreference = $previousErrorAction
  Assert-Condition ($mutationExitCode -ne 0) "architecture verification must reject an AI forbidden dependency"
} finally {
  [IO.File]::WriteAllText($aiMainPath, $aiMainOriginal, [Text.UTF8Encoding]::new($false))
}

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
