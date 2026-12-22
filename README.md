<div align="center">

<img src="docs/images/pictobi-icon.png" alt="Pictobi" width="128" height="128">

# Pictobi

**大量の画像を、フォルダ単位で待たされずに見る。**

Android 向けのオープンソース画像ビューア。35万枚規模のライブラリでも、
起動・復帰・戻る操作で一覧が消えないことを最優先に設計しています。

[![Android CI](https://github.com/tonbiattack/fastest-picture-viewer/actions/workflows/android.yml/badge.svg)](https://github.com/tonbiattack/fastest-picture-viewer/actions/workflows/android.yml)
[![Latest release](https://img.shields.io/github/v/release/tonbiattack/fastest-picture-viewer?label=release)](https://github.com/tonbiattack/fastest-picture-viewer/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![minSdk](https://img.shields.io/badge/minSdk-29-green.svg)](https://developer.android.com/about/versions/10)

[ダウンロード](https://github.com/tonbiattack/fastest-picture-viewer/releases/latest) ·
[ドキュメント](docs/) ·
[Issues](https://github.com/tonbiattack/fastest-picture-viewer/issues) ·
[English](README.en.md)

</div>

<img src="docs/images/screenshot-folders.png" alt="フォルダ一覧" width="270"> <img src="docs/images/screenshot-grid.png" alt="画像一覧" width="270"> <img src="docs/images/screenshot-viewer.png" alt="画像ビューア" width="270">

> スクリーンショットは検証用のサンプル画像で撮影しています。

## 特徴

- **待たせない** — Room のキャッシュを即座に表示し、更新はバックグラウンドで行う。更新開始で一覧を空にしない
- **他アプリと比べても軽い** — 35万枚の実機で Google フォト・標準フォトと比較計測。一覧の描画が落ち着くまで **1.27 秒**（Google フォト 4.19 秒 / 標準フォト 9.25 秒）、メモリ使用量は約 **107MB**（221MB / 268MB）。[計測結果](docs/benchmark.md)
- **戻っても消えない** — 画面遷移・アプリ復帰・プロセス再生成後も一覧と閲覧位置を復元する
- **大量画像に耐える** — 35万枚規模（2026-11-16 計測時点 353,770 枚 / 2,667 フォルダ）で実機検証。MediaStore の世代番号で差分のみ走査する
- **オフライン完結** — ネットワーク権限なし。画像も閲覧履歴も端末外へ送らない
- **広告・課金・アカウントなし** — 無料。署名済み APK の直接配布と Google Play の両方に対応
- **日本語と英語** — 端末の言語設定に追従（Android 13 以降はアプリ別言語設定にも対応）

## インストール

Google Play と GitHub Releases の両方から入手できます。

### Google Play から

（公開準備中。公開後はストアのリンクをここに載せます）

### APK を直接インストール

1. [Releases](https://github.com/tonbiattack/fastest-picture-viewer/releases/latest) から `Pictobi-<version>.apk` をダウンロード
2. 「設定 → セキュリティ」で、使ったブラウザ/ファイルアプリの「提供元不明のアプリ」を許可
3. APK をタップしてインストール
4. 起動して「写真と動画の閲覧」を許可

### Obtainium で自動更新する

[Obtainium](https://github.com/ImranR98/Obtainium) を使うと、新しいリリースが出たときに自動で更新できます。

1. Obtainium で「アプリを追加」
2. URL に `https://github.com/tonbiattack/fastest-picture-viewer` を入力
3. ソースは自動で GitHub が選ばれる。そのまま追加する

Obtainium はリリースのタグと APK の versionCode を見て更新を判定します。
そのため、リリースごとに両方が上がります（[リリース手順](docs/release.md)）。

> **注意:** Google Play 版と GitHub Releases 版は**署名が異なります**。
> 一方から他方へ上書きインストールすることはできません。
> 乗り換える場合は、先にバックアップを書き出してください（アンインストールでデータが消えます）。

既に Pictobi を入れている場合は、上書きインストールでデータを保持したまま更新できます。

<details>
<summary>PC から入れる場合（adb）</summary>

```bash
adb install -r Pictobi-<version>.apk
```

</details>

> **注意:** 署名の異なる APK は上書きできません（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。
> 各リリースの SHA-256 を照合してから導入すると安全です。

## 主な機能

| カテゴリ | 機能 |
| --- | --- |
| 閲覧 | フォルダ一覧 / 画像グリッド / 画像ビューア（スワイプ・ピンチ・ダブルタップ・下へ引っ張って閉じる）。前後画像を先読みしてスワイプを滑らかにする |
| 整理 | お気に入り（フォルダ・画像）、タグ付けとタグ絞り込み、除外フォルダ、画像のゴミ箱移動（ビューアのメニュー / フォルダ一覧のメニュー / 複数フォルダを選んでまとめて移動。OS の確認ダイアログを経て端末のゴミ箱へ移す） |
| 更新 | 画像一覧を一番上でさらに下へ引っ張ると、そのフォルダだけを読み直す（アプリ全体の再スキャンはしない。空のフォルダでも操作でき、件数の変化を下部に短く表示） |
| 検索 | フォルダ名・ファイル名の絞り込み（大文字小文字を無視）。ヘッダー直下の 1 行バーで、一覧の表示領域を削らない。絞り込み中も詳細から戻ったときのスクロール位置を保つ |
| 移動 | ページスクラバー、高速スクローラー、ワンタップで先頭へ（フォルダ一覧・画像一覧）、ランダムジャンプ、前後フォルダ移動 |
| 再生 | スライドショー（1〜30秒から間隔を選択、ループ再生、画面タップで操作バーの出し入れ） |
| 表示 | 列数変更（1〜8列）、縦横別の列数、ピンチで列数変更（保存される）、常時ダーク |
| 並び順 | 画像一覧を名前順（自然順）・更新日時の新しい順・古い順から選択。**特定のフォルダだけ**別の並び順にできる |
| 継続性 | スクロール位置・閲覧位置の復元（オン/オフ可）、起動時の「前回の続き」カード |
| その他 | 画像の共有・情報表示、自然順ソート、没入型全画面、アプリ内ヘルプ（オフライン） |
| バックアップ | タグ・お気に入り・除外フォルダ・表示設定を JSON へ書き出し / 復元。保存先フォルダを決めれば起動時に自動で世代を残す（直近 5 世代）。OS の Auto Backup でも自動復元 |

## 動作環境

| 項目 | 内容 |
| --- | --- |
| 対応 OS | Android 10（API 29）以上 |
| 動作確認端末 | OPPO Reno13 A（CPH2699 / Android 16 / ColorOS 16.0.5） |
| 必要権限 | 写真と動画の閲覧（`READ_MEDIA_IMAGES` / Android 12 以前は `READ_EXTERNAL_STORAGE`） |
| ネットワーク | 不使用（完全オフライン） |
| 対応言語 | 日本語・英語（既定は端末の言語設定に追従） |

権限を拒否してもキャッシュ済みの一覧は表示され、案内バナーが出ます。

## 技術スタック

Kotlin · Jetpack Compose · Room · Coil · MediaStore · Coroutines/Flow

メタデータは Room、サムネイルはディスク、表示中と前後の画像は RAM に置きます。
元画像を丸ごと RAM に保持しない設計です。

## ビルド

Android SDK（compileSdk 36）と JDK 17 以上が必要です。

```bash
./gradlew :app:testDebugUnitTest   # 単体テスト
./gradlew :app:assembleDebug       # デバッグ APK
./gradlew :app:lintDebug           # lint
```

Windows では環境確認からテスト・ビルドまでスクリプトでまとめて実行できます。

```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-and-test.ps1
```

実機（OPPO Reno13 A）での導入・計測は `scripts\device.ps1` を使います。
詳細は [ビルド環境](docs/build-environment.md) / [スクリプト一覧](docs/scripts.md)。

## 品質

- **テスト:** Robolectric による Room DAO、移行、同期ポリシー、読み取り検証、ViewModel、純粋ロジック
- **CI:** push / pull request で単体テストと debug ビルドを自動実行
- **実機検証:** 画像 353,770 件・フォルダ 2,667 件（2026-11-16 計測）の環境で起動・復帰を確認。100往復の画面遷移は 350,955 件（2026-11-10 計測）で失敗 0
- **起動時間:** キャッシュありコールド起動 P50 1,847ms / P95 2,069ms（実機 20 回、2026-11-16 00:36 計測 / #106 完了時。35万枚規模。参考目標 200ms は未達）
  - 2026-11-16 10:25 の再計測では P50 **2,436ms** で、#106 完了時から約 590ms 悪化していた（原因は未特定のまま）
  - #110 で代表サムネイルの二重描画を解消し、同日 11:00 の再計測で P50 **2,277ms** まで戻した。**最新値は 2,277ms**（目標 1,000ms は未達）
- **他アプリとの比較（2026-12-13）:** 同じ端末（OPPO Reno13 A・約36万枚）で Google フォト 8.3.0 と標準フォト 16.50.42 を比較計測した。

  | 指標 | Pictobi | Google フォト | 標準フォト |
  | --- | --- | --- | --- |
  | コールド起動・最初のフレーム | **420ms** | 380ms | 3,564ms |
  | ウォーム起動 | **108ms** | 177ms | 161ms |
  | 起動後、描画が落ち着くまで | **1.27s** | 4.19s | 9.25s |
  | 画像を開く（描画完了まで） | **0.57s** | 4.43s | 2.80s |
  | スクロールのジャンク率 | 3.5–5.6% | **0.2–0.6%** | 0.4–1.2% |
  | メモリ（PSS） | **約 107MB** | 221–231MB | 268–282MB |
  | APK サイズ | **4.5MB** | 70.7MB | 342.6MB |

  スクロールのジャンク率だけは他 2 アプリに劣る（p90/p99 のフレーム時間は同程度）。
  計測条件・注意点は [性能計測](docs/benchmark.md) を参照。

**検証規模の基準:** 2026-11-16 計測時点で MediaStore 画像 **353,770 枚** / フォルダ **2,667**（`external_primary` と SD カード `eeff-78c9` の 2 ボリューム）。
フォルダ数は MediaStore の distinct `bucket_id` の数で、除外フォルダと読み取り不可の画像を差し引く前の値です。
計測日・条件の異なる過去の実測値は [実機検証](docs/device-verification.md) と [性能計測](docs/benchmark.md) に日付付きで残しています。

## 既知の制限

- SD カードの抜き差し・切断時の挙動は未検証
- 権限を拒否した状態ではキャッシュ表示のみ
- 画像の削除は「端末のゴミ箱への移動」として行う。実際に移動するかどうかは OS の確認ダイアログで決まり、アプリが確認を迂回することはない。端末に「ゴミ箱」があれば「ファイル」やギャラリーから復元でき、アプリは次回の自動同期（起動時・引っ張って更新）で一覧に戻す（ゴミ箱が無い端末では戻せず、残る期間も端末依存で本アプリは保証しない）。Android 11 以降が必要で、それより古い端末ではメニューを出さず案内のみ
- 端末の買い替えでお気に入り・タグは自動では引き継がれない →
  **メニューの「バックアップ」から JSON へ書き出して復元できます**
- 他機種での網羅的な動作保証はしない

## コントリビューション

Issue・Pull Request を歓迎します。

- バグ報告・要望は [Issues](https://github.com/tonbiattack/fastest-picture-viewer/issues) へ
- 変更は `main` から `feature/<topic>` / `fix/<topic>` の短命ブランチを切って PR を送ってください
- PR を出す前に `./gradlew :app:testDebugUnitTest :app:lintDebug` が通ることを確認してください
- 実機でしか確認できない項目は、確認した端末と結果を PR に書いてください

開発方針とブランチ運用は [AGENTS.md](AGENTS.md) にまとめています。

## ドキュメント

| ドキュメント | 内容 |
| --- | --- |
| [仕様書](docs/specification.md) | 機能要件・データ設計・受け入れ条件 |
| [実機検証](docs/device-verification.md) | 検証項目・実測値・未実施項目 |
| [性能計測](docs/benchmark.md) | 起動・復帰・スワイプの計測方法と実測値。他アプリとの比較を含む |
| [APK の導入・更新](docs/install-and-update.md) | インストールとトラブルシューティング |
| [リリース手順](docs/release.md) | 署名・タグ・GitHub Releases |
| [Google Play 公開手順](docs/play-release.md) | AAB・掲載・署名・リリース作業 |
| [Google Play 掲載情報](docs/store-listing.md) | 日本語の掲載文・データセーフティ原稿 |
| [Play Console 入力メモ](docs/play-console-inputs.md) | データセーフティ・権限・レーティングの回答集 |
| [署名鍵の運用](docs/signing-policy.md) | 鍵の作成・保管・バックアップ |
| [ビルド環境](docs/build-environment.md) | Windows 11 のセットアップ |
| [スクリプト](docs/scripts.md) | ビルド・実機操作・UI 補助 |
| [UX バックログ](docs/ux-backlog.md) | 採用・保留・不採用の判断 |
| [技術記事（下書き）](docs/technical-article-ja.md) | 技術スタック・設計・実装の解説。Qiita / Zenn 公開用の下書き |

## プライバシー

端末内の画像をオフラインで閲覧します。解析 SDK・広告・トラッキングは含みません。

Auto Backup は巨大な Room DB（実機で約 295MB）が上限を超えるため対象から除外しています。
代わりに、**再生成できないデータだけを小さな JSON に書き出して** Auto Backup の対象にしています。

| データ | バックアップ | 備考 |
| --- | --- | --- |
| 設定（列数・並び順・前回の続きなど） | 対象 | SharedPreferences |
| タグ・フォルダ/画像のお気に入り・除外フォルダ | 対象 | `files/auto_backup/auto_backup.json`（数十 KB） |
| 画像メタ情報（Room DB） | 対象外 | サイズ超過のため。再スキャンで作り直せる |
| 画像そのもの・サムネイル | 対象外 | 再生成できる |

機種変更や端末の初期化後、Google アカウントのバックアップから復元すると、
タグ・お気に入り・除外・設定が自動で戻ります。

**注意:**

- バックアップの実行時刻は OS が決めるため、アプリからは保証できません
- 復元は「控えはあるが、まだデータが無い」状態のときだけ行います
- **画像のお気に入りは端末ごとに URI が変わるため、復元しても紐付かないことがあります**
- 確実に残したい場合は、下記の手動バックアップも併用してください

### 手動バックアップ（推奨）

Auto Backup だけに頼らず、確実に残したい場合は JSON へ書き出してください。

1. フォルダ一覧のメニュー → **バックアップ**
2. **バックアップを書き出す** → 保存先を選ぶ
3. 復元するときは **バックアップから復元** → ファイルを選ぶ → 内容を確認して取り込む

新規利用時など DB がまだない場合は、起動時にも復元を案内します。**ファイルの検出や復元は自動では行いません。**
「バックアップを選ぶ」から画面を開き、ファイルを選んで内容を確認してください。「あとで」を選んだ場合も、メニューから復元できます。
再インストール・別端末では保存先を再選択する必要があります。通常の更新では案内を出しません。

- タグ・お気に入り（フォルダ/画像）・除外フォルダ・表示設定が入ります
- 写真そのもの、スクロール位置、「前回の続き」の履歴は含まれません
- タグ・お気に入り・除外は**追加マージ**ですが、表示設定はバックアップの値で上書きされます
- 復元先で画像 URI が変わると画像のお気に入りが元の画像を指せない場合があります

#### 書き出し忘れの防止

バックアップ画面に**最終書き出し日時**を表示します。一度も書き出していない場合はその旨を出します。

タグ・お気に入り・除外を変更したあと、前回の書き出しから 30 日経つと、フォルダ一覧に
控えめなバナーで書き出しを促します。**起動をブロックするダイアログは出しません。**
変更が無いときは催促しません。「あとで」を選ぶと 7 日間は出ません。
- 定期的に書き出し、PC やクラウドへ退避しておくと安全です

#### 保存先フォルダへの自動書き出し

バックアップ画面で**保存先フォルダ**を選ぶと、あとは自動で世代を残します（既定はオフ）。

1. バックアップ画面 → **保存先フォルダを選ぶ** → フォルダを選ぶ（クラウド同期フォルダも可）
2. 自動書き出しが有効になります。**アプリ起動時に 1 日 1 回**、前回から変更があるときだけ書き出します
3. 直近 **5 世代**（`pictobi-backup-yyyyMMdd-HHmmss.json`）を残し、それより古いものだけを整理します

- 画面の操作を待たせません。条件を満たさないときは何もせずに起動します
- 保存先の SD カードが抜けた・権限が切れたなどで書き出せないときは、**一度だけ通知**して自動書き出しを止めます。
  止まったあとは、バックアップ画面で有効にし直すまで再試行しません
- 本アプリが作った控え以外のファイルは消しません。失敗したときは途中のファイルを消し、既存の世代は壊しません
- 手動の「書き出す」「復元する」は従来どおり使えます

## ライセンス

[MIT License](LICENSE)

使用しているオープンソースライブラリ（いずれも Apache License 2.0）:
AndroidX、Jetpack Compose、Room、Kotlin Coroutines、Coil。

「最速」は本プロジェクトの設計方針です。同じ端末で他社ギャラリーアプリと比較計測した
結果と条件は [性能計測](docs/benchmark.md) にまとめています（2026-12-13 計測）。
