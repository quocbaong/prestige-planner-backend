$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$state = Join-Path $root 'infrastructure/phase6/phase6-writer-state.env'
$composeCommandArgs = @($args)
$composeArgs = @('--env-file', '.env', '--env-file', 'infrastructure/phase6/phase6-writer-state.env', '--profile', 'all')
if ($composeCommandArgs) { $composeArgs += $composeCommandArgs }
& docker compose @composeArgs
exit $LASTEXITCODE
