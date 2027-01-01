param(
    [switch]$Initialize,
    [switch]$Build,
    [switch]$FeatureTest,
    [switch]$InstrumentationOnly,
    [switch]$WithInstrumentation,
    [string]$DeviceSerial = 'HA1XXATJ',
    [string]$SigningDirectory = (Join-Path ([Environment]::GetFolderPath('UserProfile')) '.mica-signing\mica-release')
)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
if (-not $Initialize -and -not $Build) { throw 'Choose -Initialize or -Build. No signing material is printed.' }
if ($Initialize -and $Build) { throw 'Initialize and build are separate explicit operations.' }
if ($FeatureTest -and -not $Build) { throw '-FeatureTest requires -Build.' }
if ($InstrumentationOnly -and (-not $Build -or $FeatureTest)) { throw '-InstrumentationOnly requires -Build and cannot install or run -FeatureTest.' }
if ($FeatureTest -and $DeviceSerial -notmatch '^[A-Za-z0-9._:-]+$') { throw 'Unexpected device serial.' }
$projectPrefix = [IO.Path]::GetFullPath($project).TrimEnd('\','/') + [IO.Path]::DirectorySeparatorChar
$signingPath = [IO.Path]::GetFullPath($SigningDirectory)
if ($signingPath.StartsWith($projectPrefix,[StringComparison]::OrdinalIgnoreCase)) { throw 'Private signing material must be stored outside the repository.' }
if (-not (Test-Path -LiteralPath (Split-Path -Parent $signingPath))) { throw 'The parent of the signing directory must already exist.' }
$store = Join-Path $signingPath 'mica-release.p12'
$credentialPath = Join-Path $signingPath 'store-password.dpapi.clixml'
$metadataPath = Join-Path $signingPath 'identity.json'
$certificatePath = Join-Path $signingPath 'mica-release-certificate.der'
$keytool = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\keytool.exe' } else { (Get-Command keytool.exe).Source }
if (-not (Test-Path -LiteralPath $keytool)) { throw 'JDK keytool is required.' }
$names = @('MICA_KEYSTORE_PATH','MICA_KEYSTORE_PASSWORD','MICA_KEY_ALIAS','MICA_KEY_PASSWORD','MICA_ANDROID_TEST_BUILD_TYPE')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name,'Process') }
try {
    if ($Initialize) {
        if (Test-Path -LiteralPath $signingPath) { throw 'Signing directory already exists. It will not be replaced or regenerated.' }
        $null = New-Item -ItemType Directory -Path $signingPath
        $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User
        $acl = New-Object Security.AccessControl.DirectorySecurity
        $acl.SetAccessRuleProtection($true,$false)
        $acl.SetOwner($sid)
        $rule = New-Object Security.AccessControl.FileSystemAccessRule($sid,'FullControl','ContainerInherit,ObjectInherit','None','Allow')
        $acl.AddAccessRule($rule)
        Set-Acl -LiteralPath $signingPath -AclObject $acl
        $bytes = New-Object byte[] 32
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $random.GetBytes($bytes) } finally { $random.Dispose() }
        $password = [Convert]::ToBase64String($bytes)
        [Array]::Clear($bytes,0,$bytes.Length)
        $secure = ConvertTo-SecureString -String $password -AsPlainText -Force
        $credential = New-Object Management.Automation.PSCredential('mica-release',$secure)
        $credential | Export-Clixml -LiteralPath $credentialPath -Encoding utf8
        $env:MICA_KEYSTORE_PASSWORD = $password
        $env:MICA_KEY_PASSWORD = $password
        & $keytool -genkeypair -noprompt -storetype PKCS12 -keystore $store -alias 'mica-release' -keyalg RSA -keysize 3072 -sigalg SHA256withRSA -validity 10000 -dname 'CN=Mica Android Release, OU=smcloudcat, O=Mica' -storepass:env MICA_KEYSTORE_PASSWORD -keypass:env MICA_KEY_PASSWORD
        if ($LASTEXITCODE -ne 0) { throw 'Key generation failed. Inspect the directory manually; this script never overwrites an existing identity.' }
        & $keytool -exportcert -keystore $store -storetype PKCS12 -alias 'mica-release' -storepass:env MICA_KEYSTORE_PASSWORD -file $certificatePath
        if ($LASTEXITCODE -ne 0) { throw 'Public certificate export failed.' }
        $fingerprint = (Get-FileHash -LiteralPath $certificatePath -Algorithm SHA256).Hash.ToLowerInvariant()
        $identity = [ordered]@{ keyAlias='mica-release'; storeType='PKCS12'; certificateSha256=$fingerprint; createdAt=[DateTimeOffset]::Now.ToString('o'); passwordProtection='Windows DPAPI CurrentUser'; warning='Keep the keystore and password recoverable. DPAPI credentials are tied to this Windows account and machine. No private material belongs in the app bundle or Git.' }
        $identity | ConvertTo-Json | Set-Content -LiteralPath $metadataPath -Encoding utf8
        [PSCustomObject]@{ Initialized=$true; SigningDirectory=$signingPath; PublicCertificateSha256=$fingerprint; PasswordPrinted=$false } | ConvertTo-Json -Compress
    } else {
        foreach ($file in @($store,$credentialPath,$metadataPath,$certificatePath)) { if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw 'Signing identity is incomplete; refusing to create a replacement.' } }
        & node (Join-Path $project 'scripts\verify-release.cjs')
        if ($LASTEXITCODE -ne 0) { throw 'Paired application version check failed.' }
        if (-not $InstrumentationOnly) {
            # Build the UI before loading signing credentials. Gradle only packages the synced copy.
            & npm.cmd --prefix $project run build
            if ($LASTEXITCODE -ne 0) { throw 'Shared UI build failed.' }
            & node (Join-Path $project 'scripts\sync-android.cjs')
            if ($LASTEXITCODE -ne 0) { throw 'Android UI sync failed.' }
        }
        $identity = Get-Content -LiteralPath $metadataPath -Raw -Encoding utf8 | ConvertFrom-Json
        $credential = Import-Clixml -LiteralPath $credentialPath
        if (-not ($credential -is [Management.Automation.PSCredential])) { throw 'The local signing credential has an unexpected format.' }
        $actual = (Get-FileHash -LiteralPath $certificatePath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -ne $identity.certificateSha256) { throw 'The public certificate does not match the saved identity.' }
        $env:MICA_KEYSTORE_PATH = $store
        $env:MICA_KEYSTORE_PASSWORD = $credential.GetNetworkCredential().Password
        $env:MICA_KEY_PASSWORD = $env:MICA_KEYSTORE_PASSWORD
        $env:MICA_KEY_ALIAS = $identity.keyAlias
        if ($InstrumentationOnly) {
            $env:MICA_ANDROID_TEST_BUILD_TYPE = 'release'
            & node (Join-Path $project 'scripts\android-build.cjs') assembleReleaseAndroidTest --offline
            if ($LASTEXITCODE -ne 0) { throw 'Release test APK build failed.' }
            [PSCustomObject]@{ TestApkBuilt=$true; TargetApkInstalled=$false; PrivateMaterialIncluded=$false } | ConvertTo-Json -Compress
            return
        }
        $tasks = @('testReleaseUnitTest','assembleRelease','--offline')
        if ($FeatureTest -or $WithInstrumentation) {
            $env:MICA_ANDROID_TEST_BUILD_TYPE = 'release'
            $tasks = @('testReleaseUnitTest','assembleRelease','assembleReleaseAndroidTest','--offline')
        }
        & node (Join-Path $project 'scripts\android-build.cjs') @tasks
        if ($LASTEXITCODE -ne 0) { throw 'Signed release build failed.' }
        $apk = Join-Path $project 'android\app\build\outputs\apk\release\app-release.apk'
        & node (Join-Path $project 'scripts\verify-android.cjs') $apk
        if ($LASTEXITCODE -ne 0) { throw 'Release signature and package verification failed.' }
        if ($FeatureTest) {
            $testApk = Join-Path $project 'android\app\build\outputs\apk\androidTest\release\app-release-androidTest.apk'
            if (-not (Test-Path -LiteralPath $testApk)) { throw 'Signed release test APK missing.' }
            & adb -s $DeviceSerial install -r $apk
            if ($LASTEXITCODE -ne 0) { throw 'Release APK installation failed.' }
            & adb -s $DeviceSerial install -r $testApk
            if ($LASTEXITCODE -ne 0) { throw 'Release test APK installation failed.' }
            & adb -s $DeviceSerial shell input keyevent KEYCODE_WAKEUP
            $result = & adb -s $DeviceSerial shell am instrument -w -e featureTest true cn.czzu.mica.test/cn.czzu.mica.MicaInstrumentation
            $code = $LASTEXITCODE
            $result
            if ($code -ne 0 -or -not ($result -match 'MICA_DEVICE_FEATURES_OK') -or ($result -match 'MICA_DEVICE_FEATURES_FAILED')) { throw 'Release feature instrumentation did not pass.' }
        }
        [PSCustomObject]@{ Built=$true; Package='cn.czzu.mica'; Apk=$apk; CertificateSha256=$actual; PrivateMaterialIncluded=$false } | ConvertTo-Json -Compress
    }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name,$previous[$name],'Process') }
    $password = $null
    $secure = $null
    $credential = $null
}
