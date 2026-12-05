# 遠隔からの実機操作（Tailscale + adb）

自宅のデスクトップ PC から、インターネット越しに実機（OPPO Reno13 A / Redmi Pad SE 8）を操作するための
**構築方法と運用手順**です。旅行中や外出先から、Testers Community のパックのタスクを回すために作りました。

- 構築日: 2026-12-05
- 関連: PR #165（補助スクリプトとこの文書）、`scripts/connect-remote-adb.ps1`

## 1. なぜこの構成にしたか

| 案 | 内容 | 判断 |
| --- | --- | --- |
| A | 旅行先で手動でタスクを回す | 毎日 15〜20 分を拘束される。時差や移動で抜けやすい |
| B | ノート PC に DSH ごと持っていく | 端末を持っていかないと意味がない。ノート PC の設定移送が重い |
| C | **自宅 PC から遠隔で操作する（採用）** | 端末は自宅に置いたまま、自宅 PC が回す。旅行先では何もしなくてよい |
| D | 端末を家に置いて放置 | タスクを回せないので不成立 |

案 C を採用しました。リモートデバッグ（adb over network）だけでは同一 LAN 内に限られるため、
**Tailscale のテールネット**を使って NAT やキャリア網を越えられるようにしています。
Tailscale は WireGuard ベースで、端末同士が同じ仮想ネットワークに入るだけで、ポート開放は不要です。

```
[大阪のノート/スマホ]  …（操作しない）
        │
        │ インターネット
        │
[自宅デスクトップ PC] ──Tailscale──┬── adb connect ──> [OPPO Reno13 A]  (100.x.y.z:5555)
  (DSH / adb クライアント)          └── adb connect ──> [Redmi Pad SE 8] (100.x.y.z:5555)
```

## 2. 構築手順（実際にやったこと）

### 2.1 デスクトップ PC

```powershell
winget install --id Tailscale.Tailscale
& 'C:\Program Files\Tailscale\tailscale.exe' up
```

インストール後、`tailscale status` で自機とピアが見えることを確認します。
サービス `Tailscale` が Running であれば、ログイン状態は再起動後も維持されます。

### 2.2 端末（Android）

1. Tailscale を入れる
   - スマホ: GitHub Releases の `tailscale-android-universal-*.apk` を `adb install -r` で導入
   - タブレット: **Play Store から導入**（`adb install` は MIUI に拒否された。下の「つまずき」参照）
2. アプリで `Get Started` → **VPN 接続の許可**（OS の確認ダイアログ）→ `Sign in with Google` → アカウント選択 → `Connect`
3. 端末がテールネットに参加したことをデスクトップ側で確認

```powershell
& 'C:\Program Files\Tailscale\tailscale.exe' status
```

### 2.3 adb を TCP モードにする

USB 接続した状態で、端末ごとに 1 回だけ実行します。

```powershell
adb -s <serial> tcpip 5555
```

これで端末の adb が `0.0.0.0:5555` で待ち受けます。**端末を再起動すると解除されます。**

### 2.4 遠隔から接続する

```powershell
adb connect <Tailscale IP>:5555
adb -s <Tailscale IP>:5555 shell echo tailscale-adb-ok
```

毎回 IP を調べるのが面倒なので、ホスト名から IP を引いて接続するスクリプトを用意しました。

```powershell
powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1          # 接続
powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1 -Status  # 一覧だけ
```

- 対象端末はスクリプト内の `$DeviceNames`（Tailscale のホスト名）で指定します。追加したい端末はここに足します
- `tailscale status` の出力からホスト名 → IP を毎回解決するので、**IP が変わっても追従**します
- リポジトリには IP アドレスを書かない方針です（公開リポジトリのため）

## 3. 運用手順

### 3.1 毎日の流れ（パックのタスクがある日）

```powershell
# 1. 遠隔 adb を繋ぐ
powershell -ExecutionPolicy Bypass -File scripts\connect-remote-adb.ps1

# 2. 端末がロックされていないか確認する（これが最重要）
adb -s <tailscale-ip>:5555 shell dumpsys window | Select-String -Pattern 'isKeyguardShowing|mAwake|mScreenOn'
adb -s <tailscale-ip>:5555 shell dumpsys power | Select-String -Pattern 'mWakefulness'

# 3. アプリを前面に出して状態を確認する
adb -s <tailscale-ip>:5555 shell monkey -p com.testerscommunity -c android.intent.category.LAUNCHER 1
adb -s <tailscale-ip>:5555 shell screencap -p /sdcard/s.png
adb -s <tailscale-ip>:5555 pull /sdcard/s.png .tmp-shots\now.png
```

- `isKeyguardShowing=false` かつ `mWakefulness=Awake` なら操作できます
- ロックされている場合は**タップしても無効**です（PIN・指紋は入力できない）。無理に試さず、未実施として報告し、解除を待ちます
- 画面が消えないようにするときは `adb shell svc power stayon usb`（USB 給電中のみ有効。終わったら `svc power stayon false` で戻す）

### 3.2 座標操作のコツ

- スクリーンショットは実機の解像度（スマホ 1080x2400 / タブレット 800x1340）で撮れます。**表示プレビューは縮小される**ので、
  「プレビューの座標 × 係数」で計算すると外れます。係数は 表示幅 ÷ 実機幅（例: 720→1080 なら 1.5）
- 押す前に `adb shell uiautomator dump` → `adb pull` で bounds を確認するのが確実です
- Flutter 製アプリ（Testers Community）は uiautomator にテキストが出ません。座標指定で操作します
- キー入力は英語（ASCII）のみ。日本語は IME の変換が必要で確実に打てません

### 3.3 終了時

```powershell
adb -s <tailscale-ip>:5555 shell svc power stayon false
adb -s <tailscale-ip>:5555 shell "rm -f /sdcard/s.png /sdcard/ui.xml"
adb disconnect <tailscale-ip>:5555
Remove-Item .tmp-shots -Recurse -Force
```

- 端末の個人データ・写真は消さない、アプリはアンインストールしない
- Device Warden でリースを取った場合は必ず release する

## 4. つまずいたこと（と対処）

| 症状 | 原因 | 対処 |
| --- | --- | --- |
| `adb install` が `INSTALL_FAILED_USER_RESTRICTED: Install canceled by user` | MIUI/HyperOS の独自承認。端末画面に一瞬だけ確認ダイアログが出て、adb は待たずにタイムアウトする | **Play Store から入れる**（タブレットはこれで解決） |
| `.ps1` が `Unexpected token '}'` で構文エラー | PowerShell 5.1 は BOM 無し UTF-8 を cp932 として読む。日本語コメントで壊れる | **UTF-8 BOM 付きで保存**する（本リポジトリの `scripts/*.ps1` の前提） |
| `adb connect` しても `offline` のまま | 端末側の Tailscale が切れている／VPN 許可が取り消された | 端末で Tailscale を開いて Connected にする |
| 接続はできるがタップが効かない | 画面ロック中（`isKeyguardShowing=true`） | ロック解除を待つ。遠隔からは解除しない |
| 突然つながらなくなった | 端末の再起動で `tcpip` が解除された | USB 接続で `adb tcpip 5555` を再実行、または端末の「無線デバッグ」を有効化 |
| `mdns` や `adb devices` に何も出ない | adb サーバの問題 | `adb kill-server` → `adb start-server` → 再接続 |

## 5. セキュリティと制約

- adb の `tcpip 5555` は**認証なしで待ち受ける**ため、同一ネットワーク内の他端末から到達可能になります。
  自宅 LAN は信頼できる前提ですが、公共 Wi-Fi では有効にしないでください。使わないときは端末を再起動するか `adb usb` で戻します
- Tailscale 側はテールネット内の端末しか到達できません（ACL は既定のまま）
- **画面ロックは維持する運用**にしています（オーナーの判断）。遠隔から PIN を入力する仕組みは作りません
- デスクトップ PC がスリープ・シャットダウンすると遠隔操作は止まります。旅行中は電源とスリープ設定を確認してください
- リポジトリには Tailscale の IP・アカウント・認証情報を書かない

## 6. 現状の構成（2026-12-05 時点）

| 役割 | ホスト名（Tailscale） | 備考 |
| --- | --- | --- |
| 操作する側 | `delltower` | Windows。DSH と adb が動く |
| 操作される側 | `oppo-reno13-a` | Android 16 / ColorOS。adb TCP 5555 有効 |
| 操作される側 | `redmi-pad-se-8` | Android / HyperOS。adb TCP 5555 有効 |

## 7. 未対応・今後の検討

- 端末再起動後の自動復旧（USB なしで `tcpip` を戻す方法が無い）。Android 11 以降の「無線デバッグ」を使うと改善できる可能性あり
- デスクトップ PC のスリープ無効化（遠隔実行中の電源断対策）
- ロック画面の自動解除は**行わない**（セキュリティ上の判断）
