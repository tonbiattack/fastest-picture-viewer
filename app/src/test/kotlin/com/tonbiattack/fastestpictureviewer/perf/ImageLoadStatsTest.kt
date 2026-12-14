package com.tonbiattack.fastestpictureviewer.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 画像読み込みの集計のテスト (Issue #187)。
 *
 * 集計を間違えると「キャッシュが効いていない」と誤判断して、不要な最適化に
 * 進んでしまう。率・パーセンタイル・先読みの突き合わせの境界を固定する。
 */
class ImageLoadStatsTest {

    private fun record(
        surface: ImageLoadSurface = ImageLoadSurface.GRID,
        result: ImageLoadResult = ImageLoadResult.MEMORY,
        totalMs: Long = 10,
        waitMs: Long = 0,
        decodeMs: Long = 0,
        bytes: Long = 1000,
        key: String? = null,
        mediaId: Long? = 1
    ) = ImageLoadRecord(
        surface = surface,
        result = result,
        totalMs = totalMs,
        waitMs = waitMs,
        decodeMs = decodeMs,
        bytes = bytes,
        key = key,
        mediaId = mediaId
    )

    private fun ImageLoadAggregator.summaryOf(surface: ImageLoadSurface?): ImageLoadSummary =
        snapshot().first { it.surface == surface }

    @Test
    fun `メモリとディスクと元データの率を出す`() {
        val aggregator = ImageLoadAggregator()
        repeat(6) { aggregator.record(record(result = ImageLoadResult.MEMORY, bytes = 100)) }
        repeat(3) { aggregator.record(record(result = ImageLoadResult.DISK, bytes = 100)) }
        aggregator.record(record(result = ImageLoadResult.SOURCE, bytes = 100))

        val summary = aggregator.summaryOf(ImageLoadSurface.GRID)
        assertEquals(10L, summary.requests)
        assertEquals(6L, summary.memoryHits)
        assertEquals(3L, summary.diskHits)
        assertEquals(1L, summary.sourceLoads)
        assertEquals(60.0, summary.memoryHitRate, 0.001)
        assertEquals(30.0, summary.diskHitRate, 0.001)
        // キャッシュから返った 9 件分のバイト / 完了 10 件分
        assertEquals(90.0, summary.byteHitRate, 0.001)
    }

    @Test
    fun `バイトヒット率はサイズで重み付けする`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(record(result = ImageLoadResult.MEMORY, bytes = 900))
        aggregator.record(record(result = ImageLoadResult.SOURCE, bytes = 100))

        assertEquals(90.0, aggregator.summaryOf(ImageLoadSurface.GRID).byteHitRate, 0.001)
    }

    @Test
    fun `キャンセルと失敗は完了件数に含めない`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(record(result = ImageLoadResult.MEMORY))
        aggregator.record(record(result = ImageLoadResult.CANCELLED, totalMs = 500))
        aggregator.record(record(result = ImageLoadResult.ERROR, totalMs = 900))

        val summary = aggregator.summaryOf(ImageLoadSurface.GRID)
        assertEquals(1L, summary.requests)
        assertEquals(1L, summary.cancelled)
        assertEquals(1L, summary.errors)
        // キャンセル・失敗の所要時間はレイテンシ分布に入れない
        assertEquals(10L, summary.latencyP99Ms)
    }

    @Test
    fun `パーセンタイルは実測値だけを返す`() {
        val aggregator = ImageLoadAggregator()
        listOf(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 100L)
            .forEach { aggregator.record(record(totalMs = it, decodeMs = it / 2)) }

        val summary = aggregator.summaryOf(ImageLoadSurface.GRID)
        assertEquals(50L, summary.latencyP50Ms)
        assertEquals(100L, summary.latencyP95Ms)
        assertEquals(100L, summary.latencyP99Ms)
        assertEquals(25L, summary.decodeP50Ms)
    }

    @Test
    fun `発生源ごとに分けて集計し全体は最後に来る`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(record(surface = ImageLoadSurface.FOLDER_LIST))
        aggregator.record(record(surface = ImageLoadSurface.GRID))
        aggregator.record(record(surface = ImageLoadSurface.GRID))
        aggregator.record(record(surface = ImageLoadSurface.VIEWER))

        val snapshot = aggregator.snapshot()
        assertEquals(3, snapshot.count { it.surface != null })
        assertEquals(2L, snapshot.first { it.surface == ImageLoadSurface.GRID }.requests)
        assertEquals(1L, snapshot.first { it.surface == ImageLoadSurface.FOLDER_LIST }.requests)
        val all = snapshot.last()
        assertNull(all.surface)
        assertEquals(4L, all.requests)
    }

    @Test
    fun `先読みが需要でメモリヒットしたら使用済みとして数える`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(
            record(
                surface = ImageLoadSurface.VIEWER_PREFETCH,
                result = ImageLoadResult.SOURCE,
                key = "a"
            )
        )
        aggregator.record(
            record(
                surface = ImageLoadSurface.VIEWER_PREFETCH,
                result = ImageLoadResult.SOURCE,
                key = "b"
            )
        )
        // a は需要でメモリヒット、b は使われない
        aggregator.record(record(surface = ImageLoadSurface.VIEWER, result = ImageLoadResult.MEMORY, key = "a"))

        val viewer = aggregator.summaryOf(ImageLoadSurface.VIEWER)
        assertEquals(1L, viewer.prefetchUsed)
        val all = aggregator.summaryOf(null)
        assertEquals(2L, all.prefetchCompleted)
        assertEquals(1L, all.prefetchUsed)
        assertEquals(50.0, all.prefetchHitRate!!, 0.001)
        assertEquals(1, all.unusedPrefetch)
    }

    @Test
    fun `先読みのキャンセルは完了に数えない`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(
            record(surface = ImageLoadSurface.VIEWER_PREFETCH, result = ImageLoadResult.CANCELLED, key = "a")
        )

        val all = aggregator.summaryOf(null)
        assertEquals(0L, all.prefetchCompleted)
        assertNull(all.prefetchHitRate)
    }

    @Test
    fun `サンプル上限を超えても件数は数える`() {
        val aggregator = ImageLoadAggregator(maxSamples = 3)
        repeat(10) { aggregator.record(record(totalMs = it.toLong())) }

        val summary = aggregator.summaryOf(ImageLoadSurface.GRID)
        assertEquals(10L, summary.requests)
        assertNotNull(summary.latencyP50Ms)
        // 保持は先頭 3 件だけ。実測値の範囲内に収まる
        assertTrue(summary.latencyP99Ms!! <= 2L)
    }

    @Test
    fun `ログ行はASCIIで解析しやすい形式`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(record(result = ImageLoadResult.MEMORY, totalMs = 12))
        aggregator.record(record(result = ImageLoadResult.SOURCE, totalMs = 40))

        val line = aggregator.summaryOf(ImageLoadSurface.GRID).toLogLine()
        assertTrue(line.startsWith("stats surface=grid "))
        assertTrue(line.contains("req=2"))
        assertTrue(line.contains("mem_rate=50.0"))
        assertTrue(line.contains("p95=40"))
        // ロケール依存のカンマ小数点が混ざらない
        assertTrue(line.none { it.code > 127 })
    }

    @Test
    fun `resetで集計と先読みの追跡が消える`() {
        val aggregator = ImageLoadAggregator()
        aggregator.record(record(surface = ImageLoadSurface.VIEWER_PREFETCH, result = ImageLoadResult.SOURCE, key = "a"))
        assertEquals(1, aggregator.trackedPrefetchCount())

        aggregator.reset()

        assertEquals(0, aggregator.trackedPrefetchCount())
        assertEquals(0L, aggregator.summaryOf(null).requests)
        assertTrue(aggregator.snapshot().size == 1)
    }

    @Test
    fun `未知の発生源はOTHERに寄せる`() {
        assertEquals(ImageLoadSurface.OTHER, ImageLoadSurface.fromWire("unknown"))
        assertEquals(ImageLoadSurface.OTHER, ImageLoadSurface.fromWire(null))
        assertEquals(ImageLoadSurface.GRID, ImageLoadSurface.fromWire("grid"))
    }
}

