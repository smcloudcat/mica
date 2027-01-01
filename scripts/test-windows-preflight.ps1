param([string]$Compiler = '')
$ErrorActionPreference = 'Stop'
if ([Environment]::OSVersion.Platform -ne 'Win32NT') { throw 'Windows is required.' }
$project = Split-Path $PSScriptRoot -Parent
if (-not $Compiler) { $Compiler = Join-Path $project 'build/nsis/windows/makensis.exe' }
$Compiler = (Resolve-Path -LiteralPath $Compiler).Path
$temp = (Get-Item -LiteralPath ([IO.Path]::GetTempPath())).FullName.TrimEnd([IO.Path]::DirectorySeparatorChar)
$root = Join-Path $temp ('Mica preflight ' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $root
try {
    $probe = Join-Path $root 'check.exe'
    & $Compiler /V2 "/DPREFLIGHT_EXE=$probe" "/DMICA_INSTALLER_INCLUDE=$(Join-Path $project 'build/installer.nsh')" `
        (Join-Path $project 'tests/fixtures/windows-installer-preflight.nsi')
    if ($LASTEXITCODE -ne 0) { throw 'NSIS fixture compilation failed.' }

    function Assert-Probe([string]$Directory, [int]$Expected) {
        $process = Start-Process -FilePath $probe -ArgumentList "/fixture=`"$Directory`"" -WindowStyle Hidden -Wait -PassThru
        if ($process.ExitCode -ne $Expected) { throw "Preflight returned $($process.ExitCode), expected $Expected" }
    }

    $target = Join-Path $root 'Fixture only'
    Assert-Probe $target 0
    $null = New-Item -ItemType Directory -Path (Join-Path $target 'resources/mihomo') -Force
    Assert-Probe $target 0
    $names = 'Mica.exe', 'resources/app.asar', 'resources/default_app.asar', 'resources/mihomo/mihomo.exe',
        'resources.pak', 'icudtl.dat', 'ffmpeg.dll'
    foreach ($name in $names) { [IO.File]::WriteAllText((Join-Path $target $name), 'preflight fixture') }
    $before = Get-FileHash -LiteralPath ($names | ForEach-Object { Join-Path $target $_ })
    Assert-Probe $target 0
    foreach ($file in $before) {
        $handle = [IO.File]::Open($file.Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
        try { Assert-Probe $target 32 } finally { $handle.Dispose() }
        Assert-Probe $target 0
        if ((Get-FileHash -LiteralPath $file.Path).Hash -ne $file.Hash) { throw 'Preflight changed a fixture file.' }
    }
    $shareAll = [IO.FileShare]::ReadWrite -bor [IO.FileShare]::Delete
    $handle = [IO.File]::Open((Join-Path $target 'resources/app.asar'), [IO.FileMode]::Open, [IO.FileAccess]::Read, $shareAll)
    try { Assert-Probe $target 0 } finally { $handle.Dispose() }
    "MICA_NSIS_PREFLIGHT_OK missing=2 blocked=$($names.Length) released=$($names.Length) shareDelete=allowed"
} finally {
    $resolved = (Resolve-Path -LiteralPath $root).Path
    if ((Split-Path $resolved -Parent) -ne $temp -or $resolved -ne $root -or
        (Split-Path $resolved -Leaf) -notmatch '^Mica preflight [a-f0-9]{32}$' -or
        ((Get-Item -LiteralPath $resolved).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Unexpected fixture path; cleanup refused.'
    }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
