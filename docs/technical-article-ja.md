# 35万枚の画像を扱うAndroidビューアで、一覧のキャッシュと同期を分ける

## はじめに

Androidの画像一覧では、画像そのものを表示する前にも、端末内のメディアを列挙してフォルダごとに集計する処理があります。画像が増えると、この集計を起動のたびに待つだけでも、一覧が表示されるまで時間がかかります。

[Pictobi](https://github.com/tonbiattack/fastest-picture-viewer)は、大量の画像をフォルダ単位で閲覧するためのAndroidアプリです。この記事では、一覧用の集計キャッシュ、MediaStoreとの差分同期、読み取りに失敗したときの削除判定、画像の先読みを扱います。速さだけでなく、古い一覧や誤った削除をどう扱うかも説明します。

対象とする実装は[コミット `3ff76f0`](https://github.com/tonbiattack/fastest-picture-viewer/tree/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e)です。紹介する数値は特定の端末と時点で記録されたもので、このコミットの性能を新たに測定した結果ではありません。

## 技術スタックとデータの流れ

アプリの画面はJetpack Compose、画像メタデータの保存はRoom、画像の読み込みはCoilを使っています。MediaStoreから画像のURIや更新日時などを取得し、CoroutinesとFlowを使って同期と画面への通知を行います。Android 10以降を対象とします。

| 役割 | 実装 | 主な責務 |
| --- | --- | --- |
| OSの画像一覧 | MediaStore | ボリュームごとの画像メタデータを列挙する |
| 同期 | `MediaStoreScanner`、`GalleryRepositoryImpl` | 一覧を走査し、Roomの行を更新する |
| 永続化 | Room | 画像メタデータとフォルダ集計を保存する |
| UI | Kotlin、Jetpack Compose、Flow | 保存済みの一覧を購読して表示する |
| 画像読み込み | Coil 2.7.0 | 表示サイズに合わせた読み込みとメモリキャッシュを扱う |

依存関係と対象OSは[バージョン定義](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/gradle/libs.versions.toml)と[ビルド設定](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/build.gradle.kts)で確認できます。ComposeやRoomを選んだ経緯については比較記録を確認できていないため、採用理由を断定しません。

```mermaid
flowchart LR
    MediaStore[MediaStore] -->|メタデータの走査| Scanner[MediaStoreScanner]
    Scanner -->|バッチ単位| Repository[GalleryRepositoryImpl]
    Repository -->|画像情報の更新| Images[(Roomの画像情報)]
    Images -->|集計と代表画像| Summary[(Roomの一覧キャッシュ)]
    Summary -->|Flowで購読| UI[Composeの一覧]
    Images -. キャッシュ未作成・無効時の集計 .-> UI
    UI -->|URIと表示サイズ| Coil[Coil]
    Coil -->|画像データの取得| MediaStore
```

一覧用のキャッシュと、画像読み込み用のキャッシュは別物です。前者はフォルダ名や件数などの集計結果で、後者は画像を表示するためのものです。

## フォルダ集計を保存し、無効なら元データから読み直す

画像情報から毎回フォルダ件数と代表画像を集計する代わりに、集計結果をRoomのテーブルに保存します。次回、キャッシュが有効ならフォルダ数に応じた一覧を読み、未作成または無効なら元の画像テーブルから集計します。

[フォルダ一覧の購読処理](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/repository/GalleryRepositoryImpl.kt#L137-L171)を簡略化すると、次のような分岐です。

```kotlin
summaryCacheDao.observeState().flatMapLatest { state ->
    if (isFolderSummaryCacheReady(state)) {
        summaryCacheDao.observeSummaries()
    } else {
        imageDao.observeFolderSummaries()
    }
}
```

上のコードは条件分岐を示すため、実際の行型への変換を省略しています。キャッシュの再作成では、集計元の読み取りから保存までをトランザクションでまとめます。再作成中の一部だけ新しい結果を公開しないためです。[キャッシュの保存処理](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/data/FolderSummaryCacheDao.kt#L62-L89)と[再作成処理](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/repository/GalleryRepositoryImpl.kt#L173-L218)に実装があります。

キャッシュを使うなら、元データの変更を見落とさないことも必要です。画像、除外フォルダ、読み取り不可画像のテーブルに対する変更では、SQLiteのトリガーでキャッシュの状態を無効にしています。無効化された場合は、再作成されるまで元の集計へ戻ります。[整合性の修正PR](https://github.com/tonbiattack/fastest-picture-viewer/pull/116)と[トリガーの実装](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/data/AppDatabase.kt#L155-L179)を参照してください。

この方式は、表示に必要な集計を保存する分、書き込みと再作成のコストが増えます。初回や無効化後に元データを集計する時間はなくなりません。

### 過去の計測では何が変わったか

[計測記録](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/docs/benchmark.md#L163-L185)では、OPPO Reno13 A、Android 16、画像353,767枚・2,667フォルダの環境で、プロセス停止後の起動からフォルダ一覧の初回フレームまでを計測しています。各20回の記録です。

| 当時の変更 | P50 | P95 |
| --- | ---: | ---: |
| 集計キャッシュ導入前 | 3,067ms | 3,272ms |
| 集計キャッシュ導入後 | 1,847ms | 2,069ms |

これは2026年11月16日の[キャッシュ導入時の比較](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/docs/benchmark.md#L233-L260)です。初回フレームは全サムネイルの読み込み完了を意味しません。また、後の変更や再計測で値は変わっているため、現在値や他端末での保証として扱えません。起動時の集計を待たない設計を選ぶ根拠になった、当時の結果です。

## 差分走査と完全走査を分ける

画像が追加されるたびに全件走査すると、大量の画像を持つ端末では負荷が大きくなります。Pictobiはボリュームの世代番号と同期状態から、全件走査、更新日時による差分走査、走査の省略を選びます。

[走査種別の判定](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/repository/VolumeSyncPolicy.kt#L25-L41)は次のとおりです。

```kotlin
if (isFullSync) return VolumeScanKind.FULL
if (currentGeneration == null || storedGeneration == null) {
    return VolumeScanKind.INCREMENTAL
}
return if (currentGeneration == storedGeneration) {
    VolumeScanKind.SKIP
} else {
    VolumeScanKind.INCREMENTAL
}
```

手動の完全同期、DBが空の初回同期、定期的な完全走査では全件を対象にします。通常時、世代番号が変わらなければ省略し、変わった場合や取得できない場合は差分走査します。Android 10では世代番号を取得できないため、差分走査へフォールバックします。

[スキャナー](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/data/MediaStoreScanner.kt#L78-L103)はカーソルを一つ開き、既定で500件ずつ処理に渡します。画像のメタデータを全件リストとして保持しないための方式です。ただし、完全走査で削除判定を行うときは、残存確認のために既存IDの集合をメモリに保持します。全体のメモリ使用量が500件分に固定されるわけではありません。

差分走査は追加・更新を反映しますが、走査結果に現れない削除までは確定できません。そのため、削除の反映は完全走査が担います。これは更新を軽くする代わりに、削除が一覧へ反映されるまで時間差を許容する設計です。[同期処理](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/repository/GalleryRepositoryImpl.kt#L855-L1000)で流れを確認できます。

## 走査できなかったことと、画像が消えたことを分ける

全件走査で画像が見つからなかった場合でも、すぐにRoomから一覧を消すとは限りません。MediaStoreのカーソルが取得できない場合と、実際に画像がなくなった場合を、走査件数だけでは区別できないためです。

[DeletionGuard](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/repository/DeletionGuard.kt#L35-L75)は、ボリュームが読めない場合や、キャッシュがあるのに走査が0件だった場合に削除を見送ります。また、キャッシュが20件以上あり、削除候補が50%を超える場合も見送ります。ちょうど50%はこの割合条件では拒否しません。

ここで扱う削除は、画像ファイルではなくRoomに保存した一覧の行です。それでも行が消えると利用者には写真が消えたように見えます。一方、この安全策では、利用者が実際に多数の画像を削除した場合も一覧への反映が遅れることがあります。実ファイルの削除とキャッシュの整理を混同せず、削除を見送った理由を画面へ伝える設計にしています。

[単体テスト](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/test/kotlin/com/tonbiattack/fastestpictureviewer/repository/DeletionGuardTest.kt)では、0件、読み取り不能、大量削除、50%ちょうどなどを確認しています。テストがあることと、SDカードの抜き差しを実機で網羅的に確認したことは別です。今回の原稿作成では新たな実機操作をしていません。

## 先読みと表示で同じ画像リクエストを使う

画像ビューアでは、前後の画像を先読みします。先読みと表示で要求サイズや精度が違うと、メモリに画像があっても再デコードが必要になる場合があります。そこで、どちらも同じ[ビューア用リクエスト](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/core/image/GalleryImageRequests.kt#L88-L126)を使います。

```kotlin
ImageRequest.Builder(context)
    .data(uri)
    .memoryCacheKey(cacheKey)
    .size(widthPx, heightPx)
    .scale(Scale.FIT)
    .precision(Precision.INEXACT)
    .crossfade(false)
    .build()
```

抜粋では計測用の設定などを省略しています。キャッシュキーにはURIに加えて更新日時とサイズを含め、同じURIの画像が更新された場合にもキーが変わるようにしています。ただし、日時とサイズが変わらない更新まで検出できる保証ではありません。[先読み処理](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/ui/viewer/ImageViewerScreen.kt#L309-L350)はページや表示サイズが変わると前の処理をキャンセルし、不要な先読みを溜めないようにしています。

ディスクキャッシュを設定していても、対象の画像に使われているとは限りません。2026年12月14日の[調査記録](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/docs/benchmark.md#L776-L805)では、Coil 2.7.0の`content://`経路は設定したディスクキャッシュを使わず、実機でもキャッシュ領域への画像の保存を確認できませんでした。この結果は当時の実装と計測条件に限ります。メモリから外れた画像を再表示するときの読み込みコストは残ります。

## テストと検証の範囲

判定と表示の境界ごとに、異なる種類の確認が必要です。

- [走査ポリシーの単体テスト](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/test/kotlin/com/tonbiattack/fastestpictureviewer/repository/VolumeSyncPolicyTest.kt)では、世代番号と完全同期の組み合わせを確認します。
- [キャッシュ整合性のテスト](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/app/src/test/kotlin/com/tonbiattack/fastestpictureviewer/repository/FolderCacheConsistencyTest.kt)などでは、元データの変更と一覧の関係を確認します。
- 実端末のMediaStore、ストレージ、描画時間は単体テストだけでは分かりません。[計測手順と制約](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/docs/benchmark.md)を使い、端末・画像数・ビルド・測定区間を記録して比較します。

実装の確認先としては、[集計キャッシュの導入PR](https://github.com/tonbiattack/fastest-picture-viewer/pull/107)、[整合性の修正PR](https://github.com/tonbiattack/fastest-picture-viewer/pull/116)、[画像読み込みの計測PR](https://github.com/tonbiattack/fastest-picture-viewer/pull/193)も参考になります。テストの存在や過去の実機記録は、今回の原稿作成時にテストや実機計測を再実行したことを意味しません。

## まとめ

大量画像を扱うときは、画像を速く描画するだけでなく、一覧を作るまでの集計や同期も待ち時間になります。Pictobiではフォルダ集計を保存し、変更時は無効化して元データへ戻ることで、速度と整合性の両方を扱っています。

差分走査は毎回の処理を軽くしますが、削除反映には完全走査が必要です。さらに、走査の失敗を画像の消失と取り違えないよう、削除判定を別に設けています。実際の性能はキャッシュの状態、端末、画像数、測定区間で変わるため、計測結果と実装の適用範囲を分けて読む必要があります。

## 参考資料

- [Pictobiリポジトリ（参照コミット）](https://github.com/tonbiattack/fastest-picture-viewer/tree/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e)
- [性能計測と実機検証の記録](https://github.com/tonbiattack/fastest-picture-viewer/blob/3ff76f017152a1f563dfa6cfa6e6671a4b931a3e/docs/benchmark.md)
- 想定タグ: `Android`、`Kotlin`、`JetpackCompose`、`Room`、`MediaStore`
