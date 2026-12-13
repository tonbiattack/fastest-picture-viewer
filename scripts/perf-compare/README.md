# 他社ギャラリーアプリとの比較計測

Pictobi と、同じ端末に入っている他のギャラリーアプリ（Google フォト・端末標準のフォト）を
**同じ手順・同じ条件**で計測して比較するためのスクリプト群です。

計測結果の解釈と注意点は [性能計測](../benchmark.md) の「10. 他社ギャラリーアプリとの比較」を参照してください。

## 前提

- Windows + PowerShell 5.1 / Python 3.11 以上
- `adb` にパスが通っていること
- 端末は USB または Wi-Fi ADB で接続済み（`adb devices` に出ること）
- 比較するアプリが端末にインストール済みであること

計測の公平性のため、**アニメーションスケールを 0 にしてから**実行してください。

```powershell
adb -s <serial> shell settings put global window_animation_scale 0
adb -s <serial> shell settings put global transition_animation_scale 0
adb -s <serial> shell settings put global animator_duration_scale 0
```

計測が終わったら 1.0 に戻します。

```powershell
adb -s <serial> shell settings put global window_animation_scale 1.0
adb -s <serial> shell settings put global transition_animation_scale 1.0
adb -s <serial> shell settings put global animator_duration_scale 1.0
```

## スクリプト

対象アプリは各スクリプトの `APPS` に定義しています（Pictobi / Google フォト / 標準フォト）。

| スクリプト | 測るもの |
| --- | --- |
| `compare-start.ps1` | コールド起動・ウォーム起動の時間（`am start -W` の TotalTime） |
| `compare_frames.py` | 起動後、描画が落ち着くまでの時間と最初の 2 秒の fps |
| `compare_jank.py` | スクロール中のジャンク率とフレーム時間のパーセンタイル |
| `compare_open.py` | 画像を開いてから描画が落ち着くまでの時間 |
| `compare_mem.ps1` | 起動して一覧を少し動かしたあとのメモリ（PSS） |

### 起動時間

```powershell
powershell -ExecutionPolicy Bypass -File scripts\perf-compare\compare-start.ps1 -Serial <serial> -Rounds 5
```

各ラウンドでコールド起動（`am force-stop` → 4 秒待機 → `am start -W`）と、
ウォーム起動（HOME → 3 秒 → 再表示）を全アプリについて順番に測ります。
`startup.csv` に生データを出力します。

### 描画が落ち着くまで

```powershell
python scripts\perf-compare\compare_frames.py --serial <serial> --app pictobi --runs 3
```

`screencap` は Wi-Fi ADB では 1 枚数秒かかり時系列解析に使えません。
代わりに `dumpsys gfxinfo` の `Total frames rendered` を 50ms 間隔で読み、
**フレーム数が最後に増えた時刻**を「描画が落ち着いた時刻」としています。

`am start -W` の TotalTime は「最初のフレームが出るまで」なので、アプリによっては
一覧の中身がまだ空の状態で返ります。この 2 つを並べると差が分かります。

### スクロールのジャンク

```powershell
# 一覧をそのままスクロールする場合
python scripts\perf-compare\compare_jank.py --serial <serial> --app oppo --swipes 10

# 起動後にフォルダを開いてからスクロールする場合（Pictobi など）
python scripts\perf-compare\compare_jank.py --serial <serial> --app pictobi --tap 516,940 --after-tap 6
```

`dumpsys gfxinfo` をリセットしてから 10 回スワイプし、ジャンク率・p50/p90/p95/p99・
slowUI / slowBitmap / slowDraw を表示します。

`--tap` の座標は端末や解像度で変わるため、`scripts\ui.ps1` や `scripts\ui_find.py` で
実際の要素の座標を確認してから指定してください。

### 画像を開くまで

```powershell
python scripts\perf-compare\compare_open.py --serial <serial> --app pictobi --runs 3
```

Google フォトのようにサムネイルの並びが固定でないアプリは、
`uiautomator dump` から写真要素（content-desc が「…に撮影した写真」）の座標を拾ってタップします。

### メモリ

```powershell
powershell -ExecutionPolicy Bypass -File scripts\perf-compare\compare_mem.ps1 -Serial <serial>
```

起動 → 10 秒待機 → 2 回スワイプ → `dumpsys meminfo <pid>` の TOTAL PSS を読みます。

## 注意

- **比較対象のワークロードは完全には揃いません。** Pictobi は「特定フォルダのグリッド」、
  Google フォトは「ホーム（クラウドを含む最近の写真）」、標準フォトは「全件タイムライン」を
  表示している状態で測っています。数値はその前提で読んでください。
- 端末の状態（空き容量・発熱・バックグラウンドの処理）で値は変わります。
  同じ端末・同じ日・同じ順序で測り、複数回の中央値を比べてください。
- 結果を公開するときは、端末・OS・アプリのバージョン・計測日・回数を必ず添えてください。
