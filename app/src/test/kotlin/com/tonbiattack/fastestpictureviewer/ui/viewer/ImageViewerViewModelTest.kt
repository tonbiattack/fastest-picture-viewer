package com.tonbiattack.fastestpictureviewer.ui.viewer

import androidx.lifecycle.SavedStateHandle
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.ui.UserMessage
import com.tonbiattack.fastestpictureviewer.core.util.FolderSortMode
import com.tonbiattack.fastestpictureviewer.core.util.ImageSortMode
import com.tonbiattack.fastestpictureviewer.data.ExcludedFolderEntity
import com.tonbiattack.fastestpictureviewer.data.FavoriteFolderEntity
import com.tonbiattack.fastestpictureviewer.data.FavoriteImageEntity
import com.tonbiattack.fastestpictureviewer.data.FolderListScrollPositionEntity
import com.tonbiattack.fastestpictureviewer.data.FolderScrollPositionEntity
import com.tonbiattack.fastestpictureviewer.data.FolderSummaryRow
import com.tonbiattack.fastestpictureviewer.data.FolderTagNameRow
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.data.RecentFolderEntity
import com.tonbiattack.fastestpictureviewer.data.RepresentativeImageRow
import com.tonbiattack.fastestpictureviewer.data.TagEntity
import com.tonbiattack.fastestpictureviewer.data.TagWithCount
import com.tonbiattack.fastestpictureviewer.repository.FolderRefreshResult
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepository
import com.tonbiattack.fastestpictureviewer.repository.SyncMode
import com.tonbiattack.fastestpictureviewer.repository.SyncResult
import com.tonbiattack.fastestpictureviewer.repository.StaleCleanupResult
import com.tonbiattack.fastestpictureviewer.repository.SyncStatus
import com.tonbiattack.fastestpictureviewer.repository.UnreadableFolderSummary
import com.tonbiattack.fastestpictureviewer.ui.grid.ImageGridViewSettings
import com.tonbiattack.fastestpictureviewer.ui.navigation.FolderSequenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** ビューアのナビ引数復元テスト (String/Int の型差異で落ちないこと) */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageViewerViewModelTest {

    private class FakeRepository(
        private val images: List<ImageItem>,
        private val favoriteImages: List<ImageItem> = emptyList(),
        /** 最初からお気に入り登録されている画像 ID (Issue #157 の確認用) */
        initialFavoriteIds: List<String> = emptyList()
    ) : GalleryRepository {
        override val syncStatus: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.IDLE)
        override fun observeFolderSummaries(): Flow<List<FolderSummaryRow>> = MutableStateFlow(emptyList())
        override suspend fun rebuildFolderSummaryCache() = Unit

        override fun observeRepresentatives(): Flow<List<RepresentativeImageRow>> = MutableStateFlow(emptyList())
        private val imagesFlow = MutableStateFlow(images)
        override fun observeImages(
            folderKey: String,
            sortMode: ImageSortMode
        ): Flow<List<ImageItem>> = imagesFlow

        private val favoritesFlow = MutableStateFlow<List<FavoriteImageEntity>>(
            initialFavoriteIds.map { FavoriteImageEntity(itemId = it, addedAtSec = 1L) }
        )
        override fun observeFavorites(): Flow<List<FavoriteImageEntity>> = favoritesFlow

        /** テストから DB 相当の現在値を確認する */
        fun favoriteIds(): List<String> = favoritesFlow.value.map { it.itemId }
        override suspend fun setFavorite(itemId: String, favorite: Boolean) {
            favoritesFlow.value = if (favorite) {
                favoritesFlow.value.filterNot { it.itemId == itemId } +
                    FavoriteImageEntity(itemId = itemId, addedAtSec = 1L)
            } else {
                favoritesFlow.value.filterNot { it.itemId == itemId }
            }
        }

        // 削除された画像を一覧とお気に入りの両方から消す (Issue #180)
        override suspend fun forgetDeletedImages(itemIds: Collection<String>): Int {
            val before = imagesFlow.value.size
            imagesFlow.value = imagesFlow.value.filterNot { it.id in itemIds }
            favoritesFlow.value = favoritesFlow.value.filterNot { it.itemId in itemIds }
            return before - imagesFlow.value.size
        }

        override suspend fun sync(mode: SyncMode, canDelete: Boolean): SyncResult =
            SyncResult(0, 0, 0, emptyList())

        // ビューアのテストでは単体読み直しは使わない (Issue #196)
        override suspend fun refreshFolder(
            folderKey: String,
            canDelete: Boolean
        ): FolderRefreshResult = FolderRefreshResult()
        override fun observeExcludedFolders(): Flow<List<ExcludedFolderEntity>> = MutableStateFlow(emptyList())
        override suspend fun excludeFolder(volumeName: String, relativePath: String) = Unit
        override suspend fun includeFolder(folderKey: String) = Unit
        override fun observeFavoriteFolders(): Flow<List<FavoriteFolderEntity>> = MutableStateFlow(emptyList())
        override suspend fun setFolderFavorite(
            folderKey: String,
            volumeName: String,
            relativePath: String,
            favorite: Boolean
        ) = Unit
        override fun observeFavoriteImages(folderKey: String?): Flow<List<ImageItem>> =
            MutableStateFlow(
                if (folderKey == null) favoriteImages
                else favoriteImages.filter { it.folderKey == folderKey }
            )
        override fun observeRecentFolders(): Flow<List<RecentFolderEntity>> = MutableStateFlow(emptyList())
        override suspend fun markFolderOpened(folderKey: String) = Unit
        override suspend fun getScrollPosition(folderKey: String): FolderScrollPositionEntity? = null
        override suspend fun saveScrollPosition(
            folderKey: String,
            anchorItemId: String?,
            anchorIndex: Int,
            anchorOffsetPx: Int
        ) = Unit
        override suspend fun getFolderListScrollPosition(
            sortMode: FolderSortMode
        ): FolderListScrollPositionEntity? = null
        override suspend fun saveFolderListScrollPosition(
            sortMode: FolderSortMode,
            anchorFolderKey: String?,
            anchorIndex: Int,
            anchorOffsetPx: Int
        ) = Unit
        override fun observeTags(): Flow<List<TagEntity>> = MutableStateFlow(emptyList())
        override fun observeTagsWithCount(): Flow<List<TagWithCount>> = MutableStateFlow(emptyList())
        override fun observeFolderTagNames(): Flow<List<FolderTagNameRow>> = MutableStateFlow(emptyList())
        override suspend fun findOrCreateTag(rawName: String): TagEntity? = null
        override suspend fun setFolderTags(folderKey: String, tagIds: Set<Long>) = Unit
        override suspend fun addTagsToFolders(tagIds: Set<Long>, folderKeys: Collection<String>) = Unit
        override suspend fun renameTag(tagId: Long, rawName: String): Boolean = true
        override suspend fun deleteTag(tagId: Long) = Unit
        override suspend fun backfillMissingNaturalSortKeys() = Unit


        override suspend fun verifyFolderReadability(folderKey: String, limit: Int): Int = 0

        override suspend fun verifyImageReadable(item: ImageItem): Boolean = false

        override suspend fun verifyFolderFromThumbnailFailure(folderKey: String): Int = 0

        override suspend fun clearUnreadableImages() = Unit

        override suspend fun validateAllFolders(): Int = 0

        // Issue #80: 実体の無い行の整理。テストでは何もしない
        override suspend fun getUnreadableFolderSummary(): List<UnreadableFolderSummary> =
            emptyList()

        override suspend fun cleanupStaleEntries(dryRun: Boolean): StaleCleanupResult =
            StaleCleanupResult(0, 0, 0)
    }

    private fun images(count: Int): List<ImageItem> = (0 until count).map { index ->
        ImageItem(
            id = "id$index",
            mediaId = index.toLong(),
            volumeName = "v",
            uri = "content://image/$index",
            displayName = "$index.jpg",
            sortName = "$index.jpg",
            relativePath = "Pictures/",
            folderKey = "v:Pictures/",
            folderName = "Pictures",
            dateModifiedSec = index.toLong(),
            size = 1L,
            mimeType = "image/jpeg",
            width = null,
            height = null
        )
    }

    @Before
    fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `startIndexがStringでも数値として復元できる`() = runTest {
        // Navigation の引数型を宣言していない場合、String で入ることがある
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to "3")
        )
        val vm = ImageViewerViewModel(FakeRepository(images(5)), handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        assertEquals(3, vm.uiState.value.initialIndex)
    }

    @Test
    fun `startIndexがIntでも復元できる`() = runTest {
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to 2)
        )
        val vm = ImageViewerViewModel(FakeRepository(images(5)), handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        assertEquals(2, vm.uiState.value.initialIndex)
    }

    @Test
    fun `画像のお気に入りをワンタップで切り替えられる`() = runTest {
        val repo = FakeRepository(images(3))
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to 0)
        )
        val vm = ImageViewerViewModel(repo, handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val itemId = vm.uiState.value.images.first().id
        assertFalse(vm.uiState.value.favoriteIds.contains(itemId))

        vm.toggleFavorite(itemId, false)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.favoriteIds.contains(itemId))

        vm.toggleFavorite(itemId, true)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.favoriteIds.contains(itemId))
    }

    @Test
    fun `お気に入りを連打しても最後の操作が勝つ`() = runTest {
        // 再コンポーズ前の連打を再現するため、Main の launch を即時実行しない
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repo = FakeRepository(images(3))
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to 0)
        )
        val vm = ImageViewerViewModel(repo, handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val itemId = vm.uiState.value.images.first().id
        assertFalse(vm.uiState.value.favoriteIds.contains(itemId))

        // 再コンポーズ前の古い表示値のまま2回押した想定
        vm.toggleFavorite(itemId, false)
        vm.toggleFavorite(itemId, false)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.favoriteIds.contains(itemId))
        assertTrue(repo.favoriteIds().none { it == itemId })
    }

    @Test
    fun `お気に入りビューアはお気に入り画像だけを対象にする`() = runTest {
        val all = images(5)
        val favorites = listOf(all[1], all[3])
        val handle = SavedStateHandle(
            mapOf(
                "folderKey" to ImageViewerViewModel.ALL_FAVORITES,
                "startIndex" to "1",
                "favoritesOnly" to "true"
            )
        )
        val vm = ImageViewerViewModel(FakeRepository(all, favorites), handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(listOf(all[1].id, all[3].id), vm.uiState.value.images.map { it.id })
        assertEquals(1, vm.uiState.value.initialIndex)
    }

    @Test
    fun `フォルダ内のお気に入りのみ表示はグリッドと同じ並び順で絞り込む`() = runTest {
        // グリッドは更新日時の新しい順、お気に入り専用クエリは名前順。
        // 位置をそのまま使うと別の画像が開くため、グリッドと同じ並びで絞り込む (Issue #157)
        val all = images(5)
        val gridOrder = all.reversed()
        val handle = SavedStateHandle(
            mapOf(
                "folderKey" to "v:Pictures/",
                "startIndex" to 0,
                "favoritesOnly" to "true",
                "itemId" to all[1].id
            )
        )
        val vm = ImageViewerViewModel(
            FakeRepository(gridOrder, initialFavoriteIds = listOf(all[1].id, all[3].id)),
            handle
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(listOf(all[3].id, all[1].id), state.images.map { it.id })
        // タップした画像 (all[1]) が開くこと。位置 0 の all[3] ではない
        assertEquals(all[1].id, state.images[state.initialIndex].id)
    }

    @Test
    fun `検索で絞り込んだグリッドから開いてもタップした画像が開く`() = runTest {
        // 検索中はグリッドだけが絞り込まれる。位置ではなく ID で解決する (Issue #157)
        val all = images(5)
        val vm = ImageViewerViewModel(
            FakeRepository(all),
            SavedStateHandle(
                mapOf(
                    "folderKey" to "v:Pictures/",
                    "startIndex" to 0,
                    "itemId" to all[4].id
                )
            )
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(4, vm.uiState.value.initialIndex)
    }

    @Test
    fun `画像IDが一覧に無ければ位置を使う`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(
                mapOf(
                    "folderKey" to "v:Pictures/",
                    "startIndex" to 2,
                    "itemId" to "not-found"
                )
            )
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.initialIndex)
    }

    @Test
    fun `範囲外のstartIndexは末尾に丸められる`() = runTest {
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to "99")
        )
        val vm = ImageViewerViewModel(FakeRepository(images(5)), handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        assertEquals(4, vm.uiState.value.initialIndex)
    }

    @Test
    fun `ランダムジャンプ先は現在の画像と異なる有効なインデックスになる`() = runTest {
        val vm = ImageViewerViewModel(FakeRepository(images(8)), SavedStateHandle(mapOf("folderKey" to "v:Pictures/")))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        repeat(50) {
            val target = vm.randomJumpTarget(currentIndex = 3)
            assertNotNull(target)
            assertTrue("range: $target", target!! in 0 until 8)
            assertNotEquals(3, target)
        }
    }

    @Test
    fun `画像が1枚ならランダムジャンプ先は同じ画像`() = runTest {
        val vm = ImageViewerViewModel(FakeRepository(images(1)), SavedStateHandle(mapOf("folderKey" to "v:Pictures/")))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(0, vm.randomJumpTarget(currentIndex = 0))
    }

    @Test
    fun `画像が空ならランダムジャンプ先はnull`() = runTest {
        val vm = ImageViewerViewModel(FakeRepository(emptyList()), SavedStateHandle(mapOf("folderKey" to "v:Pictures/")))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertNull(vm.randomJumpTarget(currentIndex = 0))
    }

    @Test
    fun `前後フォルダは一覧の並びから決まる`() = runTest {
        val store = FolderSequenceStore()
        store.update(listOf("v:A/", "v:Pictures/", "v:C/"))
        val vm = ImageViewerViewModel(
            FakeRepository(images(3)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/")),
            store
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.adjacentFolders.collect {} }
        advanceUntilIdle()

        assertEquals("v:A/", vm.adjacentFolders.value.previous)
        assertEquals("v:C/", vm.adjacentFolders.value.next)
    }

    @Test
    fun `一覧に無いフォルダでは前後移動を出さない`() = runTest {
        val store = FolderSequenceStore()
        store.update(listOf("v:A/", "v:C/"))
        val vm = ImageViewerViewModel(
            FakeRepository(images(3)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/")),
            store
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.adjacentFolders.collect {} }
        advanceUntilIdle()

        assertFalse(vm.adjacentFolders.value.hasAny)
    }

    @Test
    fun `お気に入りビューアでは前後フォルダ移動を出さない`() = runTest {
        val store = FolderSequenceStore()
        store.update(listOf("v:A/", "v:Pictures/", "v:C/"))
        val vm = ImageViewerViewModel(
            FakeRepository(images(3)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/", "favoritesOnly" to true)),
            store
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.adjacentFolders.collect {} }
        advanceUntilIdle()

        assertFalse(vm.adjacentFolders.value.hasAny)
    }

    @Test
    fun `前のフォルダから来た場合は末尾の画像から開く`() = runTest {
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to 0, "fromEnd" to true)
        )
        val vm = ImageViewerViewModel(FakeRepository(images(6)), handle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.startsWithLastImage)
        assertEquals(5, vm.uiState.value.initialIndex)
    }

    // ---- スライドショー (Issue #124) ----

    @Test
    fun `初期状態は停止している`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 画面を開いた直後に勝手に再生が始まらないこと
        assertEquals(SlideshowState.STOPPED, vm.slideshowState.value)
    }

    @Test
    fun `開始すると再生中になる`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.startSlideshow()

        assertEquals(SlideshowState.PLAYING, vm.slideshowState.value)
    }

    @Test
    fun `画像が1枚以下なら開始しない`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(1)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.startSlideshow()

        assertEquals(SlideshowState.STOPPED, vm.slideshowState.value)
    }

    @Test
    fun `画像が空なら開始しない`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(emptyList()),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.startSlideshow()

        assertEquals(SlideshowState.STOPPED, vm.slideshowState.value)
    }

    @Test
    fun `再生と一時停止を切り替えられる`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleSlideshow()
        assertEquals(SlideshowState.PLAYING, vm.slideshowState.value)

        vm.toggleSlideshow()
        assertEquals(SlideshowState.PAUSED, vm.slideshowState.value)

        vm.toggleSlideshow()
        assertEquals(SlideshowState.PLAYING, vm.slideshowState.value)
    }

    @Test
    fun `停止すると停止状態になる`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.startSlideshow()
        vm.stopSlideshow()

        assertEquals(SlideshowState.STOPPED, vm.slideshowState.value)
    }

    @Test
    fun `バックグラウンド移行で一時停止する`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.startSlideshow()
        vm.onEnterBackground()

        // 復帰時に意図せず再開しないよう、停止ではなく一時停止
        assertEquals(SlideshowState.PAUSED, vm.slideshowState.value)
    }

    @Test
    fun `停止中のバックグラウンド移行では状態が変わらない`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onEnterBackground()

        assertEquals(SlideshowState.STOPPED, vm.slideshowState.value)
    }

    @Test
    fun `設定が無くても既定の間隔で動く`() = runTest {
        val vm = ImageViewerViewModel(
            FakeRepository(images(5)),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        )

        // slideshowSettings を渡さない場合でも落ちないこと
        assertEquals(SlideshowInterval.DEFAULT, vm.slideshowInterval.value)
    }

    // ---- 画像一覧の並び順 (Issue #137) ----

    /**
     * 名前順と日時順で結果が変わる画像。
     * `images()` は dateModifiedSec = index のため名前順と同じ並びになり、判別できない。
     * ここでは更新日時を名前と逆順にして、3 つの並びがすべて異なるようにする。
     */
    private fun sortTestImages(): List<ImageItem> = images(5).mapIndexed { index, item ->
        item.copy(dateModifiedSec = (100 - index).toLong())
    }

    @Test
    fun `ビューアはグリッドと同じ並び順で画像を読む`() = runTest {
        // グリッドが「古い順」で表示しているとき、ビューアも同じ順序で読むこと。
        // ずれると、グリッドで選んだ位置と違う画像が開く
        val all = sortTestImages()
        val settings = FakeGridViewSettings(initial = ImageSortMode.DATE_OLDEST)
        val vm = ImageViewerViewModel(
            SortedFakeRepository(all),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/", "startIndex" to 0)),
            gridViewSettings = settings
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 古い順 = dateModifiedSec 昇順。名前順とは異なる並びになる
        assertEquals(
            all.sortedBy { it.dateModifiedSec }.map { it.id },
            vm.uiState.value.images.map { it.id }
        )
        assertNotEquals(
            "並び順が名前順のままになっている",
            all.map { it.id },
            vm.uiState.value.images.map { it.id }
        )
    }

    @Test
    fun `並び順を変えるとビューアも追随する`() = runTest {
        val all = sortTestImages()
        val settings = FakeGridViewSettings(initial = ImageSortMode.NAME)
        val vm = ImageViewerViewModel(
            SortedFakeRepository(all),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/", "startIndex" to 0)),
            gridViewSettings = settings
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(all.map { it.id }, vm.uiState.value.images.map { it.id })

        settings.setSortMode(ImageSortMode.DATE_NEWEST)
        advanceUntilIdle()

        assertEquals(
            all.sortedByDescending { it.dateModifiedSec }.map { it.id },
            vm.uiState.value.images.map { it.id }
        )
    }

    @Test
    fun `グリッドで選んだ位置と同じ画像が開く`() = runTest {
        // 不具合の再現条件そのもの。古い順で 3 番目を開いたら、古い順の 3 番目が出ること
        val all = sortTestImages()
        val sorted = all.sortedBy { it.dateModifiedSec }
        val settings = FakeGridViewSettings(initial = ImageSortMode.DATE_OLDEST)
        val vm = ImageViewerViewModel(
            SortedFakeRepository(all),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/", "startIndex" to 2)),
            gridViewSettings = settings
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(2, state.initialIndex)
        assertEquals(
            "グリッドの 3 番目とビューアの初期表示がずれている",
            sorted[2].id,
            state.images[state.initialIndex].id
        )
    }

    @Test
    fun `並び順の設定が無ければ名前順で読む`() = runTest {
        // gridViewSettings を渡さない場合の後方互換
        val all = sortTestImages()
        val vm = ImageViewerViewModel(
            SortedFakeRepository(all),
            SavedStateHandle(mapOf("folderKey" to "v:Pictures/", "startIndex" to 0))
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(all.map { it.id }, vm.uiState.value.images.map { it.id })
    }

    // ---- 画像の削除 (Issue #180) ----

    /** 削除に対応した OS として組み立てる (実機の API レベルに依存させない) */
    private fun deletionViewModel(
        repo: GalleryRepository,
        startIndex: Int = 0
    ): ImageViewerViewModel {
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to startIndex)
        )
        return ImageViewerViewModel(repo, handle, trashSupported = { true })
    }

    @Test
    fun `削除を要求すると確認対象になり取り消せる`() = runTest {
        val vm = deletionViewModel(FakeRepository(images(3)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.requestTrash("id1")
        assertEquals("id1", vm.trashTarget.value)

        vm.cancelTrash()
        assertNull("取り消しても対象が残っている", vm.trashTarget.value)
    }

    @Test
    fun `承認されると一覧から画像が消えて結果が伝わる`() = runTest {
        val vm = deletionViewModel(FakeRepository(images(3)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.requestTrash("id1")
        // 確認ダイアログで「削除」を押した時点で、OS へ渡す対象が確定する
        assertEquals(listOf("id1"), vm.beginTrash())

        vm.onTrashResult(true)
        advanceUntilIdle()

        assertEquals(listOf("id0", "id2"), vm.uiState.value.images.map { it.id })
        val message = vm.trashMessage.value
        assertTrue("結果が件数付きの文言になっていない: $message", message is UserMessage.Plural)
        message as UserMessage.Plural
        assertEquals(R.plurals.trash_done, message.resId)
        assertEquals(1, message.count)

        vm.clearTrashMessage()
        assertNull(vm.trashMessage.value)
    }

    @Test
    fun `承認されなければ一覧は変わらない`() = runTest {
        val vm = deletionViewModel(FakeRepository(images(3)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.requestTrash("id1")
        vm.beginTrash()
        vm.onTrashResult(false)
        advanceUntilIdle()

        assertEquals(3, vm.uiState.value.images.size)
        val message = vm.trashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_cancelled, (message as UserMessage.Text).resId)
    }

    @Test
    fun `対象が一覧に無ければ削除せず案内する`() = runTest {
        val vm = deletionViewModel(FakeRepository(images(2)))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 確認ダイアログを出した後に、別の操作で一覧から消えた状況
        vm.requestTrash("unknown")
        assertNull(vm.beginTrash())
        val message = vm.trashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_target_gone, (message as UserMessage.Text).resId)
    }

    @Test
    fun `非対応のOSでは確認を出さず案内する`() = runTest {
        val handle = SavedStateHandle(
            mapOf("folderKey" to "v:Pictures/", "startIndex" to 0)
        )
        val vm = ImageViewerViewModel(
            FakeRepository(images(1)),
            handle,
            trashSupported = { false }
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.requestTrash("id0")

        assertNull("非対応なのに確認対象が立っている", vm.trashTarget.value)
        val message = vm.trashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_unsupported, (message as UserMessage.Text).resId)
    }

    /** 並び順に応じて返す順序を変える Fake。Issue #137 の確認用 */
    private class SortedFakeRepository(private val images: List<ImageItem>) :
        GalleryRepository by FakeRepository(images) {
        override fun observeImages(
            folderKey: String,
            sortMode: ImageSortMode
        ): Flow<List<ImageItem>> = MutableStateFlow(
            when (sortMode) {
                ImageSortMode.NAME -> images
                ImageSortMode.DATE_NEWEST -> images.sortedByDescending { it.dateModifiedSec }
                ImageSortMode.DATE_OLDEST -> images.sortedBy { it.dateModifiedSec }
            }
        )
    }

    /** 並び順だけを持つ Fake */
    private class FakeGridViewSettings(initial: ImageSortMode) : ImageGridViewSettings {
        private val _sortMode = MutableStateFlow(initial)
        override val sortMode: StateFlow<ImageSortMode> = _sortMode
        override val columnCount: StateFlow<Int> = MutableStateFlow(3)
        override val portraitColumnCount: StateFlow<Int> = MutableStateFlow(3)
        override val landscapeColumnCount: StateFlow<Int> = MutableStateFlow(3)

        private val _folderSortOverrides = MutableStateFlow<Map<String, ImageSortMode>>(emptyMap())
        override val folderSortOverrides: StateFlow<Map<String, ImageSortMode>> =
            _folderSortOverrides

        override fun setColumnCount(count: Int) = Unit
        override fun setLandscape(isLandscape: Boolean) = Unit
        override fun restoreColumnCounts(portrait: Int, landscape: Int) = Unit
        override fun setSortMode(mode: ImageSortMode) {
            _sortMode.value = mode
        }        private val _restoreScrollPosition = MutableStateFlow(true)
        override val restoreScrollPosition: StateFlow<Boolean> = _restoreScrollPosition

        override fun setRestoreScrollPosition(enabled: Boolean) {
            _restoreScrollPosition.value = enabled
        }

        override fun setFolderSortMode(folderKey: String, mode: ImageSortMode?) {
            val next = _folderSortOverrides.value.toMutableMap()
            if (mode == null) next.remove(folderKey) else next[folderKey] = mode
            _folderSortOverrides.value = next
        }
    }
}
