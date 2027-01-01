#Requires -Version 7.2
[CmdletBinding(DefaultParameterSetName = 'Hosted')]
param(
    [Parameter(ParameterSetName = 'Vm')][switch]$DisposableVm,
    [Parameter(ParameterSetName = 'ReadOnly')][switch]$VerifyOnly
)
# The unmodified installers both use the real product ID and registry keys.
$ErrorActionPreference = 'Stop'
if (-not $VerifyOnly) {
    & (Join-Path $PSScriptRoot 'assert-windows-installer-environment.ps1') -DisposableVm:$DisposableVm
}
$project = Split-Path $PSScriptRoot -Parent
$upgrade = Get-Content -LiteralPath (Join-Path $project 'tests/fixtures/windows-upgrade-baseline.json') -Raw | ConvertFrom-Json
if ($upgrade.version -notmatch '^\d+\.\d+\.\d+$' -or $upgrade.targetVersion -notmatch '^\d+\.\d+\.\d+$' -or
    $upgrade.sha256 -notmatch '^[0-9a-f]{64}$') { throw 'Invalid upgrade fixture.' }
$baselineName = "Mica-$($upgrade.version)-Windows-x64-Setup.exe"
$node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$nodeCheck = & $node -p 'process.arch === "x64" && Number(process.versions.node.split(".")[0]) >= 22'
if ($LASTEXITCODE -ne 0 -or $nodeCheck -ne 'true') { throw 'An x64 Node.js 22+ runtime is required.' }

$offline = $DisposableVm -or $VerifyOnly
if ($offline) {
    $meta = Get-Content -LiteralPath (Join-Path $project 'windows-audit.json') -Raw | ConvertFrom-Json
    $baseline = Join-Path $project "installers/$baselineName"
    $setup = Join-Path $project "installers/Mica-$($upgrade.targetVersion)-Windows-x64-Setup.exe"
    if ($meta.version -ne $upgrade.targetVersion) { throw 'Wrong candidate for the offline upgrade audit.' }
    foreach ($required in 'scripts/assert-windows-installer-environment.ps1', 'scripts/cold-start-verify.cjs',
        'scripts/native-dialog.ps1', 'tests/fixtures/cold-start-library.json', 'node_modules/playwright/index.js',
        'node_modules/playwright-core/index.js') {
        if (-not (Test-Path -LiteralPath (Join-Path $project $required) -PathType Leaf)) { throw "Missing audit input: $required" }
    }
    $temp = [IO.Path]::GetTempPath()
} else {
    $meta = Get-Content -LiteralPath (Join-Path $project 'release/windows-build.json') -Raw | ConvertFrom-Json
    if ($meta.output -ne $env:MICA_WINDOWS_DIRECTORY -or $meta.output -notmatch '^release/windows-[a-zA-Z0-9]+$' -or
        $meta.version -notmatch '^\d+\.\d+\.\d+$' -or
        $meta.installer -cne "$($meta.output)/Mica-$($meta.version)-Windows-x64-Setup.exe") { throw 'Wrong installer artifact.' }
    $setup = Join-Path $project $meta.installer
    $runtime = Join-Path $project "$($meta.output)/win-unpacked"
    $temp = $env:RUNNER_TEMP
}
if ($meta.platform -ne 'windows-x64' -or $meta.sha256 -notmatch '^[0-9a-f]{64}$' -or (Get-Item -LiteralPath $setup).Length -ne $meta.bytes -or
    (Get-FileHash -LiteralPath $setup).Hash -ne $meta.sha256) { throw 'Wrong installer artifact.' }

function Get-FileMap([string]$Directory) {
    Get-ChildItem -LiteralPath $Directory -File -Recurse | ForEach-Object {
        [pscustomobject]@{
            File = [IO.Path]::GetRelativePath($Directory, $_.FullName).Replace('\', '/')
            Sha256 = (Get-FileHash -LiteralPath $_.FullName).Hash
        }
    }
}

$payload = @(if ($offline) { $meta.runtime } else { Get-FileMap $runtime })
$names = @{}
foreach ($entry in $payload) {
    if ($entry.file -notmatch '^[a-zA-Z0-9._-]+(?:/[a-zA-Z0-9._-]+)*$' -or
        $entry.file -match '(?:^|/)\.{1,2}(?:/|$)' -or $entry.sha256 -notmatch '^[a-f0-9]{64}$' -or
        $names.ContainsKey($entry.file)) { throw 'Invalid runtime file list.' }
    $names[$entry.file] = $true
}
foreach ($name in 'Mica.exe', 'version', 'resources/app.asar', 'resources/default_app.asar') {
    if (-not $names.ContainsKey($name)) { throw "Missing expected runtime file: $name" }
}

$crossVersion = $meta.version -eq $upgrade.targetVersion
function Assert-Baseline([string]$File) {
    if ((Get-FileHash -LiteralPath $File).Hash -ne $upgrade.sha256) {
        throw 'Unexpected baseline installer. Refusing to execute it.'
    }
    "MICA_BASELINE_INSTALLER_VERIFIED version=$($upgrade.version) sha256=$($upgrade.sha256)"
}
if ($offline) { Assert-Baseline $baseline }
"MICA_CANDIDATE_INSTALLER_VERIFIED version=$($meta.version) sha256=$($meta.sha256)"
if ($VerifyOnly) {
    "MICA_INSTALLER_INPUTS_OK runtimeEntries=$($payload.Count) installed=false"
    return
}

$id = 'fdace732-5c1d-5f0f-9489-892c372f067c'
$key = "Software\$id"
$uninstall = "Software\Microsoft\Windows\CurrentVersion\Uninstall\$id"
$profileDir = Join-Path $env:APPDATA 'mica-browser'
foreach ($hive in [Microsoft.Win32.RegistryHive]::CurrentUser, [Microsoft.Win32.RegistryHive]::LocalMachine) {
    foreach ($view in [Microsoft.Win32.RegistryView]::Registry64, [Microsoft.Win32.RegistryView]::Registry32) {
        $registry = [Microsoft.Win32.RegistryKey]::OpenBaseKey($hive, $view)
        try {
            foreach ($name in $key, $uninstall) {
                $existing = $registry.OpenSubKey($name)
                if ($existing) {
                    $existing.Dispose()
                    throw 'Mica installation already exists; refusing to touch it.'
                }
            }
        } finally { $registry.Dispose() }
    }
}
foreach ($dir in $profileDir, (Join-Path $env:APPDATA 'Mica'), (Join-Path $env:LOCALAPPDATA 'Programs/Mica'),
    (Join-Path $env:ProgramFiles 'Mica')) {
    if (Test-Path -LiteralPath $dir) { throw 'A Mica installation or profile already exists; refusing to touch it.' }
}
if (Get-Process -Name Mica -ErrorAction SilentlyContinue) { throw 'Mica is already running; refusing to touch it.' }
$root = Join-Path $temp ('Mica installer ' + [Guid]::NewGuid().ToString('N'))
$target = Join-Path $root 'Mica'
$other = Join-Path $root 'Different folder\Mica'
$installedExe = Join-Path $target 'Mica.exe'
$uninstaller = Join-Path $target 'Uninstall Mica.exe'
$null = New-Item -ItemType Directory -Path $root
if ($crossVersion -and -not $offline) {
    $baseline = Join-Path $root $baselineName
    Invoke-WebRequest -Uri "https://github.com/smcloudcat/mica/releases/download/v$($upgrade.version)/$baselineName" `
        -OutFile $baseline -TimeoutSec 120
    Assert-Baseline $baseline
}
$null = New-Item -ItemType Directory -Path $profileDir
$marker = Join-Path $profileDir 'mica-ci-preserve.txt'
$markerValue = [Guid]::NewGuid().ToString('N')
[IO.File]::WriteAllText($marker, $markerValue)
$markerHash = (Get-FileHash -LiteralPath $marker).Hash

function Invoke-Setup([string]$Installer, [int]$Expected, [string]$Version, [string]$Destination = '') {
    # NSIS requires an unquoted /D as the last parameter, even for paths with spaces.
    $arguments = '/S /currentuser'
    if ($Destination) { $arguments += " /D=$Destination" }
    $proc = Start-Process -FilePath $Installer -ArgumentList $arguments -WindowStyle Hidden -Wait -PassThru
    if ($proc.ExitCode -ne $Expected) { throw "Setup exit $($proc.ExitCode), expected $Expected" }
    $location = Get-ItemPropertyValue -LiteralPath "HKCU:\$key" -Name InstallLocation
    $registeredVersion = Get-ItemPropertyValue -LiteralPath "HKCU:\$uninstall" -Name DisplayVersion
    $binaryVersion = (Get-Item -LiteralPath $installedExe).VersionInfo.FileVersion
    if ($location -ne $target -or $registeredVersion -ne $Version -or $binaryVersion -ne $Version) {
        throw 'Wrong Mica installation or version.'
    }
    if ((Get-FileHash -LiteralPath $marker).Hash -ne $markerHash) { throw 'Profile marker changed.' }
}

function Assert-Files([string]$Directory, [object[]]$Files) {
    foreach ($entry in $Files) {
        if ((Get-FileHash -LiteralPath (Join-Path $Directory $entry.file)).Hash -ne $entry.sha256) {
            throw "File mismatch: $($entry.file)"
        }
    }
}

function Assert-Installation {
    Assert-Files $target $payload
    if (-not (Test-Path -LiteralPath $uninstaller -PathType Leaf)) { throw 'Missing uninstaller.' }
    "MICA_INSTALLED_FILES_OK count=$($payload.Count)"
}

function Get-LibraryMap {
    foreach ($file in 'browser.json', 'history.json', 'search-queries.json') {
        [pscustomobject]@{ File = $file; Sha256 = (Get-FileHash -LiteralPath (Join-Path $profileDir $file)).Hash }
    }
}

function Invoke-ColdCheck([string]$Stage) {
    $checkArgs = @((Join-Path $project 'scripts/cold-start-verify.cjs'), "--exe=$installedExe", "--version=$($meta.version)",
        "--ci-stage=$Stage", "--installer-marker=$markerValue")
    if ($DisposableVm) { $checkArgs += '--disposable-vm' }
    & $node @checkArgs
    if ($LASTEXITCODE -ne 0) { throw "Installed cold-start check failed: $Stage" }
}

# The 0.8.2 regression must be observed before the first 0.8.3 start on the same profile.
if ($crossVersion) {
    Invoke-Setup $baseline 0 $upgrade.version $target
    Invoke-ColdCheck seed
    $oldFiles = @(Get-FileMap $target)
    $oldProfile = @(Get-LibraryMap)
    $handle = [IO.File]::Open((Join-Path $target 'resources/app.asar'), [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
    try {
        Invoke-Setup $setup 32 $upgrade.version $other
        if (Test-Path -LiteralPath (Join-Path $other 'Mica.exe')) { throw 'Changed destination on blocked cross-version upgrade.' }
        Assert-Files $target $oldFiles
        Assert-Files $profileDir $oldProfile
        'MICA_CROSS_VERSION_BLOCKED_OK exit=32 oldPayloadUnchanged=true profileUnchanged=true'
    } finally { $handle.Dispose() }
    # Omit /D so the new installer must find and reuse the registered custom path.
    Invoke-Setup $setup 0 $meta.version
    Assert-Installation
    Assert-Files $profileDir $oldProfile
    Invoke-ColdCheck verify
    # Mica can reserialize the JSON on exit. Compare the next install to that exact state.
    $beforeReinstall = @(Get-LibraryMap)
} else {
    Invoke-Setup $setup 0 $meta.version $target
    Assert-Installation
}

$uninstallerHash = (Get-FileHash -LiteralPath $uninstaller).Hash
foreach ($name in 'resources\app.asar', 'resources\default_app.asar', 'Mica.exe') {
    # Allow ordinary reads and writes, but do not share DELETE (required by Rename).
    $handle = [IO.File]::Open((Join-Path $target $name), [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
    try {
        Invoke-Setup $setup 32 $meta.version
        if ((Get-FileHash -LiteralPath $uninstaller).Hash -ne $uninstallerHash) { throw 'Changed uninstaller on blocked upgrade.' }
        Assert-Installation
        "MICA_UPGRADE_BLOCKED_OK file=$name exit=32"
    } finally { $handle.Dispose() }
}
# Prove the successful reinstall actually replaced an outdated runtime file.
[IO.File]::WriteAllText((Join-Path $target 'version'), 'outdated-ci-fixture')
Invoke-Setup $setup 0 $meta.version
Assert-Installation
if ($crossVersion) { Assert-Files $profileDir $beforeReinstall }
'MICA_UPGRADE_OK lockReleased=true payloadRestored=true profilePreserved=true'
