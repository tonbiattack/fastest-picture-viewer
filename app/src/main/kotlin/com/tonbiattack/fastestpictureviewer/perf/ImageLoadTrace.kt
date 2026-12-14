package com.tonbiattack.fastestpictureviewer.perf

import android.os.SystemClock
import android.util.Log
import com.tonbiattack.fastestpictureviewer.BuildConfig

/**
 * 画像読み込みの記録 (Issue #187)。
 *
 * 集計は [ImageLoadAggregator]（端末不要の純粋ロジック）に任せ、ここでは
 * logcat への出力とシナリオ（計測区間）の管理だけを行う。
 *
 * [BuildConfig.PERF_TRACE] が false のときは即 return する。リリースビルドでは
 * 定数畳み込みで無効になり、通常利用のオーバーヘッドは実質ゼロ。
 *
 * 出力形式（logcat、タグ FPV-Image）:
 *   scenario_begin name=grid_scroll
 *   img surface=grid result=mem total=12 wait=0 decode=0 bytes=34567 id=1234
 *   cache mem=1234567 mem_max=8388608 disk=2345678 disk_max=5033164
 *   stats surface=grid req=120 mem=80 ...
 *   scenario_end name=grid_scroll ms=8123
 *
 * **個人情報を含めない**: 画像のファイル名・URI・キャッシュキーは出さない。
 * MediaStore の ID とサイズ、所要時間だけを出す。
 */
object ImageLoadTrace {

    /** 計測用のタグ。scripts 側がこの文字列で抽出する */
    const val TAG = "FPV-Image"

    /** 有効か。リリースビルドでは false 固定（-Pfpv.perfTrace=true で有効化できる） */
    val enabled: Boolean get() = BuildConfig.PERF_TRACE

    /** 集計。計測が無効でも参照できるよう常に持つ（記録されないだけ） */
    private val aggregator = ImageLoadAggregator()

    /** 現在のシナリオ名。開始前は "-" */
    @Volatile
    var scenario: String = "-"
        private set

    /** シナリオ開始時刻（elapsedRealtime） */
    @Volatile
    private var scenarioStartedAt: Long = 0

    /** android.util.Log が使えるか（純粋な単体テストでは使えない） */
    @Volatile
    private var loggingAvailable: Boolean = true

    /** シナリオ（計測区間）を開始する。集計はリセットする */
    fun begin(name: String) {
        if (!BuildConfig.PERF_TRACE) return
        aggregator.reset()
        scenario = name
        scenarioStartedAt = SystemClock.elapsedRealtime()
        log("scenario_begin name=$name")
    }

    /** シナリオを終了し、集計を出力する */
    fun end() {
        if (!BuildConfig.PERF_TRACE) return
        val elapsed = if (scenarioStartedAt > 0) {
            SystemClock.elapsedRealtime() - scenarioStartedAt
        } else {
            -1
        }
        log("scenario_end name=$scenario ms=$elapsed")
        dumpStats()
        scenario = "-"
        scenarioStartedAt = 0
    }

    /** 現在の集計を出力する（シナリオを終えずに途中経過を見る） */
    fun dump() {
        if (!BuildConfig.PERF_TRACE) return
        log("scenario_dump name=$scenario")
        dumpStats()
    }

    /** 集計をリセットする */
    fun reset() {
        aggregator.reset()
    }

    /** 1 件の読み込みを記録する。Coil のコールバックから呼ぶ */
    fun onRecord(record: ImageLoadRecord) {
        if (!BuildConfig.PERF_TRACE) return
        aggregator.record(record)
        log(
            "img surface=${record.surface.wireName} result=${record.result.wireName}" +
                " total=${record.totalMs} wait=${record.waitMs} decode=${record.decodeMs}" +
                " bytes=${record.bytes} id=${record.mediaId ?: -1}"
        )
    }

    /**
     * キャッシュの大きさを記録する。
     *
     * Coil 2 は削除（evict）のコールバックを公開していないため、削除回数は
     * 取得できない。容量と使用量だけを記録し、削除は「推定できない」と扱う。
     */
    fun onCacheSizes(memorySize: Int, memoryMax: Int, diskSize: Long, diskMax: Long) {
        if (!BuildConfig.PERF_TRACE) return
        log("cache mem=$memorySize mem_max=$memoryMax disk=$diskSize disk_max=$diskMax")
    }

    /** 追跡中の先読みキー数（未使用先読みの推定） */
    fun trackedPrefetchCount(): Int = aggregator.trackedPrefetchCount()

    private fun dumpStats() {
        aggregator.snapshot().forEach { log(it.toLogLine()) }
    }

    private fun log(message: String) {
        if (!loggingAvailable) return
        try {
            Log.i(TAG, message)
        } catch (t: Throwable) {
            // android.util.Log が使えない環境（純粋な単体テスト）では以後出力しない
            loggingAvailable = false
        }
    }
}
