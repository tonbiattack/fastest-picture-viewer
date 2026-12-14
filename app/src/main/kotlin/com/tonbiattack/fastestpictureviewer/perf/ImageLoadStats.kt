package com.tonbiattack.fastestpictureviewer.perf

/**
 * 画像読み込みの計測と集計 (Issue #187)。
 *
 * キャッシュが効いているかを「体感」ではなく数で判断するため、Coil の
 * 読み込み 1 件ごとに「どこから返ったか」「何ミリ秒かかったか」を記録する。
 *
 * このファイルは端末を必要としない純粋ロジックにして、CI の単体テストで
 * 集計の境界を固定する（集計を間違えると原因の判断を誤るため）。
 *
 * 観測できない値（ディスクキャッシュの削除回数など）はここでは持たない。
 * 推定値は [ImageLoadSummary] のコメントで「推定」と明記する。
 */

/** 画像読み込みの発生源。画面ごとに計測を分離するために使う */
enum class ImageLoadSurface(val wireName: String) {
    /** フォルダ一覧の代表サムネイル */
    FOLDER_LIST("folder_list"),

    /** フォルダ内の画像グリッド */
    GRID("grid"),

    /** 全画面ビューアの表示（需要アクセス） */
    VIEWER("viewer"),

    /** ビューアの前後画像の先読み */
    VIEWER_PREFETCH("viewer_prefetch"),

    /** それ以外（分類漏れの検出用） */
    OTHER("other");

    companion object {
        /** ログの値を復元する。未知の値は [OTHER] にする */
        fun fromWire(value: String?): ImageLoadSurface =
            entries.firstOrNull { it.wireName == value } ?: OTHER
    }
}

/** 読み込み結果。どこから返ったか */
enum class ImageLoadResult(val wireName: String) {
    /** メモリキャッシュから返った（デコード・取得なし） */
    MEMORY("mem"),

    /** ディスクキャッシュから返った（取得なし・デコードあり） */
    DISK("disk"),

    /** 元データ（MediaStore）から取得した */
    SOURCE("source"),

    /** 途中でキャンセルされた */
    CANCELLED("cancel"),

    /** 失敗した */
    ERROR("error");

    /** 完了して画像を返せたか */
    val completed: Boolean get() = this == MEMORY || this == DISK || this == SOURCE

    companion object {
        fun fromWire(value: String?): ImageLoadResult? =
            entries.firstOrNull { it.wireName == value }
    }
}

/**
 * 1 件分の読み込み記録。
 *
 * [bytes] は元画像のバイト数（MediaStore の SIZE）。バイトヒット率の算出に使う。
 * 実際にキャッシュへ載ったバイト数ではないため、バイトヒット率は推定値になる。
 *
 * [key] はキャッシュキー（URI を含む）。**ログには出さない**。先読みと需要の
 * 突き合わせにだけ使う。ファイル名・URI を外部に出さないための区別。
 */
data class ImageLoadRecord(
    val surface: ImageLoadSurface,
    val result: ImageLoadResult,
    val totalMs: Long,
    val waitMs: Long,
    val decodeMs: Long,
    val bytes: Long,
    val key: String? = null,
    val mediaId: Long? = null
)

/**
 * 画面（発生源）ごとの集計結果。
 *
 * @property requests 完了した読み込みの件数（キャンセル・失敗を除く）
 * @property memoryHitRate 完了件数のうちメモリキャッシュから返った割合（%）
 * @property diskHitRate 完了件数のうちディスクキャッシュから返った割合（%）
 * @property byteHitRate 完了件数の元画像バイト数のうち、キャッシュから返った割合（%）。
 *   **推定**（キャッシュに載った実バイト数ではなく、元画像のサイズで重み付けした値）
 * @property prefetchCompleted 先読みの完了件数
 * @property prefetchUsed 先読みしたキーが、その後の需要アクセスでメモリヒットした件数
 * @property unusedPrefetch 先読みしたが需要で使われていないキーの数。
 *   **推定**（まだ使われる可能性がある。計測終了時点の残数）
 */
data class ImageLoadSummary(
    /** null は全体 */
    val surface: ImageLoadSurface?,
    val requests: Long,
    val memoryHits: Long,
    val diskHits: Long,
    val sourceLoads: Long,
    val cancelled: Long,
    val errors: Long,
    val memoryHitRate: Double,
    val diskHitRate: Double,
    val byteHitRate: Double,
    val latencyP50Ms: Long?,
    val latencyP95Ms: Long?,
    val latencyP99Ms: Long?,
    val decodeP50Ms: Long?,
    val decodeP95Ms: Long?,
    val waitP95Ms: Long?,
    val prefetchCompleted: Long,
    val prefetchUsed: Long,
    val prefetchHitRate: Double?,
    val unusedPrefetch: Int
) {

    /** 集計を 1 行のログにする。scripts 側がこの形式を読む */
    fun toLogLine(): String = buildString {
        append("stats surface=")
        append(surface?.wireName ?: "all")
        append(" req=").append(requests)
        append(" mem=").append(memoryHits)
        append(" disk=").append(diskHits)
        append(" src=").append(sourceLoads)
        append(" cancel=").append(cancelled)
        append(" err=").append(errors)
        append(" mem_rate=").append(formatRate(memoryHitRate))
        append(" disk_rate=").append(formatRate(diskHitRate))
        append(" byte_rate=").append(formatRate(byteHitRate))
        append(" p50=").append(latencyP50Ms ?: -1)
        append(" p95=").append(latencyP95Ms ?: -1)
        append(" p99=").append(latencyP99Ms ?: -1)
        append(" dec_p50=").append(decodeP50Ms ?: -1)
        append(" dec_p95=").append(decodeP95Ms ?: -1)
        append(" wait_p95=").append(waitP95Ms ?: -1)
        append(" pf_done=").append(prefetchCompleted)
        append(" pf_used=").append(prefetchUsed)
        append(" pf_rate=").append(prefetchHitRate?.let { formatRate(it) } ?: "-1")
        append(" pf_unused=").append(unusedPrefetch)
    }

    companion object {
        /** 小数第 1 位まで。ロケールに依存させない（カンマ小数点を避ける） */
        fun formatRate(value: Double): String =
            String.format(java.util.Locale.US, "%.1f", value)
    }
}

/**
 * 読み込み記録を集計する。
 *
 * スレッドセーフ。Coil のコールバックは複数のスレッドから来るため、
 * [record] と [snapshot] は同期して呼ぶ。
 *
 * @param maxSamples レイテンシの分布に保持する最大件数。超えた分は捨てる
 *   （長時間の閲覧でメモリを食い潰さないため。件数は別途数える）
 * @param maxTrackedPrefetch 先読みキーの追跡数。超えたら古いものから捨てる
 */
class ImageLoadAggregator(
    private val maxSamples: Int = DEFAULT_MAX_SAMPLES,
    private val maxTrackedPrefetch: Int = DEFAULT_MAX_TRACKED_PREFETCH
) {

    /** 1 つの発生源の集計途中の値 */
    private inner class Bucket {
        var requests = 0L
        var memoryHits = 0L
        var diskHits = 0L
        var sourceLoads = 0L
        var cancelled = 0L
        var errors = 0L
        var cacheBytes = 0L
        var totalBytes = 0L
        val latency = ArrayList<Long>(64)
        val decode = ArrayList<Long>(64)
        val wait = ArrayList<Long>(64)
        var prefetchCompleted = 0L
        var prefetchUsed = 0L

        fun addLatency(value: Long) {
            if (latency.size < maxSamples) latency.add(value)
        }

        fun addDecode(value: Long) {
            if (decode.size < maxSamples) decode.add(value)
        }

        fun addWait(value: Long) {
            if (wait.size < maxSamples) wait.add(value)
        }
    }

    private val buckets = HashMap<ImageLoadSurface, Bucket>(ImageLoadSurface.entries.size)
    private val total = Bucket()

    /**
     * 先読みしたキー。需要アクセスでメモリヒットしたら取り除き、使用済みとして数える。
     * 挿入順を保つため LinkedHashSet を使う。
     */
    private val prefetchKeys = LinkedHashSet<String>()

    /** 1 件を記録する。計測が無効なときに呼ばれない前提（呼ばれても害はない） */
    @Synchronized
    fun record(record: ImageLoadRecord) {
        val bucket = buckets.getOrPut(record.surface) { Bucket() }
        apply(bucket, record)
        apply(total, record)

        // 先読みと需要の突き合わせ（キーがある場合だけ）
        val key = record.key
        if (key != null) {
            when {
                record.surface == ImageLoadSurface.VIEWER_PREFETCH && record.result.completed -> {
                    if (prefetchKeys.size >= maxTrackedPrefetch) {
                        // 追跡しきれない分は古いものから捨てる。未使用の推定からも外れる
                        prefetchKeys.firstOrNull()?.let { prefetchKeys.remove(it) }
                    }
                    prefetchKeys.add(key)
                }
                record.surface == ImageLoadSurface.VIEWER &&
                    record.result == ImageLoadResult.MEMORY &&
                    prefetchKeys.remove(key) -> {
                    bucket.prefetchUsed++
                    total.prefetchUsed++
                }
            }
        }
    }

    private fun apply(bucket: Bucket, record: ImageLoadRecord) {
        when (record.result) {
            ImageLoadResult.MEMORY -> {
                bucket.memoryHits++
                bucket.cacheBytes += record.bytes
                bucket.totalBytes += record.bytes
            }
            ImageLoadResult.DISK -> {
                bucket.diskHits++
                bucket.cacheBytes += record.bytes
                bucket.totalBytes += record.bytes
            }
            ImageLoadResult.SOURCE -> {
                bucket.sourceLoads++
                bucket.totalBytes += record.bytes
            }
            ImageLoadResult.CANCELLED -> bucket.cancelled++
            ImageLoadResult.ERROR -> bucket.errors++
        }
        if (record.result.completed) {
            bucket.requests++
            bucket.addLatency(record.totalMs)
            bucket.addDecode(record.decodeMs)
            bucket.addWait(record.waitMs)
        }
        if (record.surface == ImageLoadSurface.VIEWER_PREFETCH && record.result.completed) {
            bucket.prefetchCompleted++
        }
    }

    /** 発生源ごとの集計と全体の集計を返す。全体は最後の要素 */
    @Synchronized
    fun snapshot(): List<ImageLoadSummary> {
        val summaries = ImageLoadSurface.entries.mapNotNull { surface ->
            val bucket = buckets[surface] ?: return@mapNotNull null
            summarize(surface, bucket)
        }.toMutableList()
        summaries.add(summarize(null, total))
        return summaries
    }

    /** 集計をリセットする。先読みの追跡も消す */
    @Synchronized
    fun reset() {
        buckets.clear()
        resetBucket(total)
        prefetchKeys.clear()
    }

    private fun resetBucket(bucket: Bucket) {
        bucket.requests = 0
        bucket.memoryHits = 0
        bucket.diskHits = 0
        bucket.sourceLoads = 0
        bucket.cancelled = 0
        bucket.errors = 0
        bucket.cacheBytes = 0
        bucket.totalBytes = 0
        bucket.latency.clear()
        bucket.decode.clear()
        bucket.wait.clear()
        bucket.prefetchCompleted = 0
        bucket.prefetchUsed = 0
    }

    /** 追跡中の先読みキー数（推定の未使用先読み） */
    @Synchronized
    fun trackedPrefetchCount(): Int = prefetchKeys.size

    private fun summarize(surface: ImageLoadSurface?, bucket: Bucket): ImageLoadSummary {
        val requests = bucket.requests
        val prefetchHitRate = if (bucket.prefetchCompleted > 0) {
            bucket.prefetchUsed * 100.0 / bucket.prefetchCompleted
        } else {
            null
        }
        return ImageLoadSummary(
            surface = surface,
            requests = requests,
            memoryHits = bucket.memoryHits,
            diskHits = bucket.diskHits,
            sourceLoads = bucket.sourceLoads,
            cancelled = bucket.cancelled,
            errors = bucket.errors,
            memoryHitRate = rate(bucket.memoryHits, requests),
            diskHitRate = rate(bucket.diskHits, requests),
            byteHitRate = rate(bucket.cacheBytes, bucket.totalBytes),
            latencyP50Ms = percentile(bucket.latency, 50.0),
            latencyP95Ms = percentile(bucket.latency, 95.0),
            latencyP99Ms = percentile(bucket.latency, 99.0),
            decodeP50Ms = percentile(bucket.decode, 50.0),
            decodeP95Ms = percentile(bucket.decode, 95.0),
            waitP95Ms = percentile(bucket.wait, 95.0),
            prefetchCompleted = bucket.prefetchCompleted,
            prefetchUsed = bucket.prefetchUsed,
            prefetchHitRate = prefetchHitRate,
            // 先読みしてまだ需要で使われていないキー。全体の集計のときだけ意味がある
            unusedPrefetch = if (surface == null) prefetchKeys.size else 0
        )
    }

    private fun rate(part: Long, whole: Long): Double =
        if (whole <= 0) 0.0 else part * 100.0 / whole

    private fun percentile(values: List<Long>, p: Double): Long? {
        if (values.isEmpty()) return null
        return BenchmarkStats.percentile(values.sorted(), p)
    }

    companion object {
        /** レイテンシの保持件数。1 件 8 バイトなので数万件でも数 MB に収まる */
        const val DEFAULT_MAX_SAMPLES = 4096

        /** 先読みキーの追跡数 */
        const val DEFAULT_MAX_TRACKED_PREFETCH = 512
    }
}
