# 35万枚の写真を待たせずに開く — MediaStore と Room で作る Android 画像ビューアの設計

> この記事は [Pictobi](https://github.com/tonbiattack/fastest-picture-viewer) の実装を、技術選定と設計判断に絞って解説するものです。
> 機能紹介ではなく「なぜそう作ったか」「どこで妥協したか」を、実コードと実測値で裏付けて書きます。
> 参照したコミット: [`005e492`](https://github.com/tonbiattack/fastest-picture-viewer/commit/005e492)

- 対象読者: Android アプリの設計・性能改善に関心のある方（MediaStore / Room / Compose の基礎知識があると読みやすい）
- 前提: 個人開発のアプリです。数値はすべて実機で測ったもので、測っていないものは「未計測」と書きます

## 1. 何を作ったか

Pictobi は、端末内の画像をフォルダ単位で閲覧する Android アプリです。

- ネットワーク権限を持たず、画像も閲覧履歴も端末外へ出しません（`app/src/main/AndroidManifest.xml`。宣言しているのは画像の読み取りと通知だけ）
- 広告・課金・アカウントなし。APK 直接配布と Google Play の両対応
- minSdk 29 / targetSdk 36、Kotlin + Jetpack Compose

性能の目標は「**大量の画像があっても、起動・復帰・戻る操作で一覧が消えない**」の 1 点に絞りました。35 万枚（353,770 枚 / 2,667 フォルダ、2026-11-16 計測時点）の実機で、次の値を記録しています。

| 指標 | Pictobi | Google フォト | OPPO 標準フォト |
| --- | --- | --- | --- |
| 起動後、描画が落ち着くまで（3 回中央値） | **1.27s** | 4.19s | 9.25s |
| メモリ（PSS） | **約 107MB** | 221–231MB | 268–282MB |

計測条件・生データは [docs/benchmark.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/benchmark.md) に残しています。この記事でも後半で数字の内訳を出します。

## 2. 技術スタック

依存は `gradle/libs.versions.toml` と `app/build.gradle.kts` に集約しています。

| 領域 | 採用 | バージョン | 採用理由（コード・記録で確認できるもの） |
| --- | --- | --- | --- |
| 言語 | Kotlin | 2.2.20 | — |
| UI | Jetpack Compose（BOM） | 2025.11.00 | `LazyVerticalGrid` と状態駆動の描画を軸にするため。`build.gradle.kts` で `buildFeatures { compose = true }` |
| 画面遷移 | navigation-compose | 2.9.7 | `ui/AppNavHost.kt` にルートと引数を集約 |
| 永続化 | Room（KSP） | 2.8.5 | メタ情報キャッシュの正本。`data/AppDatabase.kt` |
| 画像読み込み | Coil（coil-compose） | 2.7.0 | リクエスト単位でサイズ・精度・キャッシュキーを制御するため（後述） |
| 非同期 | kotlinx-coroutines | 1.11.0 | Flow 中心。ViewModel は `stateIn` で UI 状態に変換 |
| テスト | JUnit4 + Robolectric + coroutines-test | 4.17 / 1.11.0 | DAO とリポジトリは Robolectric で実 DB を開いて検証 |

DI フレームワーク（Hilt/Koin）は使っていません。`FastestPictureViewerApplication` が `AppContainer` を 1 回だけ生成し、`ViewModelProvider.Factory` で配る素朴な構成です（`app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/FastestPictureViewerApplication.kt:285`）。

> 記録が残っていない選定（例: なぜ Hilt を使わないか）は、この記事では推測で補いません。判断の根拠として残っているのは「依存を増やさず、起動時に何が生成されるかを追えるようにする」という設計上の一貫性までです。

## 3. 全体アーキテクチャ

パッケージは責務で 5 つに分かれています（ファイル数は 2026-12-18 時点）。

```
ui/         39 ファイル  画面・ViewModel・共通部品
repository/ 12 ファイル  MediaStore と DB の突き合わせ、業務ルール
data/       25 ファイル  Room エンティティ・DAO・MediaStore 走査
core/       10 ファイル  純粋なユーティリティ（キー生成・並び順・権限など）
perf/        7 ファイル  計測（debug ビルド限定）
```

データの流れは一方向です。**MediaStore は「入力」、Room は「正本」、UI は Room の Flow を購読するだけ**という形にしました。

```mermaid
flowchart LR
    MS[(MediaStore)] -->|走査・バッチ| SC[MediaStoreScanner]
    SC -->|既存行と突き合わせ| PL[PendingSyncPlanner]
    PL -->|upsert| DB[(Room)]
    DB -->|Flow| VM[ViewModel]
    VM -->|StateFlow| UI[Compose]
    UI -->|サムネイル要求| COIL[Coil]
    COIL -->|content:// URI| MS
```

この形にした理由は 2 つあります。

1. **起動時に MediaStore を待たない。** Room に前回の結果が残っていれば、走査が終わる前から一覧を出せる
2. **画面ごとに問い合わせを書かない。** 削除・移動・同期の反映を 1 か所（Repository）に集約できる

## 4. 設計の核 (1): キャッシュを真実の源にして「待たせない」

### 4.1 一覧を空にしない

同期の開始時に一覧をクリアすると、35 万枚の端末では「空の画面」が数秒続きます。Pictobi は同期中も既存の行を出したまま、差分だけを反映します。同期の状態は `SyncStatus`（実行中・初回走査か・メッセージ）として別の Flow で流し、一覧の Flow とは分離しています（`repository/GalleryRepositoryImpl.kt:866`）。

```kotlin
// 同期の開始時に一覧を消さない。状態だけを別に流す（GalleryRepositoryImpl.kt:866 付近）
_syncStatus.value = SyncStatus(
    isRunning = true,
    isInitialScan = isEmpty,
    syncMessage = null
)
```

### 4.2 フォルダ集計をキャッシュする

最初の実装では、起動のたびに 353,767 行をフォルダ単位に `GROUP BY` していました。実測では**この 1 本の SQL が起動時間の大半（約 3.7 秒）**を占めていました（[docs/benchmark.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/benchmark.md) 「起動の内訳」）。

そこで集計結果と代表サムネイルを `folder_summaries` / `folder_representatives` に保存し、起動時はそれを読むだけにしました。同期で内容が変わったときだけ作り直します（Issue #106）。結果、P50 は 3,067ms → 1,847ms に短縮しました。

### 4.3 「代表サムネイルが届いたら全件を作り直す」をやめる

集計キャッシュを入れても、起動時に同じ 2,667 件を**2 回描画**していました。`dataSource` が代表サムネイルを `onStart { emit(emptyList()) }` で空から始めていたためです。

代表サムネイルは一覧の見た目そのもので、集計と同じキャッシュから読むので到着時刻も近い。そこで `onStart` を外し、**必須の Flow に変えて 1 回だけ描画**するようにしました（Issue #110）。P50 は 2,436ms → 2,277ms。ただし効果は限定的で、残る時間の大半は「2,667 件のグリッドを初回に組む Compose のレイアウト」でした。

**現在値（35 万枚・実機 20 回）: P50 2,277ms / P95 2,549ms。** 目標の 1,000ms は未達です。

## 5. 設計の核 (2): 35 万枚を壊さず、速く同期する

### 5.1 世代番号でボリューム単位にスキップする

MediaStore には「そのボリュームの内容が変わるたびに増える」世代番号があります（`MediaStore.getGeneration`、API 30 以降）。前回と同じならそのボリュームは走査しません。

判定は純粋関数に切り出してあります（`repository/VolumeSyncPolicy.kt:27`）。

```kotlin
fun decide(
    isFullSync: Boolean,
    currentGeneration: Long?,
    storedGeneration: Long?
): VolumeScanKind {
    if (isFullSync) return VolumeScanKind.FULL
    if (currentGeneration == null || storedGeneration == null) {
        return VolumeScanKind.INCREMENTAL
    }
    return if (currentGeneration == storedGeneration) {
        VolumeScanKind.SKIP
    } else {
        VolumeScanKind.INCREMENTAL
    }
}
```

ポイントは「世代が変わったら全件走査」にしていないことです。写真を 1 枚追加するたびに 35 万件を走査すると遅すぎるので、通常は `DATE_MODIFIED` による差分走査にし、**削除の反映は手動更新と定期の全件走査に任せます**（コード内コメントに理由を明記）。

### 5.2 全件走査でも OOM しない

全件走査では 1 本のカーソルを開いたまま、500 件ずつ処理します（`data/MediaStoreScanner.kt:85`）。全件リストをメモリに載せないための分割です。

```kotlin
open suspend fun scanBatched(
    volumeName: String,
    modifiedAfterSec: Long? = null,
    batchSize: Int = DEFAULT_BATCH_SIZE,
    onBatch: suspend (List<ImageItem>) -> Unit
)
```

バッチごとに、既存行との差分（新規か更新か）を `PendingSyncPlanner` で判定し、`upsert` します。既存 ID の集合だけをメモリに保持し、走査中に見つかった ID をそこから除いていく——走査後に残った ID が「消えた可能性がある行」です（`repository/GalleryRepositoryImpl.kt:913-936`）。

### 5.3 誤削除しないためのガード

「消えた行を DB から削除する」処理は、写真そのものを消さなくても利用者には「写真が消えた」と見えます。そこで削除の可否を純粋関数 `DeletionGuard` に分離し、疑わしいときは削除しない方針にしました（`repository/DeletionGuard.kt:52`）。

```kotlin
const val MAX_DELETION_RATIO = 0.5   // 削除してよい割合の上限
const val MIN_COUNT_FOR_RATIO = 20   // 少件数では割合判定しない

// 1. 読めないボリュームは触らない（SD カードを抜いただけで全消しになるのを防ぐ）
if (!volumeReadable) return Decision.Rejected(Reason.VOLUME_UNREADABLE)
// 2. 0 件の走査は失敗とみなす（カーソルが null でも例外にならないため）
if (cachedCount > 0 && scannedCount == 0) return Decision.Rejected(Reason.EMPTY_SCAN)
// 3. 大量削除は一括削除か走査異常かを区別できない
if (deletionCount > 0 && cachedCount >= MIN_COUNT_FOR_RATIO &&
    deletionCount > cachedCount * MAX_DELETION_RATIO) {
    return Decision.Rejected(Reason.TOO_LARGE_RATIO)
}
```

見送った理由は利用者向けの文言リソースに変換して表示します（`messageRes`）。「削除しなかった」ことを黙って隠さないのも、この種のガードでは重要だと考えています。

## 6. 設計の核 (3): サムネイル描画を決定的にする

### 6.1 キャッシュキーに更新日時とサイズを含める

`content://` URI は、同じ URI のまま中身が変わることがあります。URI だけをキャッシュキーにすると、編集後の画像で古いサムネイルが出続けます。そこで `URI@更新日時@サイズ` をキーにしました（`core/image/GalleryImageRequests.kt:19`）。

```kotlin
fun forItem(item: ImageItem): String =
    "${item.uri}@${item.dateModifiedSec}@${item.size}"
```

フォルダ代表サムネイルも同じ考え方で、代表画像が削除・リネームされて別の画像に変わったら必ずキーが変わります（`forFolder`）。

### 6.2 サイズを固定し、先読みと表示で同じ設定を使う

ビューアのリクエストは、**表示領域のサイズを明示**して Coil に渡します（`core/image/GalleryImageRequests.kt:102`）。

```kotlin
ImageRequest.Builder(context)
    .data(uri)
    .memoryCacheKey(cacheKey)
    .diskCacheKey(cacheKey)
    .size(widthPx, heightPx)      // レイアウトから解決させない
    .scale(Scale.FIT)
    .precision(Precision.INEXACT) // 画面に合わせた縮小。原寸一致は要求しない
    .crossfade(false)             // スワイプ直後のフェード待ちを「もたつき」に見せない
    .build()
```

**先読みと表示で同じ設定を使う**ことが特に効きます。サイズや精度が違うと、先読みでメモリに載っていてもサイズ不一致で再デコードになり、スワイプが引っかかります。この理由はコードの KDoc に残しています。

### 6.3 キャッシュは画面表示分だけ

`ImageLoader` はメモリ 15%・ディスク 3% に制限しています（`FastestPictureViewerApplication.kt:386`）。サムネイル中心のアプリなので、元画像の複製は保存せず、Coil が縮小デコードした結果だけをキャッシュします。メモリ逼迫時（`onTrimMemory` の `TRIM_MEMORY_RUNNING_LOW` 以上）はメモリキャッシュだけを解放し、ディスクと Room は残します。

## 7. 設計の核 (4): 戻っても消えない

「詳細から戻ったら一覧の先頭に戻る」「アプリを切り替えたら一覧が空になる」は、大量画像のビューアで最もストレスになる挙動です。Pictobi は 3 層で位置を保持します。

1. **ViewModel の `SavedStateHandle`** — プロセスが再生成されても残る。フォルダキーとスクロール位置（`ImageGridViewModel.kt:183`, `:291`）
2. **Room のスクロール位置** — アプリを完全に終了しても残る。`onVisibleRangeChanged` で 500ms デバウンスして保存（`ImageGridViewModel.kt:476`, `:538`）
3. **画面遷移時の受け渡し** — ビューアから戻るとき、`previousBackStackEntry` の `SavedStateHandle` に「最後に見た画像 ID と位置」を書き、一覧側が読む（`ui/AppNavHost.kt:45-50`）

さらに「お気に入りのみ」「検索」で絞り込んでいる間は、**絞り込み中の見えていた範囲**（先頭・末尾インデックスと先頭項目 ID）をメモリに控えます。戻った画像が範囲内なら位置を動かさず、範囲外ならその画像が見える位置へ移動します。絞り込み条件が変わったときだけ先頭へ戻します（Issue #198）。

```kotlin
// 絞り込み中は「戻った画像が範囲内か」で挙動を変える（ImageGridViewModel.kt:610 付近）
scrollTarget.value = ImageGridScrollTarget(
    requestId = requestId,
    index = index,
    offsetPx = offsetPx
)
```

## 8. 代替案とトレードオフ

### 8.1 採用しなかったもの

| 案 | 不採用の理由（記録で確認できるもの） |
| --- | --- |
| Paging 3 | 一覧はフォルダ単位で閉じているため、フォルダ内の全件を Flow で購読する方が単純。ただし 1 フォルダに数万枚ある場合は別の検討が必要（未計測） |
| RecyclerView + Adapter | Compose の状態駆動を優先。FastScroller は自前実装（`ui/components/FastScroller.kt`） |
| 集計用の covering index | PC 実測で 208ms → 335ms と**悪化**。索引が大きくなりページ読み取りが増えた |
| `PRAGMA mmap_size = 256MB` | PC では 358ms → 197ms だが、実機では 2,809〜5,237ms で変化なし。295MB の DB が端末メモリに収まらない |
| 集計 SQL の LEFT JOIN 化 / GROUP BY の列追加 | 同等、または 1.7〜2.7 倍に悪化 |

効果が無かった案も [docs/benchmark.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/benchmark.md) に残しています。「推測で最適化しない」を徹底するためです。

### 8.2 制約

- **Scoped Storage**: アプリが任意のフォルダを削除することはできません。画像の削除・ゴミ箱移動は `MediaStore.createDeleteRequest` / `createTrashRequest` という OS の承認 UI 経由になります（Issue #195, #202）
- **部分アクセス**: Android 14 以降の「選択した写真のみ」許可では、見える写真だけが返ります。この状態を「写真が消えた」と誤認しないよう、削除判定とは別の扱いにしています
- **SD カード**: 未挿入時に「実体が無い」と判定しないよう、必ずマウント状態を確認してから整理します（`data/MediaStoreScanner.kt:34`）

## 9. 性能の実測

### 9.1 起動（35 万枚 / 実機 20 回 / キャッシュありコールド起動）

| 段階 | P50 |
| --- | --- |
| #98 完了時 | 3,067ms |
| #106 集計キャッシュ適用後 | 1,847ms |
| 再計測（悪化を確認） | 2,436ms |
| #110 二重描画の解消後（**現在値**） | **2,277ms** |

### 9.2 起動の内訳（集計キャッシュ導入前の実測）

| 区間 | 経過 |
| --- | --- |
| `app_oncreate_start` | 0ms |
| `db_open` | 96ms |
| `app_oncreate_end` | 124ms |
| `folder_summaries_start` | 950ms |
| `folder_summaries_emitted` | 4,682ms（集計クエリに約 3.7 秒） |
| `folder_list_drawn` | 5,214ms |

ボトルネックが 1 点（集計 SQL）だと分かったことで、集計キャッシュという正しい打ち手に進めました。**「どこが遅いか」を先に測る**のは、性能改善で最も費用対効果が高いと感じています。

### 9.3 他アプリとの比較

| 指標 | Pictobi | Google フォト | OPPO 標準フォト |
| --- | --- | --- | --- |
| 起動後、描画が落ち着くまで（3 回中央値） | **1.27s** | 4.19s | 9.25s |
| メモリ（PSS） | **約 107MB** | 221–231MB | 268–282MB |

「描画が落ち着くまで」は、サムネイルが概ね揃って操作しやすくなる時点の定義です。厳密な比較条件は [docs/benchmark.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/benchmark.md) の該当節を参照してください。

## 10. テスト戦略

単体テストは 81 ファイル（`app/src/test/kotlin`）。方針は「**判断を純粋関数に切り出して固定する**」です。

| 対象 | 例 |
| --- | --- |
| 純粋関数 | `DeletionGuardTest`（削除可否の境界）、`FolderRefreshPolicyTest`、`NaturalSortKeyTest`、`GalleryImageCacheKeysTest` |
| DAO / マイグレーション | `ImageItemDaoTest`、`FolderSummaryCacheMigrationTest`、`TagMigrationTest`（Robolectric で実 DB を開く） |
| ViewModel | `ImageGridViewModelTest`（絞り込み・スクロール保持）、`ImageViewerViewModelTest`（お気に入り・ゴミ箱） |
| リポジトリ | `GalleryRepositoryFolderRefreshTest`、`GalleryRepositoryDeletionTest`（Fake の Scanner / DAO） |

実機の入力が必要なもの（ピンチでの列数変更など）だけ instrumented test にしています（`app/src/androidTest` に 4 ファイル）。

CI は GitHub Actions で、単体テスト・`assembleDebug`・`lintDebug`（翻訳の欠落をエラー化）・`scripts/check-i18n.py`（11 ファイル / 320 文字列）を回しています。

## 11. 既知の課題

正直に書いておきます。

- **起動 1 秒は未達**（現在 P50 2,277ms）。残るコストは 2,667 件のグリッドの初回レイアウト。表示範囲に絞る案は未検証
- **復元した画像が自動同期で戻らない**（Issue #206）。ゴミ箱から戻すと MediaStore には同じ ID で戻るが、差分同期の対象にならず、全件再同期が必要
- **端末によってはゴミ箱から復元できない**。ColorOS のギャラリーは MediaStore のゴミ箱を表示しないため、実機確認で判明した（`docs/device-verification.md`）
- 実機は OPPO Reno13 A / Reno7 A のみで検証。他社端末での挙動は未確認

## 12. 学び

1. **測ってから直す。** 集計 SQL が 3.7 秒だと分かるまで、Application や Compose の初期化を疑って時間を使いました
2. **「消えない」は性能機能。** 一覧を空にしない・位置を復元するだけで、体感は大きく変わります
3. **危険な判断は純粋関数に閉じ込める。** 削除可否のような条件分岐は、テストで境界を固定できる形にする
4. **効果が無かった案も残す。** 次の自分（や他の人）が同じ実験を繰り返さずに済みます

## 13. リンク

- リポジトリ: <https://github.com/tonbiattack/fastest-picture-viewer>
- 性能計測の詳細: [docs/benchmark.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/benchmark.md)
- 仕様（機能要求と設計方針）: [docs/specification.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/specification.md)
- 実機検証の記録: [docs/device-verification.md](https://github.com/tonbiattack/fastest-picture-viewer/blob/main/docs/device-verification.md)

---

タグ案: `Android` `Kotlin` `JetpackCompose` `Room` `MediaStore` `パフォーマンス` `個人開発`
