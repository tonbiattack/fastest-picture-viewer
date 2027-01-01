package com.tonbiattack.fastestpictureviewer.ui.favorites

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** お気に入り画面のスクロール位置の読み書きテスト */
@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteScrollCoordinatorTest {

    private data class Saved(
        val listKey: String,
        val anchorKey: String?,
        val index: Int,
        val offsetPx: Int
    )

    private class Recorder {
        val saved = mutableListOf<Saved>()
        var loadCalls = 0
    }

    private fun coordinator(
        scope: CoroutineScope,
        recorder: Recorder,
        stored: FavoriteScrollRestore? = null,
        enabled: Boolean = true
    ) = FavoriteScrollCoordinator(
        scope = scope,
        load = {
            recorder.loadCalls += 1
            stored
        },
        save = { listKey, anchorKey, index, offsetPx ->
            recorder.saved += Saved(listKey, anchorKey, index, offsetPx)
        },
        isEnabled = { enabled }
    )

    @Test
    fun `保存済みの位置を読み込む`() = runTest {
        val recorder = Recorder()
        val target = coordinator(
            scope = this,
            recorder = recorder,
            stored = FavoriteScrollRestore(loaded = true, anchorKey = "img2", fallbackIndex = 1, offsetPx = 40)
        )

        target.restore(FavoriteScrollKeys.FOLDERS)
        advanceUntilIdle()

        assertEquals(
            FavoriteScrollRestore(loaded = true, anchorKey = "img2", fallbackIndex = 1, offsetPx = 40),
            target.restores.value[FavoriteScrollKeys.FOLDERS]
        )
    }

    @Test
    fun `保存が無くても読み込み済みにする`() = runTest {
        val recorder = Recorder()
        val target = coordinator(scope = this, recorder = recorder, stored = null)

        target.restore(FavoriteScrollKeys.ALL)
        advanceUntilIdle()

        assertTrue(target.restores.value.getValue(FavoriteScrollKeys.ALL).loaded)
    }

    @Test
    fun `同じ一覧を二度読み込まない`() = runTest {
        val recorder = Recorder()
        val target = coordinator(scope = this, recorder = recorder)

        target.restore(FavoriteScrollKeys.FOLDERS)
        advanceUntilIdle()
        target.restore(FavoriteScrollKeys.FOLDERS)
        advanceUntilIdle()

        assertEquals(1, recorder.loadCalls)
    }

    @Test
    fun `復元が無効なら位置を読み込まない`() = runTest {
        val recorder = Recorder()
        val target = coordinator(
            scope = this,
            recorder = recorder,
            stored = FavoriteScrollRestore(loaded = true, anchorKey = "img2", fallbackIndex = 1),
            enabled = false
        )

        target.restore(FavoriteScrollKeys.FOLDERS)
        advanceUntilIdle()

        assertEquals(0, recorder.loadCalls)
        // 読み込み済みにはして、待ち続けないようにする
        val restore = target.restores.value.getValue(FavoriteScrollKeys.FOLDERS)
        assertTrue(restore.loaded)
        assertEquals(null, restore.anchorKey)
    }

    @Test
    fun `スクロールが落ち着いてから最後の位置を一度だけ保存する`() = runTest {
        val recorder = Recorder()
        val target = coordinator(scope = this, recorder = recorder)

        target.onScroll(FavoriteScrollKeys.ALL, "img1", 1, 10)
        advanceTimeBy(300)
        target.onScroll(FavoriteScrollKeys.ALL, "img2", 2, 20)
        advanceUntilIdle()

        assertEquals(
            listOf(Saved(FavoriteScrollKeys.ALL, "img2", 2, 20)),
            recorder.saved
        )
    }

    @Test
    fun `保存した位置は復元情報にも反映される`() = runTest {
        val recorder = Recorder()
        val target = coordinator(
            scope = this,
            recorder = recorder,
            stored = FavoriteScrollRestore(
                loaded = true,
                anchorKey = "img1",
                fallbackIndex = 1,
                offsetPx = 10
            )
        )

        target.restore(FavoriteScrollKeys.ALL)
        advanceUntilIdle()
        target.onScroll(FavoriteScrollKeys.ALL, "img3", 3, 30)
        target.flushAllNow()

        assertEquals(
            FavoriteScrollRestore(
                loaded = true,
                anchorKey = "img3",
                fallbackIndex = 3,
                offsetPx = 30
            ),
            target.restores.value[FavoriteScrollKeys.ALL]
        )
    }

    @Test
    fun `画面離脱時の書き出しでも復元情報を更新する`() = runTest {
        val recorder = Recorder()
        val target = coordinator(scope = this, recorder = recorder)

        target.onScroll(FavoriteScrollKeys.FOLDERS, "folder-b", 4, 40)
        target.flushAll()
        advanceUntilIdle()

        assertEquals(
            FavoriteScrollRestore(
                loaded = true,
                anchorKey = "folder-b",
                fallbackIndex = 4,
                offsetPx = 40
            ),
            target.restores.value[FavoriteScrollKeys.FOLDERS]
        )
    }

    @Test
    fun `画面離脱時は待たずに書き出す`() = runTest {
        val recorder = Recorder()
        val target = coordinator(scope = this, recorder = recorder)

        target.onScroll(FavoriteScrollKeys.FOLDERS, "folder-a", 3, 0)
        target.flushAllNow()

        assertEquals(listOf(Saved(FavoriteScrollKeys.FOLDERS, "folder-a", 3, 0)), recorder.saved)
    }

    @Test
    fun `復元が無効なら位置を保存しない`() = runTest {
        val recorder = Recorder()
        val target = coordinator(scope = this, recorder = recorder, enabled = false)

        target.onScroll(FavoriteScrollKeys.ALL, "img1", 1, 0)
        target.flushAllNow()

        assertTrue(recorder.saved.isEmpty())
    }

    @Test
    fun `復元を無効にすると読み込み済みの位置を捨てる`() = runTest {
        val recorder = Recorder()
        val target = coordinator(
            scope = this,
            recorder = recorder,
            stored = FavoriteScrollRestore(loaded = true, anchorKey = "img2", fallbackIndex = 1)
        )

        target.restore(FavoriteScrollKeys.FOLDERS)
        advanceUntilIdle()
        target.reset()

        val restore = target.restores.value.getValue(FavoriteScrollKeys.FOLDERS)
        assertTrue(restore.loaded)
        assertEquals(null, restore.anchorKey)
        assertEquals(0, restore.offsetPx)
    }

    @Test
    fun `お気に入りの予約キーは通常のフォルダキーと重ならない`() {
        assertTrue(FavoriteScrollKeys.isReserved(FavoriteScrollKeys.FOLDERS))
        assertTrue(FavoriteScrollKeys.isReserved(FavoriteScrollKeys.ALL))
        assertTrue(FavoriteScrollKeys.isReserved(FavoriteScrollKeys.folder("v:Pictures/A/")))
        assertFalse(FavoriteScrollKeys.isReserved("v:Pictures/A/"))
        assertFalse(FavoriteScrollKeys.isReserved("_all_"))
        // 同じフォルダでも一覧の種類が違えば別のキーになる
        assertTrue(FavoriteScrollKeys.FOLDERS != FavoriteScrollKeys.ALL)
    }
}
