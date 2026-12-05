---
title: 外出先から自宅のAndroid端末をadbで操作する（Tailscale + adb TCP + 小さなPowerShellスクリプト）
tags: Android, adb, Tailscale, PowerShell, 自動化
private: true
---

## はじめに

「毎日決まった時刻に実機で同じ操作を回したいが、出張や旅行で家を空ける」——そんなときに、自宅に置いたAndroid端末を外から操作できると便利です。

LAN内の `adb connect` はよく知られていますが、外出先からだと届きません。そこで **Tailscale（WireGuardベースのメッシュVPN）で端末を同じ仮想ネットワークに入れ、`adb` のTCPモードで接続**します。ポート開放もVPNサーバーの用意も不要で、端末がモバイル回線でも繋がります。

この記事では、Windows 11 + PowerShell 5.1 から Android 16 端末を操作するまでに実際にやった手順と、**調べても出てこなかったハマりどころ**をまとめます。

## 構成

```
[外出先のPC]                …（操作しない）
      │
      │ インターネット
      │
[自宅のWindows PC] ──Tailscale──┬── adb connect ──> [Android A] 100.x.y.z:5555
  (adbクライアント)              └── adb connect ──> [Android B] 100.x.y.z:5555
```

ポイントは、**操作する側（自宅PC）と操作される側（端末）が同じテールネットに入るだけ**という点です。自宅PCが起動していれば、外からは そのPC上のスクリプトを実行する形になります（リモートデスクトップでも、SSHでも、エージェント経由でも構いません）。

## 前提

- 自宅PC: Windows 11 / PowerShell 5.1
- 端末: Android 11 以上（手元は Android 16）
- 端末とPCで同じTailscaleアカウントにログインできること

## 手順1: 自宅PCにTailscaleを入れる

```powershell
winget install --id Tailscale.Tailscale
& 'C:\Program Files\Tailscale\tailscale.exe' up
```

ログイン後、`tailscale status` で自機とピアが見えればOKです。サービスとして常駐するので、再起動後もログイン状態は維持されます。

## 手順2: 端末にTailscaleを入れて接続する

Play Store から入れて、アプリで次の順に進めます。

1. `Get Started`
2. **VPN接続の許可**（OSの確認ダイアログ）
3. `Sign in with Google` → アカウント選択
4. `Connect`

デスクトップ側で `tailscale status` を叩くと、端末がピアとして現れます。

```powershell
& 'C:\Program Files\Tailscale\tailscale.exe' status
# 100.x.y.z  host-name  user@  android  active; direct ...
```

## 手順3: adbをTCPモードにする

USB接続した状態で、端末ごとに1回だけ実行します。

```powershell
adb devices           # シリアルを確認
adb -s <serial> tcpip 5555
```

`restarting in TCP mode port: 5555` と出れば成功です。以降はUSBを外しても、ネットワーク越しにadbが使えます。

## 手順4: テールネット経由で接続する

```powershell
adb connect <Tailscale IP>:5555
adb -s <Tailscale IP>:5555 shell echo ok
```

毎回IPを調べるのが面倒なので、**ホスト名からIPを引いて接続するスクリプト**を用意しました。IPが変わっても追従します。

```powershell
# connect-remote-adb.ps1
param([switch]$Status)

$ErrorActionPreference = 'Stop'
$tailscale = 'C:\Program Files\Tailscale\tailscale.exe'
$adbPort   = 5555
$DeviceNames = @('android-a', 'android-b')   # Tailscaleのホスト名

function Get-TailscalePeers {
  if (-not (Test-Path $tailscale)) { throw "Tailscale が見つかりません: $tailscale" }
  $peers = @{}
  foreach ($line in (& $tailscale status 2>&1)) {
    if ($line -match '^\s*(\d+\.\d+\.\d+\.\d+)\s+(\S+)\s') {
      $peers[$matches[2]] = $matches[1]
    }
  }
  return $peers
}

$peers = Get-TailscalePeers

if ($Status) {
  $peers.GetEnumerator() | Sort-Object Name | ForEach-Object { '{0,-18} {1}' -f $_.Key, $_.Value }
  & adb devices -l
  exit 0
}

foreach ($name in $DeviceNames) {
  $ip = $peers[$name]
  if (-not $ip) { Write-Warning "$name が見つかりません"; continue }
  $target = "${ip}:${adbPort}"
  $result = & adb connect $target 2>&1
  Write-Host ('{0,-18} {1} -> {2}' -f $name, $target, $result)
}

& adb devices -l
```

> **このスクリプトはUTF-8 BOM付きで保存してください。** 理由は後述します。

## ハマりどころ5選

ここが本記事の本題です。どれも「エラーメッセージで検索しても出てこない」ものでした。

### 1. 日本語コメント付きの .ps1 が構文エラーになる

```
At C:\path\connect.ps1:22 char:1
+ }
+ ~
Unexpected token '}' in expression or statement.
The string is missing the terminator: ".
```

原因はエンコーディングです。**PowerShell 5.1 は BOM 無し UTF-8 の .ps1 を cp932 として読みます。** 日本語コメントが入っていると文字化けして構文が壊れます。

対処はどちらか:

- **UTF-8 BOM付き**で保存する（推奨。日本語コメントを残せる）
- ファイル全体をASCIIのみにする

BOMを付けるには:

```powershell
$p = 'connect.ps1'
$text = [IO.File]::ReadAllText((Resolve-Path $p), [Text.Encoding]::UTF8)
[IO.File]::WriteAllText((Resolve-Path $p), $text, (New-Object Text.UTF8Encoding($true)))
```

PowerShell 7（pwsh）ならUTF-8が既定なので起きませんが、`powershell.exe`（5.1）との併用でハマります。

### 2. MIUI / HyperOS で `adb install` が拒否される

```
Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]
```

「ユーザーがキャンセルした」と出ますが、実際は**端末画面に一瞬だけ確認ダイアログが出て、adbはそれを待たずにタイムアウト**しているだけです。次の設定を全部入れても発生します。

| 設定 | 期待値 |
| --- | --- |
| `settings global adb_install_need_confirm` | `0` |
| `settings global verifier_verify_adb_installs` | `0` |
| `settings secure install_non_market_apps` | `1` |

確実な回避策は **Play Store から入れる**こと。手元ではこれで解決しました（`adb install` は最初から諦めてよいレベルです）。

### 3. 画面ロック中はタップが一切効かない

adbdは動いていて `adb shell` も通るのに、`input tap` が無反応——これは**キーガード（ロック画面）が表示されている**ためです。PINや指紋は当然ながら遠隔から入力できません。

状態確認はこれ:

```powershell
adb -s <ip>:5555 shell dumpsys window | Select-String 'isKeyguardShowing|mAwake'
adb -s <ip>:5555 shell dumpsys power  | Select-String 'mWakefulness'
```

```
isKeyguardShowing=false
mWakefulness=Awake
```

`true` なら何を送っても無駄なので、解除を待つのが正解です（自動解除の仕組みを作るとセキュリティが落ちます。私は作りませんでした）。

### 4. 端末を再起動すると `tcpip` が解除される

`adb tcpip 5555` は再起動で失われます。遠隔だけでは復旧できないので、**USBで一度実行し直す**か、Android 11以降の「無線デバッグ」を使います。旅行中に端末が再起動しないよう、電源設定も見直しておくと安心です。

### 5. 接続したのに `offline` のまま

`adb devices` に `offline` と出るときは、端末側のTailscaleが切れているか、VPNの許可が取り消されています。端末のTailscaleを開いて `Connected` になっているか確認します。それでも直らない場合は adb サーバーを再起動します。

```powershell
adb kill-server
adb start-server
adb connect <ip>:5555
```

## 運用のしかた

毎日の流れはこんな感じです。

```powershell
# 1. 接続
powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1

# 2. ロックされていないか確認（最重要）
adb -s <ip>:5555 shell dumpsys window | Select-String 'isKeyguardShowing'

# 3. アプリを前面に出して状態を見る
adb -s <ip>:5555 shell monkey -p <package> -c android.intent.category.LAUNCHER 1
adb -s <ip>:5555 shell screencap -p /sdcard/s.png
adb -s <ip>:5555 pull /sdcard/s.png .\now.png

# 4. 終了時
adb -s <ip>:5555 shell svc power stayon false
adb -s <ip>:5555 shell "rm -f /sdcard/s.png"
adb disconnect <ip>:5555
```

補足:

- 画面を消したくないときは `adb shell svc power stayon usb`（USB給電中のみ。終わったら `false` に戻す）
- スクリーンショットは**実機の解像度**で撮れます。表示プレビューは縮小されるので、プレビュー座標から実機座標を計算するときは「表示幅 ÷ 実機幅」を掛けます（例: 720→1080なら1.5倍）。私はこれを何度も間違えました
- 押す前に `uiautomator dump` で bounds を取るのが確実です

## セキュリティ上の注意

- `adb tcpip 5555` は**認証なしで待ち受け**ます。同一ネットワークの他端末から到達可能なので、公共Wi-Fiでは有効にしないでください。使い終わったら端末を再起動するか `adb usb` で戻します
- Tailscale側はテールネット内の端末しか到達できないとはいえ、**アカウントの乗っ取り＝全端末の操作権**です。2要素認証を有効にしておきましょう
- 画面ロックは解除しない運用にしました。利便性と引き換えに、遠隔からは何もできない時間帯がある前提で組み立てています
- 自宅PCがスリープすると止まります。電源設定を確認してください

## 限界と今後

- 端末再起動後の `tcpip` 自動復旧は未対応（USBが必要）。「無線デバッグ」を使えば改善できる可能性があります
- 画面ロックの自動解除は実装しない方針
- 自宅PCのスリープ無効化は要検討

## まとめ

- **Tailscale + `adb tcpip 5555` + `adb connect`** で、外出先から自宅のAndroidを操作できる
- 実運用でハマるのは adb そのものより、**PowerShellのエンコーディング・MIUIのinstall制限・キーガード**の3つ
- 接続用の小さなスクリプトを置くと、IPが変わってもホスト名で追従できて楽

同じように「実機を家に置いたまま外から回したい」人の役に立てば幸いです。
