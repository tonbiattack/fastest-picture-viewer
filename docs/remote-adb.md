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
[自宅デスクトップ PC] ──Tailscale──┬── adb connect ──> [OPPO Reno13 A]  (oppo-reno13-a:5555)
  (DSH / adb クライアント)          └── adb connect ──> [Redmi Pad SE 8] (redmi-pad-se-8:5555)
```

IP アドレスを覚える必要はありません。**MagicDNS** を有効にしてあれば、ホスト名でそのまま接続できます。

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

USB 接続した状態で実行します。この設定は端末を再起動すると失われるため、再起動のたびに設定し直します。

```powershell
adb -s <serial> tcpip 5555
```

これで端末の adb が `0.0.0.0:5555` で待ち受けます。**端末を再起動すると解除されます。**

### 2.4 遠隔から接続する

MagicDNS が有効なら、ホスト名でそのまま接続できます。

```powershell
adb connect oppo-reno13-a:5555
adb -s oppo-reno13-a:5555 get-state   # device が返れば成功
```

接続の成否は `adb connect` の出力ではなく **`adb get-state`** で判定します。
`adb connect` の出力は `already connected` / `failed to connect` など揺れるためです。

スクリプトを使えば、複数台をまとめて接続できます。

```powershell
powershell -File scripts\connect-remote-adb.ps1             # 接続
powershell -File scripts\connect-remote-adb.ps1 -Status     # 一覧だけ
powershell -File scripts\connect-remote-adb.ps1 -Disconnect # 切断
```

- 対象端末はスクリプト内の `$DeviceNames`（MagicDNS のホスト名）で指定します。追加したい端末はここに足します
- MagicDNS が前提です。名前解決できない環境では、ホスト名の代わりに IP を直接指定してください
- 1 台が失敗しても全体を止めないよう、`$ErrorActionPreference` は `Continue` にしています
- リポジトリには IP アドレスを書かない方針です（公開リポジトリのため）

## 3. 運用手順

### 3.1 毎日の流れ（パックのタスクがある日）

```powershell
# 1. 遠隔 adb を繋ぐ
powershell -File scripts\connect-remote-adb.ps1

# 2. 端末がロックされていないか確認する（これが最重要）
adb -s <host>:5555 shell dumpsys window | Select-String -Pattern 'isKeyguardShowing|mAwake|mScreenOn'
adb -s <host>:5555 shell dumpsys power | Select-String -Pattern 'mWakefulness'

# 3. アプリを前面に出して状態を確認する
adb -s <host>:5555 shell monkey -p com.testerscommunity -c android.intent.category.LAUNCHER 1
adb -s <host>:5555 shell screencap -p /sdcard/s.png
adb -s <host>:5555 pull /sdcard/s.png .tmp-shots\now.png
```

- `isKeyguardShowing=false` かつ `mWakefulness=Awake` なら操作できます
- ロックされている場合は**タップしても無効**です（PIN・指紋の入力を遠隔から行うのは、端末や OS の設計上想定されていません）。無理に試さず、未実施として報告し、解除を待ちます
- 画面が消えないようにするときは `adb shell svc power stayon usb`（USB 給電中のみ有効。終わったら `svc power stayon false` で戻す）

### 3.2 座標操作のコツ

- スクリーンショットは実機の解像度（スマホ 1080x2400 / タブレット 800x1340）で撮れます。**表示プレビューは縮小される**ので、
  「プレビューの座標 × 係数」で計算すると外れます。係数は 表示幅 ÷ 実機幅（例: 720→1080 なら 1.5）
- 押す前に `adb shell uiautomator dump` → `adb pull` で bounds を確認するのが確実です
- Flutter 製アプリ（Testers Community）は uiautomator にテキストが出ません。座標指定で操作します
- キー入力は英語（ASCII）のみ。日本語は IME の変換が必要で確実に打てません

### 3.3 終了時

```powershell
adb -s <host>:5555 shell svc power stayon false
adb -s <host>:5555 shell "rm -f /sdcard/s.png /sdcard/ui.xml"
adb disconnect <host>:5555
Remove-Item .tmp-shots -Recurse -Force
```

- 端末の個人データ・写真は消さない、アプリはアンインストールしない
- Device Warden でリースを取った場合は必ず release する
- `adb disconnect` は接続を切るだけで、端末側の 5555 番の待ち受けは続きます。止めるには端末を再起動するか、`adb usb` を実行してください（`adb usb` は既存の ADB 接続越しでも実行できます。実機で確認済み）

### 3.4 HyperOS（Xiaomi）での違い

2026-12-05 に Redmi Pad SE 8.7（HyperOS 3.0 / Android 16）で確認した結果です。`settings put` だけでは有効化できず、設定画面での操作が必要でした。

- 初回は `settings put global adb_wifi_enabled 1` が効かない（値が 0 に戻る）。設定画面のトグルを押すと「このネットワークでワイヤレス デバッグを許可しますか？」と確認が出て、許可後に有効になる
- 承認は接続中の Wi-Fi ネットワーク単位。ネットワークが変わると再度確認が要る可能性がある
- 一度承認すれば、以後は `settings put` でも切り替えできる（ポートは切り替えごとに変わる）
- Tailscale 越しの TLS 接続、MagicDNS 名＋ポート、`adb usb`（TCP 越し）はいずれも OPPO と同じく動作
- 開発者向けオプションの「adb 承認無効のタイムアウト」が既定で有効。**7 日つながないと adb の承認が失効**するため、長期設置では無効化を検討する

### 3.5 ワイヤレス デバッグ（TLS）を使う場合

2026-12-05 に OPPO（Android 16 / ColorOS 16）で実際に確認した手順です。`adb tcpip` より通信が TLS で保護されます。

```powershell
# 有効化（開発者向けオプションの「ワイヤレス デバッグ」をオンにしても同じ）
adb -s <serial> shell settings put global adb_wifi_enabled 1

# 待ち受けポートを mDNS から探す（ポートは毎回変わる）
adb mdns services
# adb-<serial>-xxxx  _adb-tls-connect._tcp  192.168.1.10:40977

# ポートを指定して接続（MagicDNS のホスト名でも可）
adb connect <host>:<port>
adb -s <host>:<port> get-state
```

- ポートは固定ではなく、無線デバッグを切り替えるたびに変わります（実測では 40977 → 42883）
- USB で承認済みの鍵があったためか、ペアリング コードを入力せずに接続できました。常に成り立つ保証はないので、必要なら `adb pair` を使います
- `adb disconnect` しても待ち受けは残ります。`adb tcpip` と同じ挙動です
- 従来の `adb tcpip 5555` と併存できます
- 待ち受けは全インターフェースなので、LAN からも到達し得ます（Grants では塞げません）
- 再起動すると解除されます。実測（2026-12-05、OPPO / Redmi Pad SE）では `adb_wifi_enabled` が 0 に戻り、TLS の待ち受けも止まりました
- 使い終わったら `settings put global adb_wifi_enabled 0` で待ち受けを止めます

## 4. つまずいたこと（と対処）

| 症状 | 原因 | 対処 |
| --- | --- | --- |
| `adb install` が `INSTALL_FAILED_USER_RESTRICTED: Install canceled by user` | MIUI/HyperOS の独自承認。端末画面に一瞬だけ確認ダイアログが出て、adb は待たずにタイムアウトする（手元では検証を無効化する設定でも解決しなかった） | **Play Store から入れる**（タブレットはこれで解決） |
| `.ps1` が `Unexpected token '}'` で構文エラー | PowerShell 5.1 は BOM 無し UTF-8 をシステムの ANSI コードページ（日本語環境では cp932）として読む。日本語コメントや全角記号の一部が壊れて構文エラーになることがある（必ず失敗するわけではない） | **UTF-8 BOM 付きで保存**する（本リポジトリの `scripts/*.ps1` の前提） |
| `adb connect` しても `offline` のまま | 原因は1つではない。端末側の Tailscale 切断／VPN 許可の取り消し／adb サーバーの不調など | `tailscale status` で端末が online か確認 → `adb kill-server` → `adb start-server` → 再接続 |
| 接続はできるがタップが効かない | 画面ロック中（`isKeyguardShowing=true`）など | ロック解除を待つ。遠隔からは解除しない |
| 突然つながらなくなった | 端末の再起動で `tcpip` が解除された可能性が高い | USB 接続で `adb tcpip 5555` を再実行、または端末の「無線デバッグ」を有効化 |
| `adb devices` に何も出ない | adb サーバの問題 | `adb kill-server` → `adb start-server` → 再接続 |

## 5. セキュリティと制約

- 従来の `adb tcpip` の通信自体は**暗号化されません**（平文）。接続時に RSA 鍵による認証はありますが、データは平文で流れます。
  また待ち受けているポートには同じネットワークの他ホストからも到達し得るため、公共 Wi-Fi では有効にしないでください。
  使わないときは端末を再起動するか `adb usb` で戻します
- 接続方式の安全性は次の順です。可能なら TLS で保護されるワイヤレス デバッグのほうが安全です

  | 接続方法 | 安全性 | 理由 |
  | --- | --- | --- |
  | USB 接続 | 高い | 外部から届かない |
  | ワイヤレス デバッグ ＋ Tailscale | 高い | ペアリング済みの相手のみ、TLS で暗号化 |
  | `adb tcpip` ＋ Tailscale ＋ アクセス制限 | 条件付き | 認証はあるが通信は平文。到達範囲を絞れば実用 |
  | `adb tcpip` を LAN 内で常時開放 | 注意が必要 | 同じ LAN の誰でも 5555 番に接続を試せる |
  | `adb tcpip` をインターネットに直接公開 | 非推奨 | 露出した時点で不正アクセスや脆弱性の悪用の対象になる |

- Tailscale は既定のポリシーでテールネット内の端末同士が相互に到達できます。管理コンソールの **Grants** で、
  操作元 PC から対象端末の TCP 5555 番ポートだけを許可するよう**絞り込むことを強く推奨**します。既存の広範な許可ルールも見直してください。
  ただしこれはテールネット内の制御で、同じ LAN から端末の 5555 番に届く経路は制限できません
- ADB の秘密鍵は Windows では `%USERPROFILE%\.android\adbkey` にあります。Git にコミットしたり共有したりしないでください。
  使わなくなった PC の承認は、端末の開発者向けオプションの「USB デバッグの許可を取り消す」から削除します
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

- 端末再起動後の自動復旧（USB なしで `tcpip` を戻す方法が無い）。Android 11 以降の「無線デバッグ」（TLS）も再起動で解除されることを 2026-12-05 に実測しました。再起動後に Tailscale も自動起動しなかったため、遠隔地で再起動すると USB なしでは復旧できません（短期の旅行中は 8.3 の手順で持参したノート PC から復旧します）
- デスクトップ PC のスリープ無効化（遠隔実行中の電源断対策）
- ロック画面の自動解除は**行わない**（セキュリティ上の判断）

### 7.1 実家などに長期設置する場合の準備（未実施）

長期の実運用では検証していません。設計上の注意点として残します。

- Wi-Fi が変わっても Tailscale のホスト名は維持される（IP が変わっても名前で届く）
- Android の電池最適化で通信が止められることがあるため、Tailscale を最適化の対象から外す。必要なら「常時接続 VPN」も有効にする（設定項目の有無は端末による）
- Tailscale のノードキーは既定で 180 日で期限切れになる。常用端末は管理コンソールで期限を無効化する
- 再起動で `tcpip` が解除されるため、小型 PC と USB でつないで常時給電し、USB 経由の復旧手段を確保する
- adb の承認は既定 7 日で失効する（Android 11 以降）。長期間つながないと USB なしでは復旧できないため、HyperOS の「adb 承認無効のタイムアウト」などで無効化する（承認自体は再起動をまたいで残ることを実測）
- 再起動後に Tailscale が自動起動するかは端末設定に依存する。実測では OPPO・Redmi とも起動しなかった（アプリを開けば再接続）
- HyperOS のワイヤレス デバッグはネットワーク単位の承認が必要。据え置きの端末では `tcpip` 方式のほうが扱いやすい




## 8. 大阪滞在（最大 1 週間）の運用モデル

2026-12-05 に前提を整理して決めた、直近の旅行向けの運用です。

- DSH は川崎のデスクトップ PC でのみ動かす（ノート PC へは移さない）
- OPPO（パックのタスクを回す端末）は大阪へ持って行く
- ノート PC も一緒に大阪へ持って行く
- Redmi Pad は川崎のデスクトップに USB で挿したまま

### 8.1 結論: 常設のゲートウェイは要らない

滞在が最大 1 週間で、OPPO とノート PC が一緒に移動するなら、実家に何かを据え置く必要はありません。
今の構成（端末の Tailscale ＋ `adb tcpip 5555`）で、大阪の Wi-Fi からもモバイル回線からも届きます。
足りないのは「端末が再起動したときの復旧」だけで、それは持参するノート PC の USB で対応できます。

### 8.2 出発前チェックリスト

1. OPPO の Tailscale で「自動起動」を許可する（再起動後にアプリを開かなくても復帰させる）
2. 開発者向けオプションの「adb 承認無効のタイムアウト」を無効化する。**1 週間の滞在は 7 日の失効と重なります**
3. Tailscale を電池の最適化の対象から外す
4. モバイル回線で一度 `adb connect <名前>:5555` を通しておく（Wi-Fi だけで通るとは限らない）
5. ノート PC にも adb を入れ、OPPO の USB デバッグを承認させておく（復旧用）
6. 川崎のデスクトップで `scripts/connect-remote-adb.ps1 -Status` を実行し、両方の端末が見えることを確認する

### 8.3 大阪での復旧フロー

`adb connect` が通らなくなったら、持参したノート PC で復旧します。

```powershell
# 1. 端末側の Tailscale が生きているか（落ちていればアプリを開いて Connect）
tailscale status

# 2. USB でつないで待ち受けを戻す
adb devices
adb tcpip 5555

# 3. ケーブルを抜いて、遠隔から接続できることを確認
adb connect <端末の名前>:5555
adb -s <端末の名前>:5555 get-state
```

- Tailscale が落ちているだけなら、アプリを開いて再接続すれば戻ります（自動起動を許可していれば不要）
- 端末がロックされている場合は遠隔から解除できません。オーナーが解除するまで待ちます
- `adb tcpip 5555` は USB が生きていれば必ず戻せます。ノート PC の adb が動くことを出発前に確認しておきます

### 8.4 常設のゲートウェイが必要になる条件

次のどれかに当てはまると 8.1 の前提が崩れます。ノート PC か小型 PC を据え置き、USB 常時接続で `adb -a -P 5037 nodaemon server` を動かす構成に切り替えます。

- 滞在が 1 週間を超える、または OPPO を実家に置いていく（端末だけ送る、家族に預ける）
- 端末が頻繁に再起動する（電池切れ、OS 更新）
- 滞在中に USB を挿せる人がいない

据え置きにする場合、川崎の DSH は `ADB_SERVER_SOCKET=tcp:<ノート PC の名前>:5037` で接続します。
5037 番には認証が無いため、Tailscale の Grants で送信元を自分の PC だけに絞り、Windows ファイアウォールでも Tailscale 以外を塞いでください。
より安全にするなら、5037 は公開せず `ssh -L 5037:localhost:5037` のトンネル経由にします。

### 8.5 構成の比較

| 構成 | 再起動耐性 | 手間 | 前提 |
| --- | --- | --- | --- |
| 今の構成（端末に Tailscale ＋ `tcpip`） | なし（USB で復旧） | 低 | 滞在中に USB を挿せる人がいる |
| ノート PC を据え置き ＋ adb サーバー公開 | あり | 中 | ノート PC を置いていける |
| 小型 PC（N100 など）を据え置き | あり | 中 | 1.5〜3 万円の出費と初期設定 |
| 端末を川崎に残す（USB 直結） | あり | 最低 | 端末を家に置ける |

上から順に「移動が少ない」構成です。短期の旅行なら 1 行目、端末を置いていくなら 3 行目が現実的です。
