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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * フォルダ単体の読み直しのテスト (Issue #196)。
 *
 * フォルダを開いたまま引っ張ったときに、そのフォルダだけを MediaStore から取り直す。
 * 他のフォルダや、読めなかった場合の行を壊さないことを確認する。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class GalleryRepositoryFolderRefreshTest {

    private lateinit var db: AppDatabase
    private lateinit var context: Context

    /** フォルダ単位の走査だけを差し替えるスキャナ */
    private class FolderScanner(
        context: Context,
        private val allItems: List<ImageItem>,
        private val folderItems: List<ImageItem>,
        private val querySucceeds: Boolean = true,
        private val volumeReadable: Boolean = true
    ) : MediaStoreScanner(context) {
        override fun volumes(): List<String> = listOf("test-volume")
        override fun mountedVolumes(): Set<String> =
            if (volumeReadable) setOf("test-volume") else emptySet()

        override fun generation(volumeName: String): Long? = 1L

        override suspend fun scanBatched(
            volumeName: String,
            modifiedAfterSec: Long?,
            batchSize: Int,
            onBatch: suspend (List<ImageItem>) -> Unit
        ): Boolean {
            if (allItems.isNotEmpty()) onBatch(allItems)
            return true
        }

        override suspend fun scanFolderBatched(
            volumeName: String,
            relativePath: String,
            batchSize: Int,
            onBatch: suspend (List<ImageItem>) -> Unit
        ): Boolean {
            if (folderItems.isNotEmpty()) onBatch(folderItems)
            return querySucceeds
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

    private fun item(
        id: Long,
        folderKey: String = "test-volume:DCIM/Camera/",
        relativePath: String = "DCIM/Camera/"
    ): ImageItem = ImageItem(
        id = "content://media/test-volume/$relativePath$id",
        mediaId = id,
        volumeName = "test-volume",
        uri = "content://media/test-volume/$relativePath$id",
        displayName = "IMG_$id.jpg",
        sortName = "img_$id.jpg",
        relativePath = relativePath,
        folderKey = folderKey,
        folderName = "Camera",
        dateModifiedSec = 1000L,
        size = 100L,
        mimeType = "image/jpeg",
        width = 100,
        height = 100,
        naturalSortKey = ""
    )

    private fun repository(
        allItems: List<ImageItem>,
        folderItems: List<ImageItem>,
        querySucceeds: Boolean = true,
        volumeReadable: Boolean = true
    ): GalleryRepositoryImpl = GalleryRepositoryImpl(
        db = db,
        scanner = FolderScanner(
            context = context,
            allItems = allItems,
            folderItems = folderItems,
            querySucceeds = querySucceeds,
            volumeReadable = volumeReadable
        ),
        nowSeconds = { 1000L },
        mountedVolumesProvider = {
            if (volumeReadable) setOf("test-volume") else emptySet()
        }
    )

    @Test
    fun `読み直しで新しく見つかった画像を取り込む`() = runTest {
        val initial = repository((1L..3L).map { item(it) }, (1L..3L).map { item(it) })
        initial.sync(SyncMode.FULL, canDelete = true)
        assertEquals(3L, db.imageItemDao().count())

        val refresh = repository((1L..5L).map { item(it) }, (1L..5L).map { item(it) })
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = true)

        assertEquals(2, result.addedCount)
        assertEquals(0, result.updatedCount)
        assertEquals(0, result.removedCount)
        assertEquals(5L, db.imageItemDao().count())
        assertNull(result.failure)
        assertNull(result.skippedRemoval)
    }

    @Test
    fun `内容が変わった画像を再取り込みする`() = runTest {
        val initial = repository(listOf(item(1)), listOf(item(1)))
        initial.sync(SyncMode.FULL, canDelete = true)

        // 同じ ID のまま更新日時とサイズが変わる（アプリで上書き保存された写真）
        val updated = item(1).copy(dateModifiedSec = 2000L, size = 200L)
        val refresh = repository(listOf(updated), listOf(updated))
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = true)

        assertEquals(0, result.addedCount)
        assertEquals(1, result.updatedCount)
        assertEquals(
            2000L,
            db.imageItemDao().getImagesByIds(listOf(updated.id)).single().dateModifiedSec
        )
    }

    @Test
    fun `見つからなくなった画像は完全アクセスなら一覧から外す`() = runTest {
        val initial = repository((1L..5L).map { item(it) }, (1L..5L).map { item(it) })
        initial.sync(SyncMode.FULL, canDelete = true)

        val refresh = repository((1L..3L).map { item(it) }, (1L..3L).map { item(it) })
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = true)

        assertEquals(0, result.addedCount)
        assertEquals(2, result.removedCount)
        assertNull(result.skippedRemoval)
        assertEquals(3L, db.imageItemDao().count())
    }

    @Test
    fun `部分アクセスでは見つからない画像を一覧に残す`() = runTest {
        val initial = repository((1L..5L).map { item(it) }, (1L..5L).map { item(it) })
        initial.sync(SyncMode.FULL, canDelete = true)

        // 部分アクセスでは、アクセスできない写真がクエリに返らないだけかもしれない
        val refresh = repository((1L..3L).map { item(it) }, (1L..3L).map { item(it) })
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = false)

        assertEquals(0, result.removedCount)
        assertEquals(FolderRefreshPolicy.Reason.PARTIAL_ACCESS, result.skippedRemoval)
        assertEquals(5L, db.imageItemDao().count())
    }

    @Test
    fun `クエリに失敗したら一覧を残す`() = runTest {
        val initial = repository((1L..5L).map { item(it) }, (1L..5L).map { item(it) })
        initial.sync(SyncMode.FULL, canDelete = true)

        val refresh = repository(
            allItems = (1L..5L).map { item(it) },
            folderItems = emptyList(),
            querySucceeds = false
        )
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = true)

        assertEquals(FolderRefreshFailure.QUERY_FAILED, result.failure)
        assertEquals(0, result.removedCount)
        assertEquals(5L, db.imageItemDao().count())
    }

    @Test
    fun `ボリュームが読めないときは何もしない`() = runTest {
        val initial = repository((1L..5L).map { item(it) }, (1L..5L).map { item(it) })
        initial.sync(SyncMode.FULL, canDelete = true)

        val refresh = repository(
            allItems = emptyList(),
            folderItems = emptyList(),
            volumeReadable = false
        )
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = true)

        assertEquals(FolderRefreshFailure.VOLUME_UNAVAILABLE, result.failure)
        assertEquals(5L, db.imageItemDao().count())
    }

    @Test
    fun `読み直しは他のフォルダに影響しない`() = runTest {
        val camera = (1L..3L).map { item(it) }
        val others = (10L..12L).map {
            item(it, folderKey = "test-volume:Pictures/", relativePath = "Pictures/")
        }
        val initial = repository(camera + others, camera + others)
        initial.sync(SyncMode.FULL, canDelete = true)
        assertEquals(6L, db.imageItemDao().count())

        val refresh = repository(
            allItems = camera + others,
            folderItems = listOf(item(1))
        )
        val result = refresh.refreshFolder("test-volume:DCIM/Camera/", canDelete = true)

        // カメラのフォルダだけが 1 件になり、Pictures はそのまま
        assertEquals(2, result.removedCount)
        assertEquals(1, db.imageItemDao().getImages("test-volume:DCIM/Camera/").size)
        assertEquals(3, db.imageItemDao().getImages("test-volume:Pictures/").size)
    }
}
