# リリース手順（GitHub Releases）

Pictobi の署名済み APK を作成し、GitHub Releases で配布する手順。
署名鍵の作成・保管は [署名鍵の運用方針](signing-policy.md) を参照する。

## 1. リリース前の確認

```powershell
# main を最新化
git switch main
git pull --ff-only origin main

# テストとビルド
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug

# lint（アプリ側の警告が 0 件であること）
.\gradlew.bat :app:lintDebug
```

- [ ] 単体テストが成功している
- [ ] `assembleDebug` が成功している
- [ ] lint のアプリ側警告が 0 件
- [ ] 実機（OPPO Reno13 A）で主要機能を確認した
- [ ] 既知の問題を洗い出した

## 2. バージョンを決める

`versionCode` は**前回のリリースより必ず大きく**する。`versionName` は表示用。

| 変更内容 | 上げ方の例 | versionCode |
| --- | --- | --- |
| 不具合修正のみ | `0.2.0` → `0.2.1` | 200 → 201 |
| 機能追加 | `0.2.1` → `0.3.0` | 201 → 300 |
| 大きな変更 | `0.3.0` → `1.0.0` | 300 → 10000 |

### Obtainium で更新を届けるために

利用者は Obtainium で GitHub Releases から更新している。
Obtainium は次の 2 つを見て更新を判定するため、**両方を変える必要がある**。

1. **リリースのタグ**（`v0.2.1`）から得たバージョン文字列
2. **APK の versionCode**

タグだけ切って versionCode が同じでも、versionCode だけ上げてタグを切らなくても、
利用者には更新が届かない。

### バージョンの上げ方

`scripts\bump-version.ps1` を使う。versionCode の計算と整合性の確認をまとめて行う。

```powershell
# 現在のバージョンを確認
powershell -ExecutionPolicy Bypass -File scripts\bump-version.ps1

# 上げる（patch / minor / major）
powershell -ExecutionPolicy Bypass -File scripts\bump-version.ps1 -Part patch

# 直接指定する
powershell -ExecutionPolicy Bypass -File scripts\bump-version.ps1 -Set 0.3.0
```

`versionCode` は `major*10000 + minor*100 + patch` で自動計算される
（`app/build.gradle.kts` の `versionCodeOf` と `.github/workflows/release.yml` が同じ式）。

```powershell
git tag --list          # 既存タグの確認
gh release list         # 既存リリースの確認
```

## 3. 署名情報を設定する

パスワードをコマンド履歴に残さないよう、プロパティファイル方式を推奨する
（詳細は [署名鍵の運用方針](signing-policy.md#4-1-このリポジトリでの署名設定実装済み)）。

`%USERPROFILE%\.android-signing\pictobi-release.properties`:

```properties
storeFile=C:/Users/<user>/.android-signing/pictobi-release.jks
storePassword=***
keyAlias=pictobi
keyPassword=***
```

## 4. リリース APK をビルドする

通常はタグを push すれば GitHub Actions がビルドして Release に添付する（`release.yml`）。
手元で確認したいときだけ、次のようにビルドする。

```powershell
# 既定値（build.gradle.kts の defaultVersionName）でビルド
.\gradlew.bat :app:assembleRelease

# バージョンを明示する場合
.\gradlew.bat :app:assembleRelease "-Pfpv.versionCode=201" "-Pfpv.versionName=0.2.1"
```

出力: `app\build\outputs\apk\release\app-release.apk`

署名情報が未設定だと `app-release-unsigned.apk` になる。**これは配布できない。**

### リリースを作らずに署名済み APK を作る（実機検証用）

手元に署名鍵が無い環境でも、CI の署名鍵で APK を作れる。性能比較のように
「配布はしないが、実機で本番と同じ署名の APK を測りたい」場面で使う。

1. Actions > Release > Run workflow
2. `publish` を **false**（既定）のまま、`versionName` に測りたい版（例 `0.9.0`）を入れて実行
3. 実行結果の Artifacts から `pictobi-apk-<versionName>` を取得（保持 14 日）
4. `aapt dump badging` で `versionCode` が想定どおりか確認してから上書きインストール

```powershell
gh workflow run release.yml --ref main -f publish=false -f versionName=0.9.0
gh run list --workflow=release.yml --limit 1
gh run download <run-id> -n pictobi-apk-0.9.0 -D $env:TEMP\pictobi-perf
```

- `publish=true` にすると GitHub Release まで作る。ただしタグは作られないため、
  配布するときは従来どおりタグを push する（`--verify-tag` で作れず失敗する）
- `versionCode` は `versionName` から計算する（`major*10000 + minor*100 + patch`）。
  端末に入っている版より大きくないと上書きできない
- `versionName` を空にすると `app/build.gradle.kts` の `defaultVersionName` を使う

## 5. 署名と内容を確認する

```powershell
# 署名の確認
$apksigner = "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.1.0\apksigner.bat"
& $apksigner verify --print-certs .\app\build\outputs\apk\release\app-release.apk

# バージョンと表示名
$aapt = "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.1.0\aapt2.exe"
& $aapt dump badging .\app\build\outputs\apk\release\app-release.apk | Select-String "versionCode|application-label"

# ハッシュ（リリースページに記載する）
Get-FileHash .\app\build\outputs\apk\release\app-release.apk -Algorithm SHA256
```

- [ ] `Signer #1 certificate DN` が**前回と同じ**（鍵を変えていない）
- [ ] `versionCode` が前回より大きい
- [ ] `application-label` が `Pictobi`
- [ ] SHA-256 を控えた

## 6. 実機で確認する

```powershell
# 上書きインストール（データ維持）
adb install -r .\app\build\outputs\apk\release\app-release.apk

# 起動とクラッシュ確認
adb shell am start -W -n com.tonbiattack.fastestpictureviewer/.MainActivity
adb logcat -d -s AndroidRuntime:E
```

確認項目:

- [ ] 起動する（固まらない）
- [ ] フォルダ一覧・画像一覧・画像詳細が表示される
- [ ] 既存データ（お気に入り・タグ・設定）が残っている
- [ ] 戻る操作で一覧が消えない
- [ ] FATAL EXCEPTION が出ていない

## 7. APK をリネームする

配布物は名前から内容が分かるようにする。

```powershell
Copy-Item .\app\build\outputs\apk\release\app-release.apk `
  .\dist\Pictobi-0.2.0.apk
```

## 8. タグを作成して push する

```powershell
git tag -a v0.2.0 -m "Pictobi 0.2.0"
git push origin v0.2.0
```

## 9. GitHub Release を作成する

```powershell
gh release create v0.2.0 `
  .\dist\Pictobi-0.2.0.apk `
  --title "Pictobi 0.2.0" `
  --notes-file .\dist\release-notes-0.2.0.md
```

リリースノートには次を書く。

- 変更内容（利用者に影響するもの）
- 既知の制限
- SHA-256 ハッシュ
- 対応 OS・必要権限

## 10. リリースノートのひな形

```markdown
## 変更内容
- ○○を追加しました
- ○○の不具合を修正しました

## インストール
1. 下の Assets から `Pictobi-0.2.0.apk` をダウンロード
2. 「提供元不明のアプリ」を許可してインストール
3. 起動して写真の閲覧を許可

既に Pictobi を入れている場合は、上書きインストールでデータを保持したまま更新できます。

## 動作確認
- OPPO Reno13 A（Android 16 / ColorOS 16.0.5）

## 既知の制限
- SD カードの抜き差しは未検証
- お気に入り・タグは端末の買い替えで引き継がれない

## ファイル
- Pictobi-0.2.0.apk
- SHA-256: `<hash>`

## ライセンス
MIT License
```

## 11. 公開範囲

リポジトリは **public**（2026-11-14 に変更）。Release は誰でも閲覧・ダウンロードできる。

公開前に確認したこと:

- [x] 機密情報（署名鍵・パスワードの実値）が履歴に無い
- [x] 個人情報（ユーザー名・シリアル）を現行ファイルから除去
  - 履歴には残るが、所有者の判断で許容
- [x] ライセンスを設定した（MIT）
- [x] 依存ライブラリのライセンスを確認した（Apache License 2.0）
- [ ] 商標（アプリ名）の正式調査

## 12. リリース実績

| バージョン | 日付 | 内容 |
| --- | --- | --- |
| v0.1.0 | 2026-11-14 | 初回リリース。主要機能一式 |
| v0.2.0 | 2026-11-15 | バックアップ・復元、初回起動時の復元案内 |
| v0.3.0 | 2026-11-22 | スライドショー、アプリ内ヘルプ、画像の並び順、通知の ON/OFF とスワイプ削除、ビューアの戻り先修正 |
| v0.6.2 | 2026-12-01 | 性能切り分けの計測基盤（スクロール・検索シナリオ、機能の A/B トグル、計測用 APK 生成） |
| v0.6.3 | 2026-12-02 | お気に入りのみ表示から開くと別の画像が表示される不具合の修正（`fix/` 区分） |
| v0.6.4 | 2026-12-02 | お気に入り画面（フォルダ別・フォルダ内・全件）のスクロール位置の保持（`feat/` 区分） |
| v0.7.0 | 2026-12-04 | ピンチ操作によるグリッド列数の変更と保存。列数範囲を1〜8へ拡張（`feat/` 区分） |
| v0.8.0 | 2026-12-11 | UI 文言の全文字列リソース化と英語対応（既定を英語、日本語は `values-ja`）。端末の言語設定・アプリ別言語に追従（`feat/` 区分） |
| v0.8.1 | 2026-12-11 | 英語ストア掲載素材・英語 README・多言語運用ドキュメントの整備。複数形の英語表示、スライドショー操作バーの文字切れ、ナビゲーションバーとの重なりを修正（`fix/` 区分） |
| v0.8.2 | 2026-12-11 | 壊れた画像を含むフォルダの件数ずれを修正。読み取り確認で画像ヘッダーの復号可否まで見るようにし、開けない行を一覧から除外。サムネイル失敗時の代替アイコンと、除外ダイアログのフォルダ表示名を修正（`fix/` 区分） |
| v0.8.3 | 2026-12-13 | スクロールのジャンク率改善を試したが実機計測で効果が確認できなかったため変更を戻した（Issue #183）。計測手順と結果は `docs/benchmark.md` に記録（`fix/` 区分） |
| v0.9.1 | 2026-12-14 | バックアップのリマインダーを「あとで」で先送りした期限が再起動で消える不具合を修正し、保存先に永続化（Issue #108）。0.9.0 は実機の性能検証用に CI で作った未リリースのビルドで、これを入れた端末でも Obtainium が更新を検知できるよう versionCode を 901 にした（`fix/` 区分） |
| v0.10.0 | 2026-12-14 | 保存先フォルダへの自動書き出しを追加（Issue #191）。フォルダを選ぶと起動時に 1 日 1 回、変更があるときだけ新しい世代を書き出し、直近 5 世代を残して古いものを整理する。保存先が使えないときは一度だけ通知して停止する。起動をブロックしない（`feat/` 区分） |
| v0.11.0 | 2026-12-14 | 画像読み込みの計測基盤を追加し、スクロールのジャンク原因を実測で切り分けた（Issue #187）。キャッシュ当たり・デコード時間・待ち時間・ジャンクをシナリオ別に記録し、`content://` の画像では Coil 2.7.0 のディスクキャッシュが使われないことを確認。計測はデバッグビルド限定で、リリースビルドには含まれない（`feat/` 区分） |
| v0.12.0 | 2026-12-17 | 画像とフォルダ内画像の削除を追加（Issue #195）。ビューアのメニューとフォルダ一覧のメニューから、OS の確認ダイアログを経て削除する。大量の画像は 500 件ずつ承認を求める。削除後はアプリ内の記憶からも外すため、次回の同期を待たずに一覧が更新される。Android 10 以前では削除メニューを出さない（`feat/` 区分） |
| v0.13.1 | 2026-12-17 | お気に入りのみ表示・検索で絞り込んでいる間も、詳細から戻ったときのスクロール位置が保持されない不具合を修正（Issue #198）。絞り込み中に詳細へ入って戻ると先頭へ移動していたのをやめ、見えていた範囲内なら位置を動かし、範囲外ならその画像が見える位置へ移動する。絞り込み条件を変えたときだけ先頭へ戻す（`fix/` 区分） |
| v0.14.0 | 2026-12-17 | 使い勝手の改善（Issue #200）。ビューアで画像を下へ引っ張って閉じられるようにした（等倍時のみ。ズーム中はパン）。空のフォルダや検索結果 0 件でも引っ張って読み直せるようにし、画像一覧にも先頭へ戻るボタンを追加。ヘルプの操作ガイドに新しい操作を追記（`feat/` 区分） |
| v0.15.0 | 2026-12-17 | 写真の削除を「ゴミ箱に移動」に変更（Issue #202）。ビューア・フォルダ一覧のメニューと確認ダイアログ、ヘルプ・FAQ を日英で「ゴミ箱へ移動」に揃え、`MediaStore.createTrashRequest` で OS の確認を経て端末のゴミ箱へ移す。復元は端末の「ファイル」やギャラリーの「ゴミ箱」から行い、保持期間は端末依存で保証しない。非対応・失敗時も完全削除へ切り替えない（`feat/` 区分） |
| v0.15.1 | 2026-12-18 | ゴミ箱移動の実機確認（OPPO A201OP / Android 12）で分かった点を反映（Issue #202）。端末に「ゴミ箱」が無い場合（ColorOS のギャラリーなど）は戻せないため、その旨をヘルプ・確認ダイアログ・仕様・README・ストア掲載・プライバシーポリシーに明記した。端末側で復元しても自動同期では一覧に戻らず、全件再同期で戻ることも記録（`fix/` 区分） |
| v0.15.2 | 2026-12-18 | ゴミ箱から復元した画像が自動同期で一覧に戻らない不具合を修正（Issue #206）。ゴミ箱移動した画像の ID を 60 日間記録し、同期時に MediaStore へ直接問い合わせる。復元確認に失敗した記録は残して次回再試行し、空になったフォルダも復元後は一覧に戻る。全件再同期を要求しない（`fix/` 区分） |
| v0.15.3 | 2026-12-18 | フォルダの引っ張って更新で、変更通知の書式引数に件数リストを 1 つの引数として渡していたためクラッシュする不具合を修正（Issue #210）。追加・更新・削除の件数を個別の引数にして回帰テストを追加（`fix/` 区分） |
| v0.16.0 | 2026-12-22 | フォルダ一覧で複数のフォルダを選び、中の画像をまとめてゴミ箱へ移せるようにした（Issue #213）。右上のチェックアイコンから選択モードに入り、全選択・解除と選択件数を表示する。画像 0 枚のフォルダは対象外とし、OS の確認ダイアログは従来どおり 500 件ずつ分割する。フォルダカードの画像枚数が日付に隠れないよう、枚数を優先して表示する（`feat/` 区分） |
| v0.16.1 | 2026-12-23 | 検索やお気に入りで絞り込んだグリッドから画像を開くと、ビューアがタップした画像ではなく前の画像を表示する不具合を修正した。画像一覧が空から非空へ変わった時点で Pager を作り直し、画像 ID から解決した位置を初期ページに反映する。再発防止の Compose UI テストを追加（`fix/` 区分） |
| v0.16.2 | 2027-01-02 | お気に入り一覧でスクロール位置を変更した後に画面を開き直すと、前の位置に戻ってしまう不具合を修正した。保存した位置を復元情報にも反映し、一覧を切り替えたときは保存位置が先頭でも明示的にスクロールする。再発防止の単体テストを追加（`fix/` 区分） |
| v0.16.3 | 2027-01-02 | 細かい不具合をまとめて修正した。フォルダ・画像のお気に入りを連打すると最後の操作が消える問題、検索バーの開閉や絞り込み条件・スクロール位置がプロセス復元で失われる問題、ピンチで決めた列数が画面の向きで別々に保存されない問題、フォルダ検索を閉じると選択モードまで解除される問題、ビューアの前後フォルダ移動が復元直後は出ない問題を修正。データ層では走査失敗時の同期時刻更新、大量削除ガードの基準、実体検証時刻の上書き、削除見送り時の世代番号更新、孤児になったお気に入りと削除バイトの集計、お気に入り書き込みのキャンセル、バックアップのパス・タグ正規化を修正し、回帰テストを追加した（`fix/` 区分） |
| v0.13.0 | 2026-12-17 | 画像一覧を一番上でさらに下へ引っ張ると、開いているフォルダだけを読み直せるようにした（Issue #196）。全件の再走査はせず、そのフォルダの `RELATIVE_PATH` だけを問い合わせる。新規・更新は反映し、見つからなくなった画像は完全アクセスでクエリに成功したときだけ外す（SD カード未挿入や部分アクセスを削除と誤認しない）。結果は追加・更新・削除の件数で下部に短く表示する（`feat/` 区分） |

- リリースページ: <https://github.com/tonbiattack/fastest-picture-viewer/releases/tag/v0.1.0>
- 成果物: `Pictobi-0.1.0.apk`（3,770,211 bytes）
- SHA-256: `f47d54d481ad1f07cfd1d4452941f72a54b307120e58e6d3c9b9d50eb62c3c8c`
- 署名証明書 SHA-256: `974205ee404b36fd15c11171f0f6a10f040cdd78140228757fb20b0c99056310`
- 確認: 未ログインでリリースページ・APK ともに HTTP 200。ダウンロードした APK のハッシュ一致、
  上書きインストールでデータ維持、起動 599ms、フォルダ一覧・画像一覧・画像詳細が動作

## 13. トラブルシューティング

| 症状 | 対処 |
| --- | --- |
| `app-release-unsigned.apk` しかできない | 署名情報が未設定。手順 3 を確認 |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 署名が違う（debug と release の混在など） |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | `versionCode` を上げる |
| 起動直後にクラッシュ | `adb logcat -d -s AndroidRuntime:E` を確認 |
