# Tailscale 経由（インターネット越し）で端末の adb に接続する
#
# 使い方:
#   powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1 -Status
#
# 前提:
#   - デスクトップと端末が同じ Tailscale テールネットに入っている
#   - 端末側で Tailscale が Connected になっている（VPN の鍵アイコン）
#   - 端末で一度 `adb tcpip 5555` を実行してある（再起動すると解除されるので、
#     USB 接続で実行し直すか、端末の無線デバッグを有効にする）
#
# 端末はテールネット上のホスト名で探すので、IP が変わっても追従する。
# 別の端末を追加するときは下の $DeviceNames にホスト名を足す。

param(
  [switch]$Status
)

$ErrorActionPreference = 'Stop'
$tailscale = 'C:\Program Files\Tailscale\tailscale.exe'
$adbPort = 5555

# Tailscale 上のホスト名（`tailscale status` の 2 列目）
$DeviceNames = @(
  'oppo-reno13-a',
  'redmi-pad-se-8'
)

function Get-TailscalePeers {
  if (-not (Test-Path $tailscale)) {
    throw "Tailscale が見つかりません: $tailscale"
  }
  $lines = & $tailscale status 2>&1
  $peers = @{}
  foreach ($line in $lines) {
    # 例: 100.x.y.z  host-name  user@  android  active; direct 10.0.0.1:1234
    if ($line -match '^\s*(\d+\.\d+\.\d+\.\d+)\s+(\S+)\s') {
      $peers[$matches[2]] = $matches[1]
    }
  }
  return $peers
}

$peers = Get-TailscalePeers

if ($Status) {
  $peers.GetEnumerator() | Sort-Object Name | ForEach-Object {
    '{0,-18} {1}' -f $_.Key, $_.Value
  }
  Write-Host ''
  & adb devices -l
  exit 0
}

$connected = 0
foreach ($name in $DeviceNames) {
  $ip = $peers[$name]
  if (-not $ip) {
    Write-Warning "$name がテールネットに見つかりません（端末側の Tailscale が切れている可能性）"
    continue
  }
  $target = "${ip}:${adbPort}"
  $result = & adb connect $target 2>&1
  Write-Host ('{0,-18} {1} -> {2}' -f $name, $target, $result)
  if ($result -match 'connected') { $connected++ }
}

Write-Host ''
& adb devices -l
if ($connected -eq 0) {
  Write-Warning 'どの端末にも接続できませんでした。端末側の Tailscale と adb tcpip 5555 を確認してください。'
  exit 1
}
