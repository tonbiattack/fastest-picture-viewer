# Play Console 入力メモ (v0.16.1 / versionCode 1601)

Google Play Console でそのまま入力・確認するための回答集 (Issue #121)。
実装と違う回答をしないこと。依存や権限を変えたら必ず見直す。

## 1. アプリ情報

| 項目 | 入力値 |
| --- | --- |
| アプリ名 | Pictobi |
| パッケージ名 | `com.tonbiattack.fastestpictureviewer` |
| 既定の言語 (en-US) | 英語。掲載文は [store-listing-en.md](store-listing-en.md) |
| 追加の言語 (ja-JP) | 日本語。掲載文は [store-listing.md](store-listing.md) |
| カテゴリ | 写真 (Photography) |
| 価格 | 無料 |
| 広告 | なし |
| アプリ内課金 | なし |
| 対応 OS | Android 10 (API 29) 以上 |
| プライバシーポリシー | https://tonbiattack.github.io/fastest-picture-viewer/privacy.html |
| 連絡先メール | **未設定（要入力）**。オーナーのメールアドレスを Play Console に入力する |
| アプリへのアクセス | アカウント・ログイン不要。すべての機能をログインなしで利用できる |

## 2. ストアの掲載情報

- 短い説明: 英語 75 文字 / 日本語 32 文字（上限 80）
- 詳しい説明: 英語 3,978 文字 / 日本語 1,777 文字（上限 4,000）
- リリースノート: 英語 192 文字 / 日本語 105 文字（上限 500）
- アイコン: `store/icon-512.png`
- フィーチャーグラフィック: `store/feature-graphic-1024x500.png`
- スクリーンショット: 英語は `store/screenshots-en/`、日本語は `store/screenshots/` の各 4 枚（1200x1920）
- スクリーンショットは合成画像のみ。実在の人物・個人写真は含まない

## 3. データ セーフティ

Play Console の「データ セーフティ」で次のとおり申告する。

| 質問 | 回答 |
| --- | --- |
| アプリはユーザーデータを収集または共有しますか | **いいえ** |
| データは暗号化されて転送されますか | 該当なし（転送しない） |
| ユーザーはデータの削除を要求できますか | 該当なし（収集しない） |
| 位置情報 | 収集しない |
| 個人情報 | 収集しない |
| 写真と動画 | 端末内でのみアクセス（`READ_MEDIA_IMAGES`）。外部送信なし |
| ファイルとドキュメント | 端末内でのみアクセス（バックアップ JSON の読み書き・SAF） |
| アプリのアクティビティ | 収集しない（解析 SDK なし） |
| アプリの情報とパフォーマンス | 収集しない（クラッシュ報告 SDK なし） |
| デバイスまたはその他の ID | 収集しない（広告 ID 不使用） |

根拠: アプリは `INTERNET` 権限を持たず、広告・解析・クラッシュ報告 SDK・アカウント登録がない。
写真の情報は端末内のデータベースにだけ保存する。バックアップ JSON は、利用者が選んだ
保存先へ書き出すだけで、アプリが外部へ送信しない。

### 権限の用途（`READ_MEDIA_IMAGES` の申請欄）

日本語:

```
端末に保存された写真を一覧・表示するための中核機能に使用します。
写真は端末内でのみ読み取り、外部へ送信しません。
アップロード・共有・解析は行いません。
```

English:

```
Pictobi is an offline, folder-based photo viewer. Photo access is used solely
to list and display photos stored on the user's device. Photos never leave the
device: the app has no network permission, no ads, no analytics, and no account.
The core functionality is browsing the user's own local photo library. Photos
are moved to the device's trash only after an explicit user action and the
Android confirmation dialog.
```

## 4. コンテンツレーティング

| 質問 | 回答 |
| --- | --- |
| 暴力 | なし |
| 性的な内容 | なし |
| 薬物・アルコール | なし |
| ギャンブル | なし |
| ユーザー間の交流 | なし |
| 位置情報の共有 | なし |
| デジタル購入 | なし |
| アプリ内広告 | なし |

想定レーティング: **3+（全年齢）**

## 5. 対象ユーザー

- 対象年齢: **18 歳以上**（写真管理アプリのため。子ども向けではない）
- 子ども向けアプリの指定: **いいえ**
- 広告: なし

## 6. リリース情報

| 項目 | 内容 |
| --- | --- |
| バージョン | 0.16.1 |
| versionCode | 1601 |
| 0.15.3 / 0.16.0 の扱い | Play には未アップロード。v0.16.1 が最新 |
| AAB | 署名済み。GitHub Actions の `Play AAB` ワークフロー (run 51269782381) で生成 |
| AAB の SHA-256 | `C0512C7A3FF3474ABAEFC4BE3B863B7050CEDD12EDA83DDE5F7908E4527903FB` |
| 前回のアップロード | 0.8.2 (versionCode 802) をクローズドテスト (alpha) へ 2026-12-11 にアップロード |
| アップロード先の候補 | クローズドテスト (alpha)。テスト参加者と配布リンクを維持する |
| ステータス | オーナーが内容を確認してから審査へ送信する |

## 7. アップロード後の確認

- [ ] Google Play のリリースノートと掲載文が、送付用パッケージの `listing/` の内容と一致している
- [ ] `versionCode 1601` が Play Console に表示される
- [ ] プライバシーポリシー URL が開く
- [ ] 内部テスト / クローズドテストのリンクから実機へインストールできる
- [ ] 起動・フォルダ一覧・画像表示・ゴミ箱への移動が動く
- [ ] 審査に出す前に、オーナーが連絡先メールを確認している
