param(
  [string]$BaseUrl = "http://localhost:8080",
  [string]$Output = "docs/openapi/monolith-runtime-as-is.json"
)
$ErrorActionPreference = "Stop"
$uri = "$BaseUrl/api-docs"
$outputDirectory = Split-Path -Parent $Output
if ($outputDirectory) {
  New-Item -ItemType Directory -Force -Path $outputDirectory | Out-Null
}
$temporaryOutput = "$Output.tmp"
Invoke-WebRequest -UseBasicParsing $uri -OutFile $temporaryOutput

try {
  $document = Get-Content -Raw -LiteralPath $temporaryOutput | ConvertFrom-Json
  if (-not $document.openapi -or -not $document.paths) {
    throw "The response from $uri is not an OpenAPI document."
  }

  $requiredPaths = @(
    '/api/v1/auth/login',
    '/api/v1/events',
    '/api/v1/organizer/events',
    '/api/v1/admin/feedback',
    '/api/v1/admin/feedback/action'
  )
  $actualPaths = @($document.paths.PSObject.Properties.Name)
  $missingPaths = @($requiredPaths | Where-Object { $_ -notin $actualPaths })
  if ($missingPaths.Count -gt 0) {
    throw "Runtime OpenAPI is missing required path(s): $($missingPaths -join ', ')"
  }

  Move-Item -Force -LiteralPath $temporaryOutput -Destination $Output
} catch {
  Remove-Item -Force -LiteralPath $temporaryOutput -ErrorAction SilentlyContinue
  throw
}

$hash = (Get-FileHash $Output -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Output "OpenAPI exported from $uri"
Write-Output "Paths: $(@($document.paths.PSObject.Properties.Name).Count)"
Write-Output "SHA-256: $hash"
