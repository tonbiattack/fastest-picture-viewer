package com.tonbiattack.fastestpictureviewer.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 削除要求の分割 (Issue #195)。
 *
 * OS に一度に渡せる件数には上限があるため、フォルダ全体を消すときは
 * 上限ごとに区切って順番に承認をもらう。ここではその区切り方を確かめる。
 */
class ImageDeletionQueueTest {

    private fun uris(count: Int): List<String> = (0 until count).map { "content://image/$it" }

    @Test
    fun `空のリストは何も返さない`() {
        val queue = ImageDeletionQueue(emptyList())

        assertEquals(0, queue.totalCount)
        assertFalse(queue.hasMore)
        assertEquals(0, queue.takenCount)
        assertEquals(emptyList<String>(), queue.take())
        assertEquals(0, queue.totalCount)
    }

    @Test
    fun `上限以下なら一度に全部渡す`() {
        val all = uris(3)
        val queue = ImageDeletionQueue(all)

        assertEquals(3, queue.totalCount)
        assertTrue(queue.hasMore)
        assertEquals(all, queue.take())
        assertEquals(3, queue.takenCount)
        assertFalse("全部渡した後も残っている", queue.hasMore)
        assertEquals(emptyList<String>(), queue.take())
    }

    @Test
    fun `上限を超えると分割して順番に渡す`() {
        val batch = 500
        val all = uris(batch + 1)
        val queue = ImageDeletionQueue(all, batchSize = batch)

        assertEquals(batch + 1, queue.totalCount)
        assertEquals(all.subList(0, batch), queue.take())
        assertTrue(queue.hasMore)
        assertEquals(all.subList(batch, batch + 1), queue.take())
        assertFalse(queue.hasMore)
        assertEquals(batch + 1, queue.takenCount)
    }

    @Test
    fun `上限ちょうどは1回で終わる`() {
        val queue = ImageDeletionQueue(uris(4), batchSize = 4)

        assertEquals(4, queue.take().size)
        assertFalse(queue.hasMore)
    }

    @Test
    fun `区切りの数だけバッチが続く`() {
        val queue = ImageDeletionQueue(uris(10), batchSize = 3)

        val sizes = mutableListOf<Int>()
        while (queue.hasMore) {
            sizes += queue.take().size
        }

        // 3, 3, 3, 1 の 4 回に分かれる
        assertEquals(listOf(3, 3, 3, 1), sizes)
    }
}
