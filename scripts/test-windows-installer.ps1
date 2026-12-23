# Only run on a fresh, disposable GitHub-hosted runner. The real NSIS installer
# uses the same product ID and uninstall registry keys as a normal Mica build.
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:MICA_RUNNER_ENVIRONMENT -ne 'github-hosted' -or
    $env:RUNNER_OS -ne 'Windows' -or -not $env:RUNNER_TEMP) {
    throw 'The installer round trip requires a fresh GitHub-hosted Windows runner.'
}
$project = Split-Path $PSScriptRoot -Parent
$meta = Get-Content -LiteralPath (Join-Path $project 'release/windows-build.json') -Raw | ConvertFrom-Json
$setup = Join-Path $project $meta.installer
$runtime = Join-Path $project "$($meta.output)/win-unpacked"
if ($meta.output -ne $env:MICA_WINDOWS_DIRECTORY -or $meta.platform -ne 'windows-x64' -or
    (Get-FileHash -LiteralPath $setup).Hash -ne $meta.sha256) { throw 'Wrong installer artifact.' }

$id = 'fdace732-5c1d-5f0f-9489-892c372f067c'
$key = "Software\$id"
$uninstall = "Software\Microsoft\Windows\CurrentVersion\Uninstall\$id"
foreach ($hive in 'HKCU:', 'HKLM:') {
    if ((Test-Path -LiteralPath "$hive\$key") -or (Test-Path -LiteralPath "$hive\$uninstall")) {
        throw 'Mica installation already exists; refusing to touch it.'
    }
}
$root = Join-Path $env:RUNNER_TEMP ('Mica installer ' + [Guid]::NewGuid().ToString('N'))
$target = Join-Path $root 'Mica'
$other = Join-Path $root 'Different folder\Mica'
$profileDir = Join-Path $env:APPDATA 'Mica'
if ((Test-Path -LiteralPath $root) -or (Test-Path -LiteralPath $profileDir)) { throw 'Test paths are not clean.' }
$null = New-Item -ItemType Directory -Path $root, $profileDir
$marker = Join-Path $profileDir 'mica-ci-preserve.txt'
[IO.File]::WriteAllText($marker, [Guid]::NewGuid().ToString())
$markerHash = (Get-FileHash -LiteralPath $marker).Hash

function Invoke-Setup([string]$destination, [int]$expected) {
    # NSIS requires an unquoted /D as the last parameter, even for paths with spaces.
    $proc = Start-Process -FilePath $setup -ArgumentList "/S /currentuser /D=$destination" -Wait -PassThru
    if ($proc.ExitCode -ne $expected) { throw "Setup exit $($proc.ExitCode), expected $expected" }
    $location = Get-ItemPropertyValue -LiteralPath "HKCU:\$key" -Name InstallLocation
    $version = Get-ItemPropertyValue -LiteralPath "HKCU:\$uninstall" -Name DisplayVersion
    if ($location -ne $target -or $version -ne $meta.version) { throw 'Wrong Mica installation or version.' }
    if ((Get-FileHash -LiteralPath $marker).Hash -ne $markerHash) { throw 'Profile marker changed.' }
}

function Assert-Installation {
    $files = [IO.Directory]::GetFiles($runtime, '*', [IO.SearchOption]::AllDirectories)
    foreach ($file in $files) {
        $relative = [IO.Path]::GetRelativePath($runtime, $file)
        $installed = Join-Path $target $relative
        if ((Get-FileHash -LiteralPath $file).Hash -ne (Get-FileHash -LiteralPath $installed).Hash) {
            throw "Installation file mismatch: $relative"
        }
    }
    if (-not (Test-Path -LiteralPath (Join-Path $target 'Uninstall Mica.exe'))) { throw 'Missing uninstaller.' }
    "MICA_INSTALLED_FILES_OK count=$($files.Length)"
}

Invoke-Setup $target 0
Assert-Installation
$baseline = (Get-FileHash -LiteralPath (Join-Path $target 'Uninstall Mica.exe')).Hash
foreach ($name in 'resources\app.asar', 'resources\default_app.asar', 'Mica.exe') {
    # Allow ordinary reads and writes, but do not share DELETE (required by Rename).
    $file = Join-Path $target $name
    $handle = [IO.File]::Open($file, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
    try {
        Invoke-Setup $target 32
        if ($name -eq 'resources\app.asar') {
            Invoke-Setup $other 32
            if (Test-Path -LiteralPath (Join-Path $other 'Mica.exe')) { throw 'Changed destination on blocked upgrade.' }
        }
        if ((Get-FileHash -LiteralPath (Join-Path $target 'Uninstall Mica.exe')).Hash -ne $baseline) {
            throw 'Changed old uninstaller on blocked upgrade.'
        }
        Assert-Installation
        "MICA_UPGRADE_BLOCKED_OK file=$name exit=32"
    } finally { $handle.Dispose() }
}
# Prove the second successful install actually replaced an outdated runtime file.
[IO.File]::WriteAllText((Join-Path $target 'version'), 'outdated-ci-fixture')
Invoke-Setup $target 0
Assert-Installation
'MICA_UPGRADE_OK lockReleased=true payloadRestored=true profilePreserved=true'
