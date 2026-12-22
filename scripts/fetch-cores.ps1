param([string]$Platform = 'all')
$ErrorActionPreference = 'Stop'
if ($Platform -notin @('all','windows','android')) { throw 'Platform must be all, windows, or android' }
& node (Join-Path $PSScriptRoot 'fetch-cores.cjs') --platform $Platform
if ($LASTEXITCODE -ne 0) { throw "Verified core/source fetch failed with exit code $LASTEXITCODE" }
