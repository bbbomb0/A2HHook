param(
    [string]$SdkRoot,
    [string]$JavaHome = 'D:\Program Files\Java\jdk-21',
    [string]$GradleHome,
    [string]$SigningProperties,
    [switch]$Offline = $true
)
$ErrorActionPreference = 'Stop'

$ToolsRoot = $null
$Ancestor = $PSScriptRoot
while ($Ancestor) {
    $Candidate = Join-Path $Ancestor '.tools'
    if (Test-Path -LiteralPath (Join-Path $Candidate 'android-sdk') -PathType Container) {
        $ToolsRoot = $Candidate
        break
    }
    $Parent = Split-Path -Parent $Ancestor
    if ($Parent -eq $Ancestor) { break }
    $Ancestor = $Parent
}

if (-not $SdkRoot -and $ToolsRoot) { $SdkRoot = Join-Path $ToolsRoot 'android-sdk' }
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SigningProperties -and $ToolsRoot) { $SigningProperties = Join-Path $ToolsRoot 'a2h-signing\signing.properties' }
foreach ($Required in @($SdkRoot, $JavaHome, $SigningProperties)) {
    if (-not $Required -or -not (Test-Path -LiteralPath $Required)) {
        throw "Required toolchain path unavailable: $Required"
    }
}

if (-not $GradleHome) {
    $Cache = Join-Path $env:USERPROFILE '.gradle\wrapper\dists\gradle-9.7.1-bin'
    if (Test-Path -LiteralPath $Cache) {
        $Installed = Get-ChildItem -LiteralPath $Cache -Recurse -Filter gradle.bat |
            Where-Object FullName -Match '[\\/]gradle-9\.7\.1[\\/]bin[\\/]gradle\.bat$' |
            Select-Object -First 1
        if ($Installed) { $GradleHome = Split-Path -Parent (Split-Path -Parent $Installed.FullName) }
    }
}
$Gradle = if ($GradleHome) { Join-Path $GradleHome 'bin\gradle.bat' } else { Join-Path $PSScriptRoot 'gradlew.bat' }
if (-not (Test-Path -LiteralPath $Gradle -PathType Leaf)) { throw 'Gradle 9.7.1 is unavailable' }

$env:JAVA_HOME = (Resolve-Path -LiteralPath $JavaHome).Path
$env:ANDROID_HOME = (Resolve-Path -LiteralPath $SdkRoot).Path
$SdkProperty = $env:ANDROID_HOME.Replace('\', '/').Replace(':', '\:')
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'local.properties'), "sdk.dir=$SdkProperty`n", [Text.UTF8Encoding]::new($false))

$GradleArgs = @('-p', $PSScriptRoot, ':app:testDebugUnitTest', ':app:assembleRelease', '--console=plain')
if ($Offline) { $GradleArgs += '--offline' }
& $Gradle @GradleArgs
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed ($LASTEXITCODE)" }

$BuildTools = Join-Path $SdkRoot 'build-tools\36.0.0'
$ApkSigner = Join-Path $BuildTools 'apksigner.bat'
$Unsigned = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
$StageDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'build\stage\companion'
New-Item -ItemType Directory -Force -Path $StageDir | Out-Null
$Signed = Join-Path $StageDir 'a2h_companion.apk'
$IdentityFile = Join-Path $StageDir 'apk-identity'

$Signing = @{}
foreach ($Line in Get-Content -LiteralPath $SigningProperties -Encoding UTF8) {
    if ($Line -match '^([^#=]+)=(.*)$') { $Signing[$Matches[1].Trim()] = $Matches[2].Trim() }
}
$StoreFile = $Signing.storeFile
if (-not [IO.Path]::IsPathRooted($StoreFile)) {
    $StoreFile = Join-Path (Split-Path -Parent $SigningProperties) $StoreFile
}

$env:A2H_STORE_PASSWORD = $Signing.storePassword
$env:A2H_KEY_PASSWORD = $Signing.keyPassword
try {
    & $ApkSigner sign --ks $StoreFile --ks-key-alias $Signing.keyAlias `
        --ks-pass env:A2H_STORE_PASSWORD --key-pass env:A2H_KEY_PASSWORD `
        --out $Signed $Unsigned
    if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed ($LASTEXITCODE)" }
} finally {
    Remove-Item Env:A2H_STORE_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:A2H_KEY_PASSWORD -ErrorAction SilentlyContinue
    $Signing.Clear()
}

$ExpectedCert = 'a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db'
$VerifyOut = & $ApkSigner verify --verbose --print-certs $Signed
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed ($LASTEXITCODE)" }
if (-not (($VerifyOut -join "`n").ToLowerInvariant().Contains("certificate sha-256 digest: $ExpectedCert"))) {
    throw 'Signed certificate SHA-256 mismatch!'
}

$ApkSha = (Get-FileHash -LiteralPath $Signed -Algorithm SHA256).Hash.ToLowerInvariant()
$IdentityText = "A2H_APK_IDENTITY 1`n2000`n$ExpectedCert`n$ApkSha`n"
[IO.File]::WriteAllText($IdentityFile, $IdentityText, [Text.UTF8Encoding]::new($false))

Write-Output "APK=$Signed"
Write-Output "SIZE=$((Get-Item -LiteralPath $Signed).Length)"
Write-Output "SHA256=$ApkSha"
Write-Output "IDENTITY=$IdentityFile"
