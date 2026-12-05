# 遠隔からの実機操作（Tailscale + adb）

自宅のデスクトップ PC から、インターネット越しに実機（OPPO Reno13 A / Redmi Pad SE 8）を操作するための手順です。
旅行中にデイリータスクを回す、といった用途を想定しています。

## 仕組み

同じ Tailscale テールネットに入れた端末へ `adb connect <Tailscale IP>:5555` するだけです。
USB は不要で、端末が別の Wi-Fi（モバイル回線でも可）にいても接続できます。

## 準備（初回のみ）

1. デスクトップと端末に Tailscale を入れ、同じアカウントでログインする
   - デスクトップ: `winget install --id Tailscale.Tailscale`
   - 端末: Play Store から Tailscale を入れ、VPN 接続を許可して Connect
2. 端末で adb の TCP モードを有効にする（USB 接続した状態で実行）

   ```powershell
   adb -s <serial> tcpip 5555
   ```

3. テールネット上のホスト名を確認する

   ```powershell
   & 'C:\Program Files\Tailscale\tailscale.exe' status
   ```

## 日常の使い方

```powershell
powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1
```

- 既定では `scripts/connect-remote-adb.ps1` の `$DeviceNames` に書いた端末へ順に `adb connect` します
- 接続後は通常どおり `adb -s 100.x.y.z:5555 shell ...` で操作できます
- 端末一覧と接続状態だけ見たいときは `-Status`

## 注意点

- **端末を再起動すると `tcpip` が解除されます。** その場合は USB で一度 `adb tcpip 5555` を実行し直すか、
  端末の「無線デバッグ」を有効にしてください
- **画面ロックがかかっていると操作できません。** PIN や指紋は入力できないため、必要なときに端末側で解除してもらう運用にしています
- 端末側の Tailscale が切れていると接続できません。VPN の鍵アイコンが Connected か確認してください
- デスクトップ PC の電源が落ちていると動きません（スリープ設定に注意）

## スクリプトが動かないとき

PowerShell 5.1 は BOM 無し UTF-8 を cp932 として読むため、日本語コメントを含む `.ps1` は構文エラーになります。
このリポジトリの `scripts/*.ps1` は **UTF-8 BOM 付き**で保存してください。
