# Tailscale 経由（インターネット越し）で端末の adb に接続する
#
# 使い方:
#   powershell -File scripts\connect-remote-adb.ps1
#   powershell -File scripts\connect-remote-adb.ps1 -Status
#   powershell -File scripts\connect-remote-adb.ps1 -Disconnect
#
# 前提:
#   - デスクトップと端末が同じ Tailscale テールネットに入っている
#   - 端末側で Tailscale が Connected になっている（VPN の鍵アイコン）
#   - Tailscale の MagicDNS が有効（ホスト名で解決できる）
#   - 端末で `adb tcpip 5555` を実行してある（再起動のたびに再設定が必要）
#
# 接続の成否は `adb connect` の出力ではなく `adb get-state` で判定する。
# `adb connect` は失敗時にも "not connected" のように connected を含む文字列を返すため。

param(
  [switch]$Status,
  [switch]$Disconnect,
  [int]$Port = 5555,
  [string]$Devices
)

# adb はエラーを標準エラーに出す。Stop のままだと1台の失敗で処理全体が止まる
$ErrorActionPreference = 'Continue'

# 接続先の Tailscale ホスト名（MagicDNS の先頭ラベル）
#
# 端末名は環境ごとに違うため、リポジトリには実名を書かない。
# 次のいずれかで指定する（上から優先）。
#   1. -Devices 'device-a,device-b'（カンマ区切りの 1 引数。-File からも渡せる）
#   2. 環境変数 REMOTE_ADB_DEVICES='device-a,device-b'（ユーザー環境変数に入れておくと楽）
#   3. 何も指定しなければ下の例（そのままでは繋がらない）
$DeviceNames = if ($Devices) {
  $Devices -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ }
} elseif ($env:REMOTE_ADB_DEVICES) {
  $env:REMOTE_ADB_DEVICES -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ }
} else {
  @('android-a', 'android-b')
}

# tailscale コマンド（PATH に無い環境向けに既定の場所も見る）
$tailscale = 'C:\Program Files\Tailscale\tailscale.exe'
if (-not (Test-Path $tailscale)) { $tailscale = 'tailscale' }

# 指定した接続先が使える状態かを返す
function Test-AdbTarget {
  param([string]$Target)
  $state = (& adb -s $Target get-state 2>$null | Out-String).Trim()
  return ($state -eq 'device')
}

if ($Status) {
  & $tailscale status
  Write-Host ''
  & adb devices -l
  exit 0
}

$ok = 0
foreach ($name in $DeviceNames) {
  $target = "${name}:${Port}"

  if ($Disconnect) {
    & adb disconnect $target | Out-Null
    Write-Host ('{0,-18} 切断' -f $name)
    continue
  }

  # すでに接続済みならつなぎ直さない
  if (Test-AdbTarget -Target $target) {
    Write-Host ('{0,-18} 接続済み' -f $name)
    $ok++
    continue
  }

  $null = & adb connect $target 2>&1
  if (Test-AdbTarget -Target $target) {
    Write-Host ('{0,-18} 接続' -f $name)
    $ok++
    continue
  }

  Write-Warning ('{0} に接続できません（MagicDNS・adb tcpip 5555・画面ロックを確認）' -f $name)
}

Write-Host ''
& adb devices -l
if (-not $Disconnect -and $ok -eq 0) {
  Write-Warning 'どの端末にも接続できませんでした。端末側の Tailscale と adb tcpip 5555 を確認してください。'
  exit 1
}
