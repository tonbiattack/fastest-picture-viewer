# Tailscale 経由（インターネット越し）で端末の adb に接続する
#
# 使い方:
#   powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1 -Status
#
# 前提:
#   - デスクトップと端末が同じ Tailscale テールネットに入っている
#   - 端末側で Tailscale が Connected になっている（VPN の鍵アイコン）
#   - Tailscale の MagicDNS が有効（ホスト名で解決できる）
#   - 端末で `adb tcpip 5555` を実行してある（再起動のたびに再設定が必要）
#
# 接続の成否は `adb connect` の出力ではなく `adb get-state` で判定する。
# `adb connect` は already connected / failed to connect など出力が揺れるため。

param(
  [switch]$Status
)

$ErrorActionPreference = 'Stop'
$tailscale = 'C:\Program Files\Tailscale\tailscale.exe'
$adbPort = 5555

# Tailscale のホスト名（MagicDNS の先頭ラベル）を並べる
$DeviceNames = @(
  'oppo-reno13-a',
  'redmi-pad-se-8'
)

# tailscale status --json から、ホスト名 -> IP / オンライン状態の表を作る
function Get-TailscalePeers {
  if (-not (Test-Path $tailscale)) {
    throw "Tailscale が見つかりません: $tailscale"
  }
  $json = & $tailscale status --json | ConvertFrom-Json
  $peers = @{}
  foreach ($peer in $json.Peer.PSObject.Properties.Value) {
    $label = ($peer.DNSName -split '\.')[0]
    if (-not $label) { continue }
    $peers[$label] = @{
      IP     = $peer.TailscaleIPs[0]
      Online = [bool]$peer.Online
    }
  }
  return $peers
}

# 指定した接続先が使える状態かを返す
function Test-AdbTarget {
  param([string]$Target)
  $state = (& adb -s $Target get-state 2>&1) -join ''
  return ($state.Trim() -eq 'device')
}

$peers = Get-TailscalePeers

if ($Status) {
  $peers.GetEnumerator() | Sort-Object Name | ForEach-Object {
    '{0,-18} {1} online={2}' -f $_.Key, $_.Value.IP, $_.Value.Online
  }
  Write-Host ''
  & adb devices -l
  exit 0
}

$connected = 0
foreach ($name in $DeviceNames) {
  $peer = $peers[$name]
  if (-not $peer) {
    Write-Warning "$name がテールネットに見つかりません（端末側の Tailscale を確認）"
    continue
  }

  $target = "${name}:${adbPort}"
  & adb connect $target | Out-Null
  if (Test-AdbTarget -Target $target) {
    Write-Host ('{0,-18} {1}' -f $name, 'OK')
    $connected++
    continue
  }

  # MagicDNS で名前解決できない環境向けに、IP でも一度だけ試す
  $fallback = ('{0}:{1}' -f $peer.IP, $adbPort)
  & adb connect $fallback | Out-Null
  if (Test-AdbTarget -Target $fallback) {
    Write-Host ('{0,-18} {1} (IP)' -f $name, 'OK')
    $connected++
    continue
  }

  Write-Warning ('{0} に接続できません（ロック中・adb tcpip 未設定・Tailscale 切断のいずれか）' -f $name)
}

Write-Host ''
& adb devices -l
if ($connected -eq 0) {
  Write-Warning 'どの端末にも接続できませんでした。端末側の Tailscale と adb tcpip 5555 を確認してください。'
  exit 1
}
