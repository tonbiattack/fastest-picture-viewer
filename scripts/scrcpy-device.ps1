# 端末の画面を scrcpy で開く（Tailscale 越しでも使える）
#
# 使い方:
#   powershell -File scripts\scrcpy-device.ps1                     既定の端末（Reno7 A）を開く
#   powershell -File scripts\scrcpy-device.ps1 -Device 100.125.7.3  Tailscale IP を指定
#   powershell -File scripts\scrcpy-device.ps1 -List               接続中の端末を一覧
#   powershell -File scripts\scrcpy-device.ps1 -NoAudio -ScreenOff 音を出さず端末の画面を消す
#
# 前提: scrcpy（winget install --exact --id Genymobile.scrcpy）と adb。
#       端末側で USB デバッグが有効で、`adb tcpip 5555` が実行済みであること。
param(
    [string]$Device = 'oppo-reno7-a-tonnbi',
    [int]$Port = 5555,
    [switch]$List,
    [switch]$NoAudio,
    [switch]$ScreenOff
)

$ErrorActionPreference = 'Continue'

# winget で入れた scrcpy は新しいシェルでないと PATH に載らないため、実体を探す
function Resolve-Scrcpy {
    $cmd = Get-Command scrcpy -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $base = Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Packages'
    if (-not (Test-Path $base)) { return $null }
    $hit = Get-ChildItem $base -Filter 'scrcpy.exe' -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match 'Genymobile\.scrcpy' } |
        Select-Object -First 1
    if ($hit) { return $hit.FullName }
    return $null
}

$scrcpy = Resolve-Scrcpy
if (-not $scrcpy) {
    Write-Error 'scrcpy が見つかりません。 winget install --exact --id Genymobile.scrcpy を実行してください。'
    exit 1
}

if ($List) {
    & adb devices -l
    exit 0
}

# USB でつながっている実機はシリアルをそのまま使う。それ以外はホスト名:ポート。
$target = $Device
if ($Device -notmatch ':') { $target = "${Device}:${Port}" }

$attached = & adb devices 2>$null | Select-String -Pattern '^\S+\s+device' | ForEach-Object { ($_ -split '\s+')[0] }
if ($attached -contains $Device) { $target = $Device }

if ($target -match ':') {
    $null = & adb connect $target 2>&1
}

$ready = $false
for ($i = 0; $i -lt 10; $i++) {
    $state = (& adb -s $target get-state 2>$null | Out-String).Trim()
    if ($state -eq 'device') { $ready = $true; break }
    Start-Sleep -Milliseconds 500
}

if (-not $ready) {
    Write-Error "$target に接続できません。adb devices と Tailscale の状態を確認してください。"
    exit 1
}

$scrcpyArgs = @(
    '--serial', $target,
    '--max-size', '1600',
    '--max-fps', '30',
    '--stay-awake',
    '--window-title', "scrcpy - $Device"
)
if ($NoAudio) { $scrcpyArgs += '--no-audio' }
if ($ScreenOff) { $scrcpyArgs += '--turn-screen-off' }

& $scrcpy @scrcpyArgs