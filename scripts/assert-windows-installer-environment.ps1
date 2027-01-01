param([switch]$DisposableVm)
$ErrorActionPreference = 'Stop'
if (-not $IsWindows -or -not [Environment]::Is64BitProcess) { throw '64-bit PowerShell on Windows is required.' }
if ($DisposableVm) {
    # HypervisorPresent is also set on physical PCs running VBS. Match guest hardware instead.
    $system = Get-CimInstance -ClassName Win32_ComputerSystem
    $guest = "$($system.Manufacturer.Trim())/$($system.Model.Trim())"
    if ($guest -notin @('Microsoft Corporation/Virtual Machine', 'Oracle Corporation/VirtualBox',
            'innotek GmbH/VirtualBox', 'VMware, Inc./VMware Virtual Platform')) {
        throw 'Offline installer audit requires a supported, disposable Windows VM. Refusing to run on this host.'
    }
} elseif ($env:GITHUB_ACTIONS -ne 'true' -or $env:MICA_RUNNER_ENVIRONMENT -ne 'github-hosted' -or
    $env:RUNNER_OS -ne 'Windows' -or -not $env:RUNNER_TEMP) {
    throw 'The installer round trip requires a fresh GitHub-hosted Windows runner.'
}
if (-not $env:APPDATA -or $env:APPDATA -ne [Environment]::GetFolderPath('ApplicationData')) {
    throw 'The actual Windows profile must match APPDATA.'
}
