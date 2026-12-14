# 性能計測（ベンチマーク）

起動・復帰・フォルダ遷移を同じ条件で繰り返し測り、P50（中央値）と P95 を残す。
「速くなった気がする」ではなく、数値で判断するための仕組み（Issue #99）。

## 1. 何を測るか

| シナリオ | 内容 | 主指標 |
| --- | --- | --- |
| `cold` | プロセス停止 → 起動 → フォルダ一覧が描画されるまで | 初回フレームまでの時間 |
| `warm` | ホームへ戻る → 復帰 → 一覧が再描画されるまで | 復帰からの時間 |
| `navigation` | フォルダ一覧 → グリッド（先頭フレームまで） | アプリ側の区間ログ |
| `scroll` | 一覧・グリッドを 8 回スワイプしたときのフレーム時間 | `dumpsys gfxinfo` の P50/P90/P95、Janky% |
| `search` | 検索文字を 1 文字入れて結果が絞られるまで | アプリ側の区間ログ |

**「一覧が操作可能になった時点」を初回フレームの描画と定義する。**
サムネイルが全部読み終わる時刻とは別物なので、混同しない。

## 2. 使い方

```powershell
# 5シナリオを 10 回ずつ
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Scenario all

# コールド起動だけ 20 回
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Scenario cold -Runs 20

# スクロールだけ、スワイプ 12 回ぶん
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Scenario scroll -ScrollSwipes 12

# 機能を止めた比較用ビルド（Issue #112 の切り分け）
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 `
  -Package com.tonbiattack.fastestpictureviewer.bench `
  -Activity com.tonbiattack.fastestpictureviewer.MainActivity `
  -DisabledFeatures validation,mediaObserver

# 前回結果と比較（5% 以上の悪化を「回帰」として表示）
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Baseline captures\perf\20261115-174416.json

# 端末が複数あるとき
powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Serial <serial>
```

主な引数:

| 引数 | 既定 | 意味 |
| --- | --- | --- |
| `-Scenario` | `all` | `cold` / `warm` / `navigation` / `scroll` / `search` / `all` |
| `-Runs` | `10` | 試行回数 |
| `-TargetMs` | `1000` | コールド起動の目標（P50 で判定） |
| `-Baseline` | なし | 比較する前回の JSON |
| `-OutputDir` | `captures\perf` | 出力先 |
| `-ScrollSwipes` | `8` | `scroll` で 1 回あたりに流すスワイプ数 |
| `-Package` / `-Activity` | 本番の applicationId / `.MainActivity` | 計測対象。別 applicationId のビルドを測るときは `-Activity` に**完全修飾名**を渡す（省略形 `/.MainActivity` は別パッケージでは解決できない） |
| `-DisabledFeatures` | なし | 省略時はアプリのログ（`perf_disabled=`）から自動判定する |

出力は `captures\perf\<timestamp>.json`（集計）と `.csv`（1 行 1 試行）。
`captures/` は `.gitignore` 済みで、リポジトリには入らない。

## 3. 前提

- 端末が USB デバッグで接続され、Pictobi がインストール済み
- 画像の閲覧権限を許可済みで、初回スキャンが完了している
- 計測用のビルドが入っていること
  - **debug は既定で計測ログ有効**
  - release で測る場合は `-Pfpv.perfTrace=true` を付けてビルドする
  - 通常配布の release は無効（オーバーヘッドをゼロにするため）
  - **性能を比べるときは debug を使わない**（R8 が効かない）。`scripts\build-bench-apk.ps1` で
    「R8 有効・計測ログ有効・別パッケージ・debug 鍵」のビルドを作る（後述の #112 節）

## 4. 計測の仕組み

### アプリ側

`FPV-Startup` タグで logcat に区間を出す。時刻は `SystemClock.elapsedRealtime` 基準。

```
mark=app_oncreate_start at=0
mark=db_open at=77
mark=repository_ready at=83
mark=app_oncreate_end at=92
mark=folder_list_ready at=912
mark=folder_list_drawn at=941
span=app_oncreate_start>folder_list_drawn ms=941
```

- `mark=... at=N` … プロセス内の基準時刻からの経過
- `span=A>B ms=N` … 区間の所要時間

シナリオごとに使う区間:

| シナリオ | 区間 | 意味 |
| --- | --- | --- |
| cold | `app_oncreate_start` → `folder_list_drawn` | 起動〜一覧の初回フレーム |
| warm | `resume_start` → `folder_list_resumed` | 復帰〜一覧の再描画 |
| navigation | `grid_open` → `grid_first_frame` | フォルダをタップしてからグリッドの初回フレーム |
| search | `search_input` → `search_ready` | 検索文字の入力から結果の絞り込みまで |

起動時には `perf_disabled=` も 1 行出す（`BuildConfig.DISABLED_FEATURES` の内容）。
どの機能を止めたビルドかを取り違えないための目印で、通常ビルドでは空になる。

`Process.getStartElapsedRealtime` は端末によって 0 を返すため使わない（エミュレータで確認）。
代わりに `SystemClock.elapsedRealtime` を使い、最初の計測点を基準にしている。

### PC 側

`scripts\benchmark.ps1` が次を行う。

1. 端末アニメーションを 0 にして揺らぎを減らす（終了時に元へ戻す）
2. `am force-stop` → `am start -W` を繰り返す
3. logcat から区間を取り出し、取れなければ `am` の値で代替（`source` 列に記録）
4. P50/P95 を計算して JSON/CSV に保存する

集計ロジックはアプリ側の `BenchmarkStats` と同じ定義で、
CI では `BenchmarkStatsTest` が検証する。

## 5. 結果の読み方

```json
{
  "scenario": "cold_start",
  "runs": 10,
  "validRuns": 10,
  "min": 676,
  "max": 736,
  "p50": 704,
  "p95": 736
}
```

- `validRuns` が `runs` より少ない場合、計測に失敗した試行がある（`failedRuns`）
- P50 で目標達成を判定する。P95 は「たまに遅い」を見るため
- `comparison` は 5% 未満の差をノイズとして扱う（端末の状態で容易に動くため）

中央値は**実測値の中から選ぶ**（偶数件でも平均しない）。
「250ms」のような実在しない値を報告しないため。

## 6. 注意

- **実機の計測は、対応端末が接続された環境でしかできない。** GitHub Actions では実行しない
- 端末の状態（温度・他アプリ・空き容量）で値が動く。比較するときは条件を揃える
- 自動操作は force-stop とタップのみで、写真やアプリデータを削除しない
- 端末側に作るファイルは無い（スクリーンショットも撮らない）
- **検証規模（画像枚数・フォルダ数）を更新したら、README と docs の数字を同じ変更で揃える。**
  実数には必ず計測日を併記し、過去の計測記録は日付付きの履歴として残す（書き換えない）

## 7. 検証済みの範囲

エミュレータ（Android 16 / API 36）で 3 シナリオとも動作を確認した。

| シナリオ | 確認できたこと |
| --- | --- |
| cold | 区間ログから初回フレームを取得、P50/P95 を算出 |
| warm | 復帰の区間を取得 |
| navigation | タップからグリッドの初回フレームまでをアプリ側の区間ログで取得 |
| scroll | `dumpsys gfxinfo` から P50/P90/P95 と Janky% を取得（一覧・グリッド） |
| search | 検索入力から結果反映までを区間ログで取得 |
| ベースライン比較 | 改善/回帰の判定を出力 |

**OPPO Reno13 A（35万枚）でのベースラインは、当初は未取得だった。** 実機テストを行わない方針だったため。
その後 Issue #98 / #106 で実機計測を実施し、下記の値を取得している（2026-11-15〜16 計測）。

### 実測（OPPO Reno13 A / MediaStore 353,767 枚 / 2,667 フォルダ / 2026-11-15〜16 計測）

Issue #98 で実機計測を行った。条件は次のとおり。

- 端末: OPPO Reno13 A（CPH2699 / Android 16）、写真の閲覧権限を許可済み
- `am force-stop` → `am start` を 20 回。アニメーションスケールは 0
- 指標: `app_oncreate_start`（プロセス内の最初の計測点）から `folder_list_drawn`
  （フォルダ一覧の初回フレーム）まで

> この節の 353,767 枚 / 2,667 フォルダは **#98 計測時点（2026-11-15〜16）** の値で、当時の記録として残す。
> 現在の検証規模の基準は README の「検証規模の基準」を参照（2026-11-16 計測で 353,770 枚 / 2,667 フォルダ）。
>
> 計測日時（`captures/perf/` の JSON の `generatedAt`、JST）:
> 改善前 `20261115-232313.json`（2026-11-15 23:23）/ 改善後 `20261116-000827.json`（2026-11-16 00:08）。
> 改善前と改善後で日付をまたいでいるため、この節は「2026-11-15〜16 計測」と表記する。

| 指標 | 改善前 | 改善後 |
| --- | --- | --- |
| P50 | 4,582ms | **3,067ms**（-33%） |
| P95 | 6,466ms | **3,272ms**（-49%） |
| 最短 / 最長 | 3,453 / 9,981ms | 2,637 / 4,248ms |

**目標の 1,000ms は未達。** ただし P95 がほぼ半減し、ばらつきも縮んだ。

### 起動の内訳（改善後・1 回の実測）

| 区間 | 経過 | 差分 |
| --- | --- | --- |
| `app_oncreate_start` | 0ms | — |
| `db_open` | 96ms | DB を開くまで 96ms |
| `app_oncreate_end` | 124ms | Application 初期化 124ms |
| `set_content` | 461ms | Activity から Compose 開始まで 461ms |
| `folder_list_vm_created` | 597ms | ViewModel 生成まで |
| `folder_summaries_start` | 950ms | 集計クエリの実行開始 |
| `folder_summaries_emitted` | 4,682ms | **集計クエリに約 3.7 秒** |
| `folder_list_drawn` | 5,214ms | 初回フレーム |

**ボトルネックは 1 点。** 353,767 行をフォルダ単位に集計する 1 本の SQL が
起動時間の大半を占める。それ以外（Application・Compose・ViewModel 生成）は
合計 600ms 未満で、すでに十分速い。

### 何を変えたか

| 変更 | 効果 |
| --- | --- |
| 除外フォルダ監視に `distinctUntilChanged` を追加 | 集計クエリの**二重実行**を解消。`map { Unit }` + `onStart` で Unit が 2 回流れ、`flatMapLatest` が 35 万行の集計を 2 回走らせていた（実機で約 2 秒の悪化） |
| 初回フレーム描画まで自動同期を遅らせる | MediaStore の全走査がディスクを占有し、集計クエリを待たせていた。描画後に回して P50 が約 1.5 秒短縮 |

### 試して効果が無かったもの（記録）

| 案 | 結果 |
| --- | --- |
| 集計用の covering index（`folderKey, dateModifiedSec, volumeName, relativePath`） | PC 実測で 208ms → 335ms と**悪化**。索引が大きくなりページ読み取りが増える |
| `PRAGMA mmap_size = 256MB` | PC では 358ms → 197ms と改善したが、**実機では 2,809〜5,237ms で変化なし**。295MB の DB が端末メモリに収まらない |
| `PRAGMA cache_size` を増やす | PC 実測で 241ms → 252〜320ms。効果なし |
| 集計 SQL を LEFT JOIN に書き換え | 同等（259〜317ms）。改善なし |
| 集計 SQL の GROUP BY に volumeName/relativePath を追加 | 1.7〜2.7 倍に悪化 |

### 残る課題

集計クエリ 1 本が 3.7 秒かかる問題は未解決。1,000ms を目指すには、
起動時にこのクエリを待たない設計が必要になる。候補は次のとおり。

1. **集計結果をディスクにキャッシュする。** 同期で件数が変わったときだけ更新し、
   起動時はキャッシュを即表示する（stale-while-revalidate の方針と一致）
2. フォルダ集計を別テーブルに持つ（同期時に更新）。読み出しは行数分の単純 SELECT になる
3. 集計クエリ自体の分割（フォルダ数を数える軽いクエリ → 残りを後追い）

いずれも DB スキーマか保存形式の変更を伴うため、別 Issue で扱う。

### 集計キャッシュの導入（Issue #106）

> #114 の変更後は、画像・除外設定・読み取り不可状態の変更でキャッシュを無効化する。
> 再作成されるまで元データの集計に戻るため、下記の値は変更後の性能を示さない。
> 35 万枚環境での書き込み負荷や再作成時の待ち時間は未計測。

候補 1 を実装した。集計結果と代表サムネイルを `folder_summaries` /
`folder_representatives` に保存し、起動時はそれを読む。同期で内容が変わったときだけ
作り直す。DB は v10 へ移行（テーブル 3 つ追加、既存データは変更しない）。

| 指標 | #98 完了時 | #106 適用後 |
| --- | --- | --- |
| P50 | 3,067ms | **1,847ms**（-40%） |
| P95 | 3,272ms | **2,069ms**（-37%） |
| 最短 / 最長 | 2,637 / 4,248ms | 1,746 / 2,153ms |

計測条件: **キャッシュありコールド起動 / 実機 20 回 / 2026-11-16 00:36 計測（#106 完了時）**。
`am force-stop` → `am start` を 20 回繰り返し、`app_oncreate_start` から `folder_list_drawn` までを測った値。
計測ファイルは `captures/perf/20261116-003638.json`（`imageCount: 353767` / 20 回）。
README の「起動時間」も同じ計測の P50 / P95 を載せている。

> **この 1,847ms は「現在の起動時間」ではない。** 2026-11-16 10:25 に同じ条件で測り直したところ
> P50 は **2,436ms**（`captures/perf/20261116-102504.json` / 353,770 枚 / 20 回）で、
> #106 完了時から約 590ms 悪化していた。原因は未特定のまま。
>
> #110 で代表サムネイルの二重描画を解消した結果、同日 11:00 の再計測で
> P50 **2,277ms**（`captures/perf/20261116-110007.json` / 353,770 枚 / 20 回）まで戻した。
> **現在値を引用するときはこの 2,277ms を使う。** 目標 1,000ms は未達。

### #110: 代表サムネイルの二重描画を解消する

起動の内訳を区間計測で追うと、**同じ 2,667 件を 2 回描画していた**ことが分かった。

`dataSource` は代表サムネイルを `onStart { emit(emptyList()) }` で空リストから始めていた。
そのため次の順で 2 回、全件の `FolderUiModel` 構築と初回レイアウトが走っていた。

1. 集計だけ届いた時点 → 代表が空のまま 2,667 件を描画
2. 代表が届いた時点 → 全件を作り直して再度描画（実測 約 1.2 秒）

代表サムネイルは一覧の見た目そのもので、集計と同じキャッシュから読むため到着時刻も近い。
そこで `onStart` を外して**必須の Flow に変え**、代表が揃ってから 1 回だけ描画するようにした。
お気に入り・最近閲覧・タグは骨格に不要なので、従来どおり到着を待たない。

| 指標 | 変更前 | 変更後 |
| --- | --- | --- |
| P50 | 2,436ms | **2,277ms**（-6.5%） |
| P95 | 2,661ms | **2,549ms** |
| 最短 / 最長 | 2,257 / 3,115ms | 2,177 / 2,583ms |

計測条件: キャッシュありコールド起動 / 実機 20 回 / 2026-11-16 10:25（変更前）と 11:00（変更後）。
`captures/perf/20261116-102504.json` と `captures/perf/20261116-110007.json`。

**効果は限定的だった。** 二重描画は解消したが、残る時間の大半は
初回フレームの Compose レイアウト（`folder_list_ready` → `folder_list_drawn` で約 1 秒）が占める。
2,667 件のグリッドを初回に組むコストそのものが支配的で、目標 1,000ms には届いていない。

**試して効果が無かったもの（記録）:**

| 案 | 結果 |
| --- | --- |
| `toUiModels` を `withContext(Dispatchers.Default)` へ移動 | 600ms に悪化し、`data_source_combined` が二重発行された |
| 合成全体に `flowOn(Dispatchers.Default)` | P50 2,350ms。メインスレッドの占有は減るが初回フレームは短縮せず |
| セルの `SimpleDateFormat` を ThreadLocal で使い回す | P50 2,348ms。効果は誤差範囲 |

これらは「効果が無かった」ことも含めて残す。推測で最適化しない方針のため、
次に着手するなら「初回に構築する `FolderUiModel` の件数を表示範囲＋数画面分に絞る」を検証する。

起点（4,582ms）からは **P50 で 60% 削減**。

起動の内訳（キャッシュ利用時）:

| 区間 | 経過 | 差分 |
| --- | --- | --- |
| `app_oncreate_end` | 139ms | Application 初期化 |
| `set_content` | 439〜486ms | Compose の初期化 |
| `folder_summaries_subscribed` | 886ms | キャッシュの購読開始 |
| `data_source_combined` | 1,338ms | 5 つの Flow が揃うまで |
| `folder_list_ready` | 1,450ms | UI モデル構築 |
| `folder_list_drawn` | 2,168ms | 初回フレーム |

**キャッシュ導入で集計クエリ（3.7 秒）は起動経路から消えた。** 残るのは
Compose の初期化（約 440ms）と、5 つの Flow を合成する区間（約 450ms）。

#### 初回だけは遅い（想定どおり）

移行直後・初回起動はキャッシュが無いため、従来どおり集計クエリを実行してから
保存する。実測で 9,769ms（集計 8,947ms + キャッシュ作成 3,455ms が重なる）。
2 回目以降は 2,469ms になり、以降は 1,800〜2,200ms で安定する。

#### さらに縮める場合

- **代表サムネイルのキャッシュは効果が無かった。** 実装はしたが、P50 は
  1,847ms → 1,902ms で誤差の範囲。`representatives_start` の区間が
  もともと短く、ボトルネックではなかった
- 5 つの Flow を合成する区間（約 450ms）を削るには、フォルダ一覧に不要な
  クエリ（タグ・最近閲覧・お気に入り）を遅延させる必要がある
- Compose の初期化（約 440ms）は、画面構成を変えない限り削れない

### #112: 体感が重い原因の切り分け（A/B 計測）

Issue #112 では「起動直後・スクロールが重い」原因の候補として 4 つの機能を挙げていた。
推測で外さないために、**その機能だけを止めた 2 本のビルド**を用意し、同じ端末・同じデータで比べた。

| 候補 | 機能 | 止め方 |
| --- | --- | --- |
| A1 | 実体検証（フォルダごとに代表 1 件を開けるか確かめる） | `-Pfpv.disable=validation` |
| A3 | MediaStore の変更監視による自動同期 | `-Pfpv.disable=mediaObserver` |
| A4 | 復帰時の自動差分同期（5 分スロットル） | `-Pfpv.disable=foregroundSync` |
| B2 | タグの購読（一覧のタグ表示） | `-Pfpv.disable=tags` |

`staleCount`（起動時の読み取り不可件数の集計）も同じ仕組みで止められる。

**計測方法。** debug ビルドは `minifyEnabled` が効かない（Gradle が
「All code optimizations and obfuscation are disabled for debuggable builds」と警告し、
実際に APK サイズが変わらない）ため、性能計測には使えない。代わりに

```powershell
# R8 有効の release 相当ビルドを、計測ログ有効・別パッケージ・debug 鍵で作る
powershell -ExecutionPolicy Bypass -File scripts\build-bench-apk.ps1 `
  -Suffix .bench -DisabledFeatures 'validation,mediaObserver,foregroundSync,tags,staleCount'

adb install -r captures\perf\bench-bench.apk
```

- 本番アプリ（`com.tonbiattack.fastestpictureviewer`）とは別パッケージなので、利用者のデータに触らない
- 同じ `.bench` に上書きインストールすれば DB とキャッシュを引き継げる（再スキャンの 2.5 分を待たずに済む）
- 署名は Android の debug 鍵。**リリース鍵のバックアップは CI 側にしか無い**ため、
  ローカルでリリース鍵署名の APK は作れない（`docs/signing-policy.md` 参照）

**計測条件:** OPPO Reno13 A / MediaStore 361,850 枚 / 2,778 フォルダ / 2026-12-01 /
アニメーションスケール 0 / 各 6 回 / P50。

| 指標 | A: 全機能有効 | B: 上記 5 機能を停止 | 差 |
| --- | --- | --- | --- |
| コールド起動（P50） | 387ms | 425ms | +38ms（B が遅い＝ノイズ） |
| 復帰（P50） | 35ms | 37ms | +2ms |
| フォルダ → グリッド先頭フレーム（P50） | 36ms | 30ms | -6ms |
| 一覧スクロール P95 | 18ms | 15ms | -3ms |
| グリッドスクロール P95 | 23ms | 17ms | -6ms |
| 検索の反映（P50） | 8ms | 9ms | +1ms |
| 一覧スクロール中の PSS | 204〜242MB | 139〜171MB | 幅が重なる |

**結論: 4 つの候補はいずれも体感差の原因ではなかった。** 差はすべて計測のばらつき
（同じビルドでも PSS は 204MB → 156MB と振れる）に収まっており、
「この機能を止めれば速くなる」という証拠は得られなかった。**機能は削っていない。**

残る数字の見方:

- コールド起動 387ms / 復帰 35ms / 遷移 36ms は目標（1,000ms）に対して十分速い。
  以前 2,277ms だった起動は #114・#130 以降の変更で短縮しており、この値が現在値
- **実体検証（A1）だけは今回の計測で走っていない。** 24 時間に 1 回しか動かない仕様のため、
  `lastValidationSec` が新しかった。走ったときのコストは「フォルダごとに代表 1 件を
  probe（実機 17ms/件、2,778 フォルダで 40〜50 秒）」と見積もっているが、
  **UI をどれだけ妨げるかは未計測**。重いと感じたら `adb logcat -s FPV-Perf` で
  `readability validation:` の有無を確認し、走っている時間帯を特定する
- グリッドから一覧へ**戻る**時間は UI ダンプのポーリングで測っており、ダンプ取得の待ちを
  含むため 2.6 秒前後と出る。**実時間ではないので引用しない。** アプリ側に区間ログを
  足すのが次の改善点

`-Pfpv.disable` は切り分け専用の仕組みで、既定では何も止めない（`PerfFlags` が
`BuildConfig.DISABLED_FEATURES` を読むだけで、通常ビルドでは空文字）。
本番の挙動を変えずに A/B を取れる状態を残しておく。

## 8. ビューアのスワイプ応答（Issue #101）

スワイプ時に次画像が引っかかる問題について、**「指を置いてドラッグが始まってから、
移動先のページが描かれるまで」** を測る。スナップアニメーションの完了は含めない
（含めるとデコードの差がアニメーション時間に埋もれるため）。

```powershell
# 先頭のフォルダを開いて 12 回スワイプ
powershell -ExecutionPolicy Bypass -File scripts\viewer-benchmark.ps1 -Runs 12

# 端末とフォルダを指定
powershell -ExecutionPolicy Bypass -File scripts\viewer-benchmark.ps1 -Serial <serial> -Folder PerfTest -Runs 20

# 改善前後を比較
powershell -ExecutionPolicy Bypass -File scripts\viewer-benchmark.ps1 -Baseline captures\perf\viewer-xxx.json
```

出力は `captures\perf\viewer-<timestamp>.json` と `.csv`。

### アプリ側が出すログ

`benchmark.ps1` と同じ `FPV-Startup` タグ・同じ書式で出す（抽出処理を共通化するため）。

```
mark=viewer_swipe_start at=16944
mark=viewer_page_drawn at=17088
span=viewer_swipe_start>viewer_page_drawn ms=145
viewer_image_loaded cached=true
```

- `span=...` … スワイプ開始からページ確定まで。連続スワイプでは最初の 1 回だけ記録する
- `cached=true` … 表示する画像がメモリキャッシュにあった（＝先読みが効いた）。
  キー（`URI@更新日時@サイズ`）を直接引いて判定する。Coil は構成済みページで
  `onSuccess` を再通知しないため、表示側のコールバックでは判定できない

### 何を変えたか

| 変更 | 理由 |
| --- | --- |
| 前後 2 枚の先読み（開いた直後は 1 枚） | スワイプ開始後に初めてデコードが走る状態をなくす |
| 先読みと表示で同じリクエスト設定を共有 | サイズ・精度が違うとメモリキャッシュが再利用されず、毎回再デコードになる |
| デコードサイズを画面実寸に固定し、精度を `INEXACT` に | レイアウトからのサイズ解決待ちと、原寸一致要求によるキャッシュ破棄を避ける |
| クロスフェードを切る | 前の画像が無い状態からのフェード待ちが「もたつき」に見えるため |
| `beyondViewportPageCount = 1` | スワイプ開始時点で隣のページを構成済みにする |
| ページ変更時に未完了の先読みをキャンセル | 素早い連続スワイプでデコード待ちを溜めない |

`beyondViewportPageCount` により、同時に保持するページは最大 3 枚（前・現在・次）に
制限される。全件先読みはしないため、メモリ使用量は画像枚数に比例しない。

### 計測結果（OPPO Reno13 A・実測）

端末: OPPO Reno13 A（CPH2699 / Android 16）
フォルダ: `Screenshots`（**2,210 枚**）
スワイプ: 1,080px 幅を 140ms で払う操作を 20 回

| 指標 | 値 |
| --- | --- |
| 有効試行 | 16 / 20（4 回はスワイプが登録されず＝末尾に到達） |
| 先読みヒット（`cached=true`） | **16 / 16** |
| 区間 P50 | 149ms |
| 区間 P95 | 160ms |
| 最短 / 最長 | 109ms / 160ms |

**区間値にはスワイプ操作自体の 140ms が含まれる。** 実質の描画遅れは
`区間値 - 140ms` で、P50 では約 **9ms**、最悪でも 20ms に収まっている。

`cached=true` が全件であることから、スワイプ時にデコードが走っていない
（＝先読みが効いている）ことは確認できた。

#### 改善前との比較

改善前のビルドは区間ログを持たないため、同じ操作での**フレーム統計**
（`dumpsys gfxinfo`、`Screenshots` 2,210 枚で 10 スワイプ × 3 回）で比べた。

| 指標 | 改善前 | 改善後 |
| --- | --- | --- |
| フレーム時間 P50 | 6〜8ms | 6〜9ms |
| フレーム時間 P95 | 10〜13ms | 10〜18ms |
| Janky frames | 1.1〜5.5% | 1.3〜6.3% |

**フレーム統計では差が出なかった。** この端末とフォルダでは描画そのものが
十分速く、差がノイズに埋もれている。先読みの効果は「デコードが走らないこと」
（`cached=true`）として確認するのが適切で、描画時間の短縮としては現れていない。

数十枚規模のフォルダでは、体感できる差は出ない可能性が高い。効果が効くのは
大きな画像・遅いストレージ（SD カード）の条件と考えられる。



## 8. 起動時間の内訳（Issue #98 の調査結果）

エミュレータ（Android 16 / API 36 / 画像 201 枚 / 21 フォルダ / ハードウェア GPU）で
区間を計測した結果。数値は 1 回の実測例。

| 区間 | 時間 | 割合 |
| --- | --- | --- |
| `app_oncreate_start` → `app_oncreate_end`（DB open 含む） | 101ms | 6% |
| `before_set_content` → `set_content`（Compose 初期化） | 238ms | 13% |
| `set_content` → `folder_list_vm_created` | 95ms | 5% |
| `vm_created` → `data_source_combined`（Room 初回クエリ） | **486ms** | **27%** |
| `data_source_combined` → `folder_list_ready` | 7ms | 0.4% |
| `folder_list_ready` → `folder_list_drawn`（実描画） | 約 200ms | 11% |

### 分かったこと

- **Room の初回クエリ待ちが最大**（486ms）。5 つの Flow（フォルダ集計・代表サムネイル・
  お気に入り・最近閲覧・タグ）が揃うまで `combine` が emit しないため、
  一覧表示がその分待たされる
- SQL 自体は軽い。取得した DB で計測すると、フォルダ集計・代表サムネイルとも **0.1ms**（201 行）
- クエリプランも良好。フォルダ集計は `index_images_folderKey_dateModifiedSec` を使い、
  相関サブクエリはインデックスで解決している
- `Skipped 36 frames` は同期処理ではなく、21 フォルダの初回合成中のもの

### 計測時の注意（重要な罠）

**エミュレータの GPU 設定で結果が 2 倍以上変わる。**

| GPU 設定 | コールド起動 P50（201 枚） |
| --- | --- |
| `-gpu swiftshader_indirect`（ソフトウェア） | 3588ms |
| `-gpu host`（ハードウェア） | 941ms |

`setContent` の初期化だけで 1048ms 対 238ms の差が出た。
比較するときは GPU 設定を固定し、レポートの `device` と合わせて記録すること。

また `Process.getStartElapsedRealtime` はこの環境で 0 を返すため使っていない。

## 9. 最適化を保留している理由

Issue #98（起動高速化）は**調査のみ完了し、最適化は保留**している。

### 理由: エミュレータでは効果を判定できない

同じ条件で測っても値が安定しない。

| 測定 | コールド起動 P50 |
| --- | --- |
| ベースライン | 941ms |
| 変更後（1回目） | 897ms |
| 変更後（再起動後） | 1009ms |

起動ごとに 800〜1300ms とばらつき、差分は測定誤差と区別できない。
この状態で「改善した」と主張するのは不誠実なので、コード変更は取り消した。

### 現時点で分かっている最適化候補

計測から、**Room の初回クエリ待ち（486ms、全体の 27%）** が最大と判明している。

`dataSource` は 5 つの Flow を `combine` しており、すべての初回 emit が揃うまで一覧が出ない。
フォルダ集計を他 4 つと切り離して先に emit させれば短縮できる見込み。

ただし SQL 自体は 0.1ms で無実なので、**SQL のチューニングでは効果がない**。

### 再開するとき

1. OPPO Reno13 A（35万枚）で `benchmark.ps1 -Runs 20` を実行しベースラインを取る
2. フォルダ集計を他 4 つと切り離す
3. 同一端末・同一条件で再計測し、P50 の差がばらつきを超えているか確認する

### 当面の使い方

計測基盤は**退行の検知**に使う。改善を主張するのではなく、
「以前より遅くなっていないか」を確認する用途に限定する。

## 10. 他社ギャラリーアプリとの比較（2026-12-13 計測）

Pictobi が実際にどれくらい速いのかを確かめるため、同じ端末・同じ手順で
Google フォトと端末標準のフォト（OPPO フォト）を計測し、比較した。

比較用のスクリプトは [scripts/perf-compare](../scripts/perf-compare/README.md) に置いている。

### 環境

| 項目 | 内容 |
| --- | --- |
| 端末 | OPPO Reno13 A（CPH2699） |
| OS | Android 16 / ColorOS 16.0.5.1303(EX01) |
| 画面 | 1080 × 2400 / 480dpi |
| 写真 | 約 36 万枚（MediaStore、内部ストレージ + SD カード） |
| 接続 | Wi-Fi ADB（`100.125.7.3:5555`） |
| 設定 | アニメーションスケール 0（`window` / `transition` / `animator`） |
| 計測日 | 2026-12-13 |

### 比較したアプリ

| アプリ | バージョン | APK サイズ | インストール後 |
| --- | --- | --- | --- |
| Pictobi | 0.8.2（versionCode 802） | 4.5MB | 4.4MB |
| Google フォト | 8.3.0.1035852144 | 70.7MB | 163MB |
| OPPO フォト（標準） | 16.50.42 | 342.6MB | 214MB |

### 結果

#### 起動

| 指標 | Pictobi | Google フォト | OPPO フォト |
| --- | --- | --- | --- |
| コールド起動・最初のフレーム（5 回中央値） | **420ms**（390–550） | 380ms（324–476） | 3,564ms（3,562–3,660） |
| ウォーム起動（HOME → 再表示、5 回中央値） | **108ms** | 177ms | 161ms |
| 起動後、描画が落ち着くまで（3 回中央値） | **1.27s** | 4.19s | 9.25s |
| 起動後 2 秒間の fps | 21.4 | 23.1 | 計測不能（初回フレームが 3.5 秒） |

Google フォトは**最初のフレームだけなら Pictobi と同じ速さ**で出る。
ただし一覧の中身が揃うまで 4.19s かかっており、起動直後は空に近い画面が見えている。
Pictobi は 1.27s、OPPO フォトは 9.25s。

#### 画像を開く（3 回中央値）

| 指標 | Pictobi | Google フォト | OPPO フォト |
| --- | --- | --- | --- |
| タップから最初の描画 | **0.25s** | 0.50s | 0.63s |
| 描画が落ち着くまで | **0.57s** | 4.43s | 2.80s |

#### スクロール（10 スワイプ × 3 回、`dumpsys gfxinfo`）

| 指標 | Pictobi（フォルダ内グリッド） | Google フォト（ホーム） | OPPO フォト（タイムライン） |
| --- | --- | --- | --- |
| ジャンク率 | 5.6% / 3.5% / 4.1% | **0.6% / 0.2%** | 0.4% / 1.2% / 0.8% |
| p50 | 6–8ms | 6–20ms | 7ms |
| p90 | 7–12ms | 11–21ms | 10–11ms |
| p99 | 13–26ms | 25ms | 15–19ms |
| 主な原因 | slowUI（メインスレッド） | — | — |

**ここは Pictobi が他 2 アプリに劣る唯一の項目。** フレーム時間の分布（p90/p99）は
同程度だが、2 フレーム分を超えたフレームの割合が高い。
Pictobi は 4,758 枚のフォルダを 8 列で表示しており、可視領域のサムネイルを
JPEG からデコードする処理がメインスレッドに載っている。
Google フォトはサムネイルを段階的に差し替えるため、ジャンクとしては現れにくい。

#### メモリ（起動 10 秒 + 2 スワイプ後、2 回）

| 指標 | Pictobi | Google フォト | OPPO フォト |
| --- | --- | --- | --- |
| TOTAL PSS | **約 106–108MB** | 221–231MB | 268–282MB |

APK サイズは 4.5MB 対 70.7MB / 342.6MB。インストール後のサイズでも 4.4MB 対 163MB / 214MB。

### 読み取りかた

- 「起動の速さ」は **Pictobi ≒ Google フォト ≫ OPPO フォト**。
  ただし Google フォトは**表示が揃うまでの時間**が長く、体感は Pictobi の方が軽い。
- 「画像を開く速さ」「メモリの軽さ」「アプリサイズ」は Pictobi が優位。
- 「スクロールの滑らかさ（ジャンク率）」は Google フォト・OPPO フォトが優位。
  Pictobi の p90/p99 は同程度なので、引っかかりは「時々」出る程度。

### 比較から外したアプリ

| アプリ | 結果 | 理由 |
| --- | --- | --- |
| Fossify Gallery 1.14.3 | 計測できず | `MANAGE_EXTERNAL_STORAGE` を許可したが、フォルダ一覧が 60 秒以上たっても空のまま。再起動しても同じで、logcat にもエラーが出ない |
| Aves 1.15.14 | 計測できず | 初回起動後にコレクションを 1 枚ずつ読み込む方式で、50 秒で 17,755 枚（約 170 枚/秒）。36 万枚では読み込み完了に約 35 分かかるため、同じ条件で比較できない |

どちらも「アプリが遅い」のではなく、計測条件を揃えられなかったための除外である。

### 注意

- **比較対象のワークロードは完全には揃っていない。** Pictobi は「4,758 枚のフォルダの
  グリッド」、Google フォトは「ホーム（クラウドを含む最近の写真）」、
  OPPO フォトは「全件タイムライン」を表示した状態で測っている。
- 端末の空き容量が 94% と少なく、Google フォトは「空き容量不足」の案内を出した。
  計測時はそのダイアログを閉じてから測っている。
- 回数が 3〜5 回と少ないため、**数十 ms の差は誤差として扱う**こと。
  大きな差（秒単位）だけを結論に使っている。
- 数値は端末の状態（発熱・バックグラウンド）で変わる。同じ端末・同じ日・同じ手順で
  測った値であり、他の端末にそのまま当てはまるものではない。

### 再現方法

```powershell
# アニメーションを切る
adb -s <serial> shell settings put global window_animation_scale 0
adb -s <serial> shell settings put global transition_animation_scale 0
adb -s <serial> shell settings put global animator_duration_scale 0

# 起動（コールド / ウォーム）
powershell -ExecutionPolicy Bypass -File scripts\perf-compare\compare-start.ps1 -Serial <serial> -Rounds 5

# 起動後に描画が落ち着くまで
python scripts\perf-compare\compare_frames.py --serial <serial> --app pictobi --runs 3

# スクロールのジャンク（Pictobi はフォルダを開いてから）
python scripts\perf-compare\compare_jank.py --serial <serial> --app pictobi --tap 516,940 --after-tap 6

# 画像を開くまで
python scripts\perf-compare\compare_open.py --serial <serial> --app pictobi --runs 3

# メモリ
powershell -ExecutionPolicy Bypass -File scripts\perf-compare\compare_mem.ps1 -Serial <serial>

# アニメーションを戻す
adb -s <serial> shell settings put global window_animation_scale 1.0
adb -s <serial> shell settings put global transition_animation_scale 1.0
adb -s <serial> shell settings put global animator_duration_scale 1.0
```

端末やアプリの構成を変えた場合は、各スクリプト冒頭の `APPS` / `$registry` を編集する。

### 同じ端末で改善前後を比べる（Issue #183）

スクロールのジャンク率は**実行ごとのばらつきが大きい**。同じ 0.8.2 で同じ手順を
3 回繰り返したところ、ジャンク率は 4.0% / 1.9% / 計測不能（前面が別アプリに切り替わった）
だった。1 回の値で「改善した／悪化した」と判断してはいけない。

守ること:

- **各ラウンドの前に `am force-stop` でアプリを終了し、同じ位置から始める。**
  `compare_jank.py` は内部で force-stop するため、1 ラウンド＝1 実行でよい
- **端末を他の用途で使わない。** 計測中に別アプリが前面に出ると 0 フレームになる
- **アニメーションスケールは実利用と同じ 1.0 で測る。** 0 にするとクロスフェードなど
  `ValueAnimator` ベースの処理が即時完了し、体感に効くコストが計測から抜け落ちる
  （比較表の数値は 0 で測っているため、前後比較には使えない）
- **3 ラウンド以上測り、中央値で比べる。** 1 ラウンド 2 分弱かかる
- 変更前の APK は `docs/release.md` の「リリースを作らずに署名済み APK を作る」手順で
  CI から取得する（手元に署名鍵が無くても本番と同じ鍵で作れる）

```powershell
# 変更前の APK を入れた状態で 3 ラウンド
1..3 | ForEach-Object {
  python scripts\perf-compare\compare_jank.py --serial <serial> --app pictobi `
    --tap 516,940 --after-tap 8 --swipes 10 --gesture up
}

# 変更後の APK を上書きインストールして同じ 3 ラウンド
adb -s <serial> install -r .\Pictobi-<version>.apk
1..3 | ForEach-Object {
  python scripts\perf-compare\compare_jank.py --serial <serial> --app pictobi `
    --tap 516,940 --after-tap 8 --swipes 10 --gesture up
}
```

### 実測結果: マイクロ最適化は効かなかった（2026-12-13・Issue #183）

OPPO Reno13 A（CPH2699 / Android 16）、アニメーションスケール 1.0、列数 3 で計測した。
比較表の 8 列・スケール 0 とは条件が違うため、下の数値を比較表と直接比べてはいけない。

試した変更（PR #182）:

- 画像ローダーの `.crossfade(true)` を削除
- グリッドのサムネイル要求に `Precision.INEXACT` を指定
- セルの `padding(1.dp)` を `Arrangement.spacedBy(2.dp)` に置き換え
- 星ボタンの `IconButton` を `Box` + `clickable` に置き換え

| 版 | ジャンク率（3 ラウンド） | 中央値 | 総フレーム | p50 | p90 | p99 | slowUI | slowDraw |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 変更前 0.8.2 (802) | 1.2% / 1.4% / 1.5% | 1.4% | 594 / 590 / 593 | 9ms | 13–15ms | 14–20ms | 2–6 | 7–9 |
| 変更後 0.9.0 (900) | 1.7% / 1.7% / 1.5% | 1.7% | 591 / 591 / 588 | 9ms | 13–16ms | 16–19ms | 6–8 | 9–10 |

**結論: 効果なし。** 差は 0.3 ポイントで、ばらつき（同じ版で 1.2–1.7%）の内側。
むしろ僅かに悪い値が出た。`slowDraw` が `slowUI` と同数残っており、
この 4 つでは描画コスト自体が変わっていない。**変更は revert して戻した**（0.8.3）。

列数の影響も測った（変更後 0.9.0、同じスワイプ条件）:

| 列数 | ジャンク率 | 中央値 |
| --- | --- | --- |
| 3 列（この端末の元の設定） | 1.7% / 1.7% / 1.5% | 1.7% |
| 8 列 | 1.9% / 1.7% / 1.9% | 1.9% |

8 列にしてもジャンク率はほぼ変わらない。**比較表との差は列数ではなくスワイプ条件**
（比較表は 10 スワイプで約 936 フレーム＝1 スワイプ 93 フレーム、この計測は約 590 フレーム
＝1 スワイプ 59 フレーム。フリックの勢いが違えば総フレーム数もジャンク率も変わる）。

#### この計測で踏んだ罠

- **総フレーム 0 は「スクロールできなかった」でも起きる。** 78 枚のフォルダを 8 列で開くと
  全画像が画面に収まり、スワイプしてもスクロールしないため 0 フレームになった。
  0 フレームを見たら、まず前面アプリ・ロック状態・**内容がスクロール可能か**を確認する
- 端末がロック画面だと前面が `NotificationShade` になり 0 フレームになる。
  ADB からは解除できないので、計測前に人がロックを外す
- `screen_off_timeout` を延ばすのを忘れると、待っている間に画面が消えて 0 フレームになる

**ジャンク率を比べるときは、必ず総フレーム数とスワイプ条件を併記する。**
条件が違う数値を並べると、アプリの改善と計測条件の違いを区別できなくなる。

## 11. 画像読み込みの計測（Issue #187）

スクロールのジャンク率が他社アプリより高い（§10）原因を、推測ではなく計測で切り分けるための
仕組みと、2026-12-14 に実機で取得した基準値をまとめる。**キャッシュのアルゴリズムを自作したり
Coil を置き換えたりする前に、どこで時間が消えているかを数字で確認する**のが目的。

### 11.1 現行のキャッシュ構成（コード調査）

| 項目 | 現状 | 根拠 |
| --- | --- | --- |
| 画像ローダー | Coil 2.7.0 | `gradle/libs.versions.toml:12` |
| メモリキャッシュ | ヒープの 15%（実測上限 57.6MB） | `FastestPictureViewerApplication.kt:388-392` |
| ディスクキャッシュ | `cacheDir/image_cache`、キャッシュ領域の 3%（実測上限 250MB） | `FastestPictureViewerApplication.kt:393-398` |
| キャッシュキー | `"{uri}@{dateModifiedSec}@{size}"` | `GalleryImageCacheKeys.forItem` |
| フォルダ代表画像のキー | `"{uri}@folder@{modifiedSec}@{size}"` | `GalleryImageCacheKeys.forFolder` |
| グリッドの要求 | セルサイズ（正方形）で縮小デコード、**先読みなし** | `ImageGridScreen.kt:399` |
| ビューアの要求 | 表示領域サイズ・`Scale.FIT`・`Precision.INEXACT`・クロスフェードなし | `ImageItem.toViewerImageRequest` |
| ビューアの先読み | 前後 `ViewerPrefetch.DEFAULT_WINDOW` 枚。方向不明時は 1 枚 | `ImageViewerScreen.kt:274-315` |
| クロスフェード | グリッドは有効（ローダー既定）、ビューアは無効 | `FastestPictureViewerApplication.kt:397` |
| キャッシュの破棄 | 手動再スキャン時にメモリとディスクの両方、メモリ逼迫時はメモリのみ | `AppNavHost.kt:162`、`onTrimMemory` |

#### ディスクキャッシュは content:// では一度も使われない

コードを追うと、**設定したディスクキャッシュ（250MB）は MediaStore の画像には効いていない**ことが
分かった。Coil 2.7.0 はディスクキャッシュを HTTP 用のフェッチャーにしか渡していない。

- `coil-base` 2.7.0 `RealImageLoader.kt:95` … `HttpUriFetcher.Factory(callFactoryLazy, diskCacheLazy, ...)`
- `coil-base` 2.7.0 `RealImageLoader.kt:98` … `ContentUriFetcher.Factory()`（ディスクキャッシュを受け取らない）
- `ContentUriFetcher` は `SourceResult(dataSource = DataSource.DISK)` を返すだけで、
  ディスクキャッシュの読み書きに関与しない

実機でも一致した。アプリの `cache/image_cache` には **31 バイトの `journal` だけ**が作られ、
スクロール後もサイズは 0.0MB のままだった（`run-as` で確認）。

つまり現状は「メモリに載っていれば速い、外れたら必ず元ファイルから読み直してデコードする」構成で、
**メモリから溢れた画像を次回に活かす経路が無い**。これがコールド時のデコード時間に直結している。

### 11.2 計測の仕組み

計測は**デバッグビルドにだけ入る**。リリースビルドでは分岐ごと定数畳み込みで消えるため、
通常利用の性能・プライバシーへの影響は無い。

- 読み込みの記録: `app/src/main/kotlin/.../perf/ImageLoadEventListener.kt`
  （Coil の `EventListener` で要求の開始・取得・デコード完了を受け取り、`ImageLoadStats.kt` で集計）
- 記録する値: 発生源（グリッド / ビューア / 先読み / フォルダ一覧）、メモリ・ディスク・元データの別、
  総時間、待ち時間、デコード時間、元画像バイト数、キャンセル、エラー、MediaStore の ID
- **ファイル名・URI・画像の中身は記録しない**（`MediaStore` の ID とサイズだけ）
- 制御用ブロードキャスト: `app/src/debug/.../PerfControlReceiver.kt`（`begin` / `end` / `dump` /
  `reset` / `clear_cache`）。デバッグビルドにしか入らない
- 出力: logcat の `FPV-Image` タグ。`scripts/perf/aggregate.py` が gfxinfo・meminfo と突き合わせて
  Markdown / JSON / CSV にする

スクリプトは [scripts/perf](../scripts/perf/README.md)。

```powershell
# 計測ビルドを入れる（リリース版とは別アプリとして共存する）
.\gradlew.bat :app:assembleDebug -Pfpv.applicationIdSuffix=.perf

# 端末を計測向けに整える（アニメーション無効・画面消灯を延ばす）
.\scripts\perf\run.ps1 -Command prepare -Serial 100.125.7.3:5555

# 1 シナリオ計測（-ColdCache を付けると先にキャッシュを消す）
.\scripts\perf\run.ps1 -Command run -Serial 100.125.7.3:5555 `
  -Scenario grid_fast_scroll -ColdCache -Label oppo_grid_fast_cold

# 終わったら端末設定を戻す
.\scripts\perf\run.ps1 -Command restore -Serial 100.125.7.3:5555
```

シナリオは `scripts/perf/scenario.py` に定義している。

| シナリオ | 内容 |
| --- | --- |
| `grid_fast_scroll` | フォルダ内グリッドを下方向へ 10 回スワイプ |
| `grid_roundtrip` | 下 3 回 → 上 3 回（同じ範囲の往復） |
| `viewer_sequential` | ビューアで 8 回スワイプ（順次閲覧） |
| `viewer_roundtrip` | ビューアで 4 回進む → 4 回戻る |
| `viewer_random_jump` | 離れたページへ 9 回ジャンプ |
| `folder_list_scroll` | フォルダ一覧を 5 回スワイプ |
| `folder_switch` | フォルダを開いて戻ることを 3 回 |

集計の自動テストは `python -m unittest discover -s scripts/perf -p "test_*.py"`（33 件）で、
CI（`.github/workflows/android.yml`）でも実行している。

### 11.3 結果（OPPO Reno13 A、2026-12-14）

| 項目 | 内容 |
| --- | --- |
| 端末 | OPPO Reno13 A（CPH2699） |
| OS | Android 16 / ColorOS 16.0.5.1303(EX01) |
| 画面 | 1080 × 2400 / 480dpi |
| 写真 | 約 36 万枚（MediaStore、内部ストレージ + SD カード） |
| 接続 | Wi-Fi ADB（`100.125.7.3:5555`） |
| 設定 | アニメーションスケール 0、画面消灯 30 分 |
| 計測対象 | 1,708 枚のフォルダ、3 列表示 |
| ビルド | 0.10.0 の計測ビルド（`applicationIdSuffix=.perf`、versionCode 1000） |
| 計測日 | 2026-12-14 |

#### グリッドのスクロール

| シナリオ | キャッシュ | 要求数 | メモリ率 | P50 | P95 | P99 | デコードP50 | 待ちP95 | ジャンク | PSS |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `grid_fast_scroll` | コールド | 94 | 0.0% | 266ms | 567ms | 623ms | 113ms | 4ms | 39/204（19.1%） | 193.0MB |
| `grid_fast_scroll` | ウォーム 1 | 119 | 56.3% | 1ms | 323ms | 354ms | 0ms | 3ms | 45/140（32.1%） | 238.4MB |
| `grid_fast_scroll` | ウォーム 2 | 163 | 44.2% | 57ms | 358ms | 453ms | 18ms | 5ms | 67/238（28.1%） | 232.8MB |
| `grid_roundtrip` | コールド | 201 | 41.3% | 42ms | 131ms | 170ms | 15ms | 1ms | 82/235（34.9%） | 235.2MB |
| `grid_roundtrip` | ウォーム | 241 | 73.4% | 1ms | 94ms | 158ms | 0ms | 1ms | 90/352（25.6%） | 245.9MB |

- **ディスクキャッシュは全シナリオで 0 件・0.0MB**（上限 250MB）。
- グリッドの先読みは 0 件（そもそも実装が無い）。

#### ビューア・フォルダ一覧（エミュレータ、720 × 1440、合成画像 240 枚）

実機のグリッドで計測中に画面の私的な内容が写り込むのを避けるため、ビューア系は
エミュレータ（`sdk_gphone64_x86_64`、Android 16）で取得した。**絶対値は実機と比較できない**が、
キャッシュの当たり方は同じ傾向が出る。

| シナリオ | キャッシュ | 発生源 | 要求数 | メモリ率 | P50 | P95 | デコードP50 | ジャンク |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `viewer_sequential` | コールド | viewer | 9 | 0.0% | 81ms | 164ms | 46ms | 17/153（11.1%） |
| `viewer_sequential` | コールド | 先読み | 22 | 90.9% | 0ms | 54ms | 0ms | — |
| `viewer_sequential` | ウォーム | viewer | 9 | 100% | 0ms | 1ms | 0ms | 13/153（8.5%） |
| `viewer_roundtrip` | ウォーム | viewer | 9 | 88.9% | 0ms | 53ms | 0ms | 10/123（8.1%） |
| `viewer_random_jump` | ウォーム | viewer | 10 | 90.0% | 0ms | 63ms | 0ms | 15/155（9.7%） |
| `folder_list_scroll` | コールド | folder_list | 2 | 0.0% | 202ms | 213ms | 12ms | 6/9（66.7%） |
| `folder_list_scroll` | ウォーム | folder_list | 2 | 0.0% | 67ms | 98ms | 31ms | 4/25（16.0%） |
| `folder_switch` | — | folder_list | 14 | 71.4% | 3ms | 116ms | 0ms | 15/45（33.3%） |
| `folder_switch` | — | grid | 19 | 0.0% | 183ms | 254ms | 69ms | — |

#### 参考: リリースビルド（0.10.0）のスクロール

計測ビルドはデバッグビルドなので、ジャンク率をそのままリリースと比べてはいけない。
同じ端末・同じフォルダで、リリースビルドのジャンク率も取得した。

| 版 | シナリオ | ジャンク率 | 総フレーム | p50 | p90 | p99 | PSS |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 0.10.0（リリース） | `grid_fast_scroll` ×3 | 2.8% / 2.0% / 1.0% | 106 / 98 / 98 | 6ms | 7–9ms | 11–12ms | 154.8–188.4MB |
| 0.10.0（リリース） | `grid_roundtrip` | 0.9% | 438 | 9ms | 11ms | 13ms | 195.4MB |

### 11.4 読み取りかた（分かったこと）

1. **コールドのコストはデコードが支配している。** グリッドのコールドは P50 266ms のうち
   デコードだけで P50 113ms（42%）。待ち時間は P95 4ms で、実行キューの詰まりではない。
   元画像（数 MB の JPEG）からセルサイズへ縮小デコードする処理そのものが重い。
2. **ディスクキャッシュが機能していないため、メモリを外れた画像は毎回デコードし直す。**
   250MB の枠は確保しているのに 1 バイトも書かれていない（11.1 のコード調査のとおり）。
   ウォームでもメモリ率は 44–73% で、残りはコールドと同じ経路を通る。
3. **メモリキャッシュは効いている。** 往復（`grid_roundtrip`）のウォームは 73.4% がメモリヒットで
   P50 1ms。同じ範囲を行き来する限り速い。弱いのは「初めて見る範囲」と「メモリから溢れた後」。
4. **グリッドには先読みが無い。** 高速スクロールでは可視セルが毎回コールド相当になる。
   ビューアは先読みがあり、ウォームで 100% メモリヒットしている（`viewer_sequential`）。
5. **キャンセルが多い。** `grid_fast_scroll` ウォーム 2 では 163 件中 24 件（14.7%）がキャンセル。
   スクロールで画面外に出たセルのデコードを捨てている。捨てる判断自体は正しいが、
   捨てたぶんのデコード時間は戻らない。
6. **ジャンク率はデバッグビルドでは過大に出る。** 計測ビルド 19–35% に対しリリース 1–3%。
   デバッグビルドの Compose・ログ・検証コードのぶんが上乗せされるため、
   **ジャンクの絶対値はリリースビルドで評価する**。今回の計測で分かるのは
   「読み込み側のどこに時間があるか」であって、ジャンク率そのものの原因ではない。

### 11.5 限界

- **ジャンクのスレッド単位の原因は未特定。** Perfetto / `atrace` を使っていないため、
  「デコード完了 → メインスレッドで Compose 再構成 → フレーム落ち」の因果は
  時間の近さからの推測にとどまる。次に特定するなら Perfetto の `gfx` / `sched` /
  `atrace`（`Choreographer#doFrame`、`Recomposer`）を同時に取る。
- 計測ビルドはデバッグビルドで、ジャンク率はリリースより大幅に高い。
- ディスクキャッシュのヒット率は「取得もデコードもしなかった要求」からの推定ではなく、
  Coil のコールバックの組み合わせからの推定。ただし今回は実測 0 件で、コードとも一致している。
- 1 フォルダ・3 列・1 端末のみ。SD カード上の画像と内部ストレージの画像を分離していない。
- エミュレータのビューア計測は GPU 性能が実機と異なるため、絶対値は参考値。
- ディスクキャッシュの削除回数は Coil 2 が公開していないため取得できない。

### 11.6 次の一手（別 Issue 候補）

計測結果から、効果が見込める順に次の候補が挙がる。**どれも今回の Issue では実装しない**
（スコープ外: Coil の置換・独自キャッシュの本番導入）。効果は実装後に同じ手順で測る。

1. **サムネイルの永続キャッシュ**（影響が最も大きい）: 縮小デコード結果をアプリのキャッシュに
   JPEG / WebP で書き、`FileFetcher` で読む。content:// では Coil のディスクキャッシュが
   効かないため、自前で持つしかない。コールド 266ms のうちデコード 113ms を削れる可能性がある。
2. **グリッドの先読み**: スクロール方向に数枚を先にデコードする。ビューアで実績がある方式を
   グリッドにも広げる。
3. **デコード並列度とキャンセルの見直し**: キャンセル率 14.7% を減らす（先読みと需要の優先度）。
4. **Perfetto によるジャンク原因の特定**: 上記 1〜3 の前に、まず原因を確定させる。
5. **Coil 3 以降への移行検討**: content:// のディスクキャッシュ対応状況を確認してから判断する。

### 11.7 再実行するときの注意

- **実機の写真が写るスクリーンショットを残さない。** 今回のスクリプトは `uiautomator dump` の
  テキストだけで画面を操作し、`screencap` を使わない。
- 計測前に端末のロックを人が解除する（ADB からは解除できない）。
- アニメーションスケールを 0 にし、画面消灯を延ばす（`run.ps1 -Command prepare`）。
  終わったら `-Command restore` で戻す。
- 計測ビルドは `applicationIdSuffix=.perf` で別アプリになるため、リリース版の
  設定・お気に入り・タグ・閲覧位置には触れない（#111 を遵守）。
- 総フレーム 0 は「スクロールできなかった」ことを疑う（§10 の罠を参照）。
