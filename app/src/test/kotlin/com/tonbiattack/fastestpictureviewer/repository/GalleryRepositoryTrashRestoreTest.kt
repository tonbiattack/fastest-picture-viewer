package com.tonbiattack.fastestpictureviewer.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tonbiattack.fastestpictureviewer.data.AppDatabase
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.data.MediaStoreScanner
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * ゴミ箱から復元した画像が自動同期で一覧に戻ることのテスト (Issue #206)。
 *
 * 復元時は _id も DATE_MODIFIED も変わらないため、日時ベースの差分走査では
 * 見つからない。削除時に記録した ID を直接問い合わせて取り込む。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class GalleryRepositoryTrashRestoreTest {

    private lateinit var db: AppDatabase
    private lateinit var context: Context

    /** MediaStore の現在の中身と世代番号を差し替えられるスキャナ */
    private class FakeScanner(context: Context) : MediaStoreScanner(context) {
        var items: List<ImageItem> = emptyList()
        var generationValue: Long? = 1L
        var idQuerySucceeds: Boolean = true
        var idQueryCount: Int = 0

        override fun volumes(): List<String> = listOf("test-volume")
        override fun mountedVolumes(): Set<String> = setOf("test-volume")
        override fun generation(volumeName: String): Long? = generationValue

        override suspend fun scanBatched(
            volumeName: String,
            modifiedAfterSec: Long?,
            batchSize: Int,
            onBatch: suspend (List<ImageItem>) -> Unit
        ): Boolean {
            val matched = if (modifiedAfterSec == null) {
                items
            } else {
                items.filter { it.dateModifiedSec >= modifiedAfterSec }
            }
            matched.chunked(batchSize).forEach { onBatch(it) }
            return true
        }

        override suspend fun scanIdsBatched(
            volumeName: String,
            mediaIds: Collection<Long>,
            batchSize: Int,
            onBatch: suspend (List<ImageItem>) -> Unit
        ): Boolean {
            idQueryCount++
            if (!idQuerySucceeds) return false
            val wanted = mediaIds.toSet()
            items.filter { it.mediaId in wanted }
                .chunked(batchSize)
                .forEach { onBatch(it) }
            return true
        }
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = AppDatabase.buildInMemory(context)
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun item(id: Long, dateModifiedSec: Long = 100L): ImageItem = ImageItem(
        id = "content://media/test-volume/images/media/$id",
        mediaId = id,
        volumeName = "test-volume",
        uri = "content://media/test-volume/images/media/$id",
        displayName = "IMG_$id.jpg",
        sortName = "img_$id.jpg",
        relativePath = "DCIM/Camera/",
        folderKey = "test-volume:DCIM/Camera/",
        folderName = "Camera",
        dateModifiedSec = dateModifiedSec,
        size = 100L,
        mimeType = "image/jpeg",
        width = 100,
        height = 100,
        naturalSortKey = ""
    )

    private fun repository(scanner: FakeScanner, now: () -> Long): GalleryRepositoryImpl =
        GalleryRepositoryImpl(
            db = db,
            scanner = scanner,
            nowSeconds = now,
            mountedVolumesProvider = { setOf("test-volume") }
        )

    @Test
    fun `ゴミ箱から復元された画像が自動同期で一覧に戻る`() = runTest {
        val scanner = FakeScanner(context)
        val first = item(1)
        val second = item(2)
        scanner.items = listOf(first, second)
        val repository = repository(scanner) { 10_000L }
        repository.sync(SyncMode.FULL, canDelete = true)
        assertEquals(2L, db.imageItemDao().count())

        // ゴミ箱へ移動した直後（アプリの一覧から消える）
        scanner.items = listOf(second)
        scanner.generationValue = 2L
        repository.forgetDeletedImages(listOf(first.id))
        assertEquals(1L, db.imageItemDao().count())
        assertEquals(1L, db.recentlyRemovedImageDao().count())

        // 端末側で復元。_id も DATE_MODIFIED も元のままなので差分走査の日時条件から外れる
        scanner.items = listOf(first, second)
        scanner.generationValue = 3L
        val result = repository.sync(SyncMode.AUTO, canDelete = true)

        assertEquals(1, result.addedCount)
        assertEquals(0, result.removedCount)
        assertEquals(2L, db.imageItemDao().count())
        assertTrue(db.imageItemDao().getImagesByIds(listOf(first.id)).isNotEmpty())
        assertEquals(0L, db.recentlyRemovedImageDao().count())
        assertEquals(1L, db.folderSummaryCacheDao().countSummaries())
    }

    @Test
    fun `空になったフォルダも復元された画像が戻ると一覧に復帰する`() = runTest {
        val scanner = FakeScanner(context)
        val only = item(1)
        // 別フォルダに画像を残し、DB が空になって全件走査にならない状況を作る
        val other = item(2).copy(
            id = "content://media/test-volume/images/media/2",
            relativePath = "DCIM/Other/",
            folderKey = "test-volume:DCIM/Other/",
            folderName = "Other"
        )
        scanner.items = listOf(only, other)
        val repository = repository(scanner) { 10_000L }
        repository.sync(SyncMode.FULL, canDelete = true)

        scanner.items = listOf(other)
        scanner.generationValue = 2L
        repository.forgetDeletedImages(listOf(only.id))
        assertEquals(1L, db.imageItemDao().count())
        assertEquals(1L, db.folderSummaryCacheDao().countSummaries())

        scanner.items = listOf(only, other)
        scanner.generationValue = 3L
        val result = repository.sync(SyncMode.AUTO, canDelete = true)

        assertEquals(1, result.addedCount)
        assertEquals(2L, db.imageItemDao().count())
        assertEquals(2L, db.folderSummaryCacheDao().countSummaries())
    }

    @Test
    fun `復元確認の問い合わせに失敗しても記録を残し次の同期で戻す`() = runTest {
        val scanner = FakeScanner(context)
        val only = item(1)
        val anchor = item(2)
        scanner.items = listOf(only, anchor)
        val repository = repository(scanner) { 10_000L }
        repository.sync(SyncMode.FULL, canDelete = true)

        scanner.items = listOf(anchor)
        scanner.generationValue = 2L
        repository.forgetDeletedImages(listOf(only.id))
        scanner.items = listOf(only, anchor)
        scanner.generationValue = 3L
        scanner.idQuerySucceeds = false

        val failed = repository.sync(SyncMode.AUTO, canDelete = true)
        assertEquals(0, failed.addedCount)
        assertEquals(1L, db.imageItemDao().count())
        assertEquals(1L, db.recentlyRemovedImageDao().count())

        // 世代番号は前回の問い合わせで進んでいても、記録が残っているので再確認する
        scanner.idQuerySucceeds = true
        val retried = repository.sync(SyncMode.AUTO, canDelete = true)
        assertEquals(1, retried.addedCount)
        assertEquals(2L, db.imageItemDao().count())
        assertEquals(0L, db.recentlyRemovedImageDao().count())
    }

    @Test
    fun `まだ復元されていない画像の記録は残す`() = runTest {
        val scanner = FakeScanner(context)
        val only = item(1)
        val anchor = item(2)
        scanner.items = listOf(only, anchor)
        val repository = repository(scanner) { 10_000L }
        repository.sync(SyncMode.FULL, canDelete = true)

        scanner.items = listOf(anchor)
        scanner.generationValue = 2L
        repository.forgetDeletedImages(listOf(only.id))
        scanner.generationValue = 3L

        val result = repository.sync(SyncMode.AUTO, canDelete = true)
        assertEquals(0, result.addedCount)
        assertEquals(1L, db.imageItemDao().count())
        assertEquals(1L, db.recentlyRemovedImageDao().count())

        // 復元されたら次の同期で取り込み、記録を外す
        scanner.items = listOf(only, anchor)
        scanner.generationValue = 4L
        val restored = repository.sync(SyncMode.AUTO, canDelete = true)
        assertEquals(1, restored.addedCount)
        assertEquals(2L, db.imageItemDao().count())
        assertEquals(0L, db.recentlyRemovedImageDao().count())
    }
}
