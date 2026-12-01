<#
.SYNOPSIS
    性能計測用の APK を作る（リリース最適化 + 計測ログ有効 + debug 署名）。

.DESCRIPTION
    Issue #112 の性能比較で使う。実利用中のアプリと同じ R8 最適化を掛けたうえで、
    StartupTrace の計測ログを有効にした APK を作り、実機へ入れられるように debug 鍵で
    署名する。パッケージ ID は -Suffix で分けるので、実利用中のアプリは上書きしない。

    リリース署名が無い環境でも計測できることがこのスクリプトの目的。
    （リリース署名付きの APK は scripts\build-aab.ps1 と CI が作る）

.PARAMETER Suffix
    パッケージ ID の接尾辞。既定は .bench。

.PARAMETER DisabledFeatures
    無効化する機能をカンマ区切りで指定する（例: validation,mediaObserver）。
    指定できる名前は perf/PerfFlags.kt を参照。省略すると全機能有効。

.PARAMETER Output
    出力先の APK パス。省略すると captures\perf\bench-<接尾辞>.apk に置く。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\build-bench-apk.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\build-bench-apk.ps1 -Suffix .bench_novalid -DisabledFeatures validation
#>
param(
    [string]$Suffix = '.bench',
    [string]$DisabledFeatures = '',
    [string]$Output
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot

function Write-Step {
    param([string]$Message)
    Write-Host ''
    Write-Host ("=== {0} ===" -f $Message) -ForegroundColor Cyan
}

function Resolve-BuildTools {
    # 最新の build-tools を使う（zipalign / apksigner が必要）
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $buildTools = Join-Path $sdk 'build-tools'
    if (-not (Test-Path $buildTools)) {
        throw ("build-tools が見つかりません: {0}" -f $buildTools)
    }
    $latest = Get-ChildItem -Path $buildTools -Directory |
        Sort-Object { [version]($_.Name -replace '[^0-9.]', '') } -Descending |
        Select-Object -First 1
    return $latest.FullName
}

$gradlew = Join-Path $projectRoot 'gradlew.bat'
$unsigned = Join-Path $projectRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
if (-not $Output) {
    $Output = Join-Path $projectRoot ('captures\perf\bench{0}.apk' -f $Suffix.Replace('.', '-'))
}
$aligned = [System.IO.Path]::ChangeExtension($Output, '.aligned.apk')

Write-Step 'APK をビルドする'
$gradleArgs = @(
    ':app:assembleRelease',
    "-Pfpv.applicationIdSuffix=$Suffix",
    '-Pfpv.perfTrace=true'
)
if ($DisabledFeatures) {
    $gradleArgs += "-Pfpv.disable=$DisabledFeatures"
}
Push-Location $projectRoot
try {
    & $gradlew @gradleArgs --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Gradle のビルドに失敗しました' }
} finally {
    Pop-Location
}
if (-not (Test-Path $unsigned)) { throw ("APK がありません: {0}" -f $unsigned) }

Write-Step 'zipalign と debug 署名'
$buildToolsDir = Resolve-BuildTools
$zipalign = Join-Path $buildToolsDir 'zipalign.exe'
$apksigner = Join-Path $buildToolsDir 'apksigner.bat'
$debugKeystore = Join-Path $env:USERPROFILE '.android\debug.keystore'
if (-not (Test-Path $debugKeystore)) { throw ("debug 鍵がありません: {0}" -f $debugKeystore) }

$outputDir = Split-Path -Parent $Output
if (-not (Test-Path $outputDir)) { New-Item -ItemType Directory -Force -Path $outputDir | Out-Null }

& $zipalign -p -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign に失敗しました' }
& $apksigner sign --ks $debugKeystore --ks-pass pass:android --key-pass pass:android --out $Output $aligned
if ($LASTEXITCODE -ne 0) { throw 'apksigner に失敗しました' }
Remove-Item $aligned -ErrorAction SilentlyContinue

Write-Step '確認'
$certInfo = & $apksigner verify --print-certs $Output
$certInfo | Select-Object -First 2
$size = (Get-Item $Output).Length
Write-Host ("パッケージ接尾辞: {0}" -f $Suffix)
Write-Host ("無効化した機能: {0}" -f $(if ($DisabledFeatures) { $DisabledFeatures } else { 'なし（すべて有効）' }))
Write-Host ("出力: {0} ({1:N0} bytes)" -f $Output, $size)
Write-Host ''
Write-Host '実機への入れ方:' -ForegroundColor Green
Write-Host ("  adb install -r `"{0}`"" -f $Output)
