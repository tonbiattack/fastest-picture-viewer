# 画像読み込みの計測（Issue #187）

グリッド・ビューア・フォルダ一覧の画像読み込みを、キャッシュの当たり方と時間の内訳で記録する。
測定条件・実測値・限界は [docs/benchmark.md](../../docs/benchmark.md) の「11. 画像読み込みの計測」を参照。

## 構成

| ファイル | 役割 |
| --- | --- |
| `run.ps1` | 端末の準備・シナリオ実行・結果取得・設定復元 |
| `scenario.py` | シナリオ定義（スワイプ回数・待ち時間） |
| `aggregate.py` | logcat・gfxinfo・meminfo から Markdown / JSON / CSV を生成 |
| `make-synthetic-images.py` | エミュレータ用の合成画像を作る（実写真を使わない） |
| `test_aggregate.py` / `test_scenario.py` | 集計とシナリオ定義の自動テスト |

アプリ側の計測コードは `app/src/main/kotlin/com/tonbiattack/fastestpictureviewer/perf/` にあり、
`BuildConfig.PERF_TRACE` が true のビルドだけ有効になる。制御用のブロードキャストは
`app/src/debug/` にあり、デバッグビルドにしか入らない。**リリースビルドには計測コードも
受信機も含まれない。**

## 使い方

```powershell
# 1. 計測ビルドを入れる（リリース版とは別アプリとして共存する）
.\gradlew.bat :app:assembleDebug -Pfpv.applicationIdSuffix=.perf
adb -s <serial> install -r app\build\outputs\apk\debug\app-debug.apk

# 2. 端末を計測向けに整える（アニメーション無効・画面消灯を延ばす）
.\scripts\perf\run.ps1 -Command prepare -Serial <serial>

# 3. シナリオを実行する（-ColdCache でキャッシュを消してから計測）
.\scripts\perf\run.ps1 -Command run -Serial <serial> `
  -Scenario grid_fast_scroll -ColdCache -Label my_grid_cold

# 4. 結果を確認する（captures\perf\187\<label>\report.md）
# 5. 端末設定を戻す
.\scripts\perf\run.ps1 -Command restore -Serial <serial>
```

`-Command status` で、いま何が前面にあるか・キャッシュサイズ・記録件数を確認できる。

### リリースビルドのジャンク率も測れる

`-Package` にリリース版のパッケージ名を渡すと、画像読み込みの記録は無いまま
gfxinfo / meminfo だけを取得できる。デバッグビルドのジャンク率は過大なので、
**ジャンク率の評価はリリースビルドで行う**。

```powershell
.\scripts\perf\run.ps1 -Command run -Serial <serial> `
  -Package com.tonbiattack.fastestpictureviewer -Scenario grid_fast_scroll -Label rel_grid
```

## シナリオ

| 名前 | 内容 |
| --- | --- |
| `grid_fast_scroll` | フォルダ内グリッドを下へ 10 回スワイプ |
| `grid_roundtrip` | 下 3 回 → 上 3 回 |
| `viewer_sequential` | ビューアで 8 回スワイプ |
| `viewer_roundtrip` | ビューアで 4 回進む → 4 回戻る |
| `viewer_random_jump` | 離れたページへ 9 回ジャンプ |
| `folder_list_scroll` | フォルダ一覧を 5 回スワイプ |
| `folder_switch` | フォルダを開いて戻ることを 3 回 |

シナリオは**フォルダ一覧 → フォルダを開く → グリッド → （必要なら）ビューア**の順に画面を進める。
ビューア系はグリッドに居るときに画像をタップして開き、終わったら BACK でグリッドへ戻す。

## 集計の自動テスト

```powershell
python -m unittest discover -s scripts/perf -p "test_*.py"
```

CI（`.github/workflows/android.yml`）でも同じコマンドを実行している。
集計の数字を間違えると「キャッシュが効いていない」と誤判断するため、
パース・率・パーセンタイル・端末集計との突き合わせを固定している。

## 注意

- **スクリーンショットを撮らない。** 実機には私的な写真が写るため、画面の確認は
  `uiautomator dump` のテキストだけで行う。
- 計測前に端末のロックを人が解除する（ADB からは解除できない）。
- 計測ビルドは `applicationIdSuffix=.perf` で別アプリなので、リリース版の設定・
  お気に入り・タグ・閲覧位置には触れない。
- エミュレータで試すときは `make-synthetic-images.py` で合成画像を作り、
  MediaStore に登録してから使う（実写真を端末に入れない）。
