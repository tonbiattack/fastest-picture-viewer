package com.tonbiattack.fastestpictureviewer.ui.grid

import androidx.lifecycle.SavedStateHandle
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
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.ui.UserMessage
import com.tonbiattack.fastestpictureviewer.repository.FolderRefreshFailure
import com.tonbiattack.fastestpictureviewer.repository.FolderRefreshPolicy
import com.tonbiattack.fastestpictureviewer.repository.FolderRefreshResult
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepository
import com.tonbiattack.fastestpictureviewer.repository.SyncMode
import com.tonbiattack.fastestpictureviewer.repository.SyncResult
import com.tonbiattack.fastestpictureviewer.repository.StaleCleanupResult
import com.tonbiattack.fastestpictureviewer.repository.SyncStatus
import com.tonbiattack.fastestpictureviewer.repository.UnreadableFolderSummary
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 画像グリッドの列数設定と詳細復帰位置のテスト */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageGridViewModelTest {

    private class FakeViewSettings(initial: Int = 3) : ImageGridViewSettings {
        private val _columnCount = MutableStateFlow(initial)
        override val columnCount: StateFlow<Int> = _columnCount

        private val _portrait = MutableStateFlow(initial)
        override val portraitColumnCount: StateFlow<Int> = _portrait

        private val _landscape = MutableStateFlow(initial)
        override val landscapeColumnCount: StateFlow<Int> = _landscape

        private var isLandscape = false

        override fun setColumnCount(count: Int) {
            setColumnCount(count, isLandscape)
        }

        override fun setColumnCount(count: Int, isLandscape: Boolean) {
            val clamped = count.coerceIn(2, 6)
            if (isLandscape) _landscape.value = clamped else _portrait.value = clamped
            // 現在の向きと同じときだけ表示中の列数を更新する
            if (this.isLandscape == isLandscape) _columnCount.value = clamped
        }

        override fun setLandscape(isLandscape: Boolean) {
            this.isLandscape = isLandscape
            _columnCount.value = if (isLandscape) _landscape.value else _portrait.value
        }

        override fun restoreColumnCounts(portrait: Int, landscape: Int) {
            _portrait.value = portrait.coerceIn(2, 6)
            _landscape.value = landscape.coerceIn(2, 6)
            _columnCount.value = if (isLandscape) _landscape.value else _portrait.value
        }

        private val _sortMode = MutableStateFlow(ImageSortMode.DEFAULT)
        override val sortMode: StateFlow<ImageSortMode> = _sortMode

        private val _folderSortOverrides = MutableStateFlow<Map<String, ImageSortMode>>(emptyMap())
        override val folderSortOverrides: StateFlow<Map<String, ImageSortMode>> =
            _folderSortOverrides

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

    private class FakeRepository(private val images: List<ImageItem>) : GalleryRepository {
        /** 復元テスト用に差し替えられる保存位置 (Issue #147) */
        var savedScroll: FolderScrollPositionEntity? = null

        /** スクロール位置の保存呼び出し回数 (Issue #198) */
        var savedScrollCalls = 0

        /** フォルダ単体の読み直し呼び出しを記録する (Issue #196) */
        var refreshCalls = 0
        var lastRefreshCanDelete: Boolean? = null
        var refreshResult: FolderRefreshResult = FolderRefreshResult()

        /** 設定すると読み直しをこの完了まで止められる */
        var refreshGate: CompletableDeferred<Unit>? = null

        override val syncStatus: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.IDLE)
        override fun observeFolderSummaries(): Flow<List<FolderSummaryRow>> = MutableStateFlow(emptyList())
        override suspend fun rebuildFolderSummaryCache() = Unit

        override fun observeRepresentatives(): Flow<List<RepresentativeImageRow>> = MutableStateFlow(emptyList())
        override fun observeImages(
            folderKey: String,
            sortMode: ImageSortMode
        ): Flow<List<ImageItem>> = MutableStateFlow(images)
        private val favoritesFlow = MutableStateFlow<List<FavoriteImageEntity>>(emptyList())
        override fun observeFavorites(): Flow<List<FavoriteImageEntity>> = favoritesFlow
        override fun observeExcludedFolders(): Flow<List<ExcludedFolderEntity>> = MutableStateFlow(emptyList())
        override fun observeFavoriteFolders(): Flow<List<FavoriteFolderEntity>> = MutableStateFlow(emptyList())
        override fun observeFavoriteImages(folderKey: String?): Flow<List<ImageItem>> = MutableStateFlow(emptyList())
        override fun observeRecentFolders(): Flow<List<RecentFolderEntity>> = MutableStateFlow(emptyList())
        override suspend fun sync(mode: SyncMode, canDelete: Boolean): SyncResult =
            SyncResult(0, 0, 0, emptyList())
        override suspend fun setFavorite(itemId: String, favorite: Boolean) {
            favoritesFlow.value = if (favorite) {
                favoritesFlow.value.filterNot { it.itemId == itemId } +
                    FavoriteImageEntity(itemId = itemId, addedAtSec = 1L)
            } else {
                favoritesFlow.value.filterNot { it.itemId == itemId }
            }
        }

        // 削除された画像の記録を落とす (Issue #180)
        override suspend fun forgetDeletedImages(itemIds: Collection<String>): Int = itemIds.size

        override suspend fun refreshFolder(
            folderKey: String,
            canDelete: Boolean
        ): FolderRefreshResult {
            refreshCalls++
            lastRefreshCanDelete = canDelete
            refreshGate?.await()
            return refreshResult
        }
        override suspend fun excludeFolder(volumeName: String, relativePath: String) = Unit
        override suspend fun includeFolder(folderKey: String) = Unit
        override suspend fun setFolderFavorite(
            folderKey: String,
            volumeName: String,
            relativePath: String,
            favorite: Boolean
        ) = Unit
        override suspend fun markFolderOpened(folderKey: String) = Unit
        override suspend fun getScrollPosition(folderKey: String): FolderScrollPositionEntity? =
            savedScroll
        override suspend fun saveScrollPosition(
            folderKey: String,
            anchorItemId: String?,
            anchorIndex: Int,
            anchorOffsetPx: Int
        ) {
            // 絞り込み中に保存されていないことを確かめるため、呼び出しを数える (Issue #198)
            savedScrollCalls++
        }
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

        val verifyCalls = mutableListOf<String>()
        var verifyResult = 0

        override suspend fun verifyFolderFromThumbnailFailure(folderKey: String): Int {
            verifyCalls += folderKey
            return verifyResult
        }

        /** Issue #77: 画像単位の確認。呼ばれた画像 ID を記録する */
        val verifyImageCalls = mutableListOf<String>()
        var verifyImageResult = false

        override suspend fun verifyImageReadable(item: ImageItem): Boolean {
            verifyImageCalls += item.id
            return verifyImageResult
        }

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
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        settings: ImageGridViewSettings = FakeViewSettings(),
        items: List<ImageItem> = images(5),
        repo: FakeRepository? = null,
        savedStateHandle: SavedStateHandle = SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
    ): ImageGridViewModel = ImageGridViewModel(
        repository = repo ?: FakeRepository(items),
        savedStateHandle = savedStateHandle,
        viewSettings = settings
    )

    @Test
    fun `列数設定がUI状態に反映され変更できる`() = runTest {
        val settings = FakeViewSettings(initial = 4)
        val vm = viewModel(settings = settings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        assertEquals(4, vm.uiState.value.columnCount)

        vm.setColumnCount(6)
        advanceUntilIdle()
        assertEquals(6, vm.uiState.value.columnCount)
        assertEquals(6, settings.columnCount.value)
    }

    @Test
    fun `列数の保存先はピンチ開始時の向きになる`() = runTest {
        val settings = FakeViewSettings(initial = 3)
        val vm = viewModel(settings = settings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onOrientationChanged(true)
        advanceUntilIdle()
        // 横向き表示中に、縦向きで始めたピンチを確定した想定
        vm.setColumnCount(5, isLandscape = false)
        advanceUntilIdle()

        assertEquals(5, settings.portraitColumnCount.value)
        assertEquals(3, settings.landscapeColumnCount.value)
        // いま表示している横向きの列数は変わらない
        assertEquals(3, vm.uiState.value.columnCount)
    }

    @Test
    fun `画像のお気に入りを連打しても最後の操作が勝つ`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val itemId = "id0"
        assertFalse(vm.uiState.value.favoriteIds.contains(itemId))

        // 再コンポーズ前の古い表示値のまま2回押した想定
        vm.toggleFavorite(itemId, currentFavorite = false)
        vm.toggleFavorite(itemId, currentFavorite = false)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.favoriteIds.contains(itemId))
    }

    @Test
    fun `ファイル名検索で現在のフォルダ内だけを絞り込める`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onSearchQueryChange("3")
        advanceUntilIdle()
        val filtered = vm.uiState.value
        assertEquals(listOf("id3"), filtered.images.map { it.id })
        assertEquals(5, filtered.allImages.size)
        assertTrue(filtered.isFiltered)

        vm.clearSearch()
        advanceUntilIdle()
        assertEquals(5, vm.uiState.value.images.size)
        assertTrue(!vm.uiState.value.isFiltered)
    }

    @Test
    fun `絞り込み条件と位置はプロセス復元時にSavedStateHandleから戻る`() = runTest {
        val repo = FakeRepository(images(5))
        val firstHandle = SavedStateHandle(mapOf("folderKey" to "v:Pictures/"))
        val first = viewModel(repo = repo, savedStateHandle = firstHandle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { first.uiState.collect {} }
        advanceUntilIdle()

        first.toggleFavorite("id3", currentFavorite = false)
        advanceUntilIdle()
        first.onSearchQueryChange("3")
        first.toggleFavoritesOnly()
        advanceUntilIdle()
        assertEquals(listOf("id3"), first.uiState.value.images.map { it.id })
        first.onVisibleRangeChanged(firstIndex = 0, lastIndex = 0, offsetPx = 12)
        advanceUntilIdle()

        // プロセス終了後に SavedStateHandle だけから作り直した想定
        val restoredHandle = SavedStateHandle(
            firstHandle.keys().associateWith { firstHandle.get<Any?>(it) }
        )
        val restored = viewModel(repo = repo, savedStateHandle = restoredHandle)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { restored.uiState.collect {} }
        advanceUntilIdle()

        val state = restored.uiState.value
        assertEquals("3", state.searchQuery)
        assertTrue(state.favoritesOnly)
        assertTrue(state.isFiltered)
        assertEquals(listOf("id3"), state.images.map { it.id })
        assertEquals(0, state.initialIndex)
        assertEquals(12, state.initialOffset)
    }

    @Test
    fun `お気に入りのみ表示で絞り込める`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleFavorite("id1", currentFavorite = false)
        advanceUntilIdle()
        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        assertEquals(listOf("id1"), vm.uiState.value.images.map { it.id })

        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        assertEquals(5, vm.uiState.value.images.size)
    }

    @Test
    fun `絞り込み中でも一覧に無い画像ではスクロール先を設定しない`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onSearchQueryChange("1")
        advanceUntilIdle()
        vm.onReturnedFromViewer("id0", fallbackIndex = 0)
        advanceUntilIdle()
        assertNull(vm.uiState.value.scrollTarget)
    }

    @Test
    fun `詳細から戻った画像IDがスクロール先になる`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onReturnedFromViewer("id3", fallbackIndex = 3)
        advanceUntilIdle()
        val target = vm.uiState.value.scrollTarget
        assertEquals("id3", target?.itemId)
        assertEquals(3, target?.fallbackIndex)
        assertEquals(1L, vm.uiState.value.returnRequestId)

        vm.consumeScrollTarget(target!!.requestId)
        advanceUntilIdle()
        assertNull(vm.uiState.value.scrollTarget)
        // 既存グリッドを再生成しすぎないよう、消費後も世代は維持する
        assertEquals(1L, vm.uiState.value.returnRequestId)
    }

    @Test
    fun `既に画面内の画像へ戻る場合は位置を動かさない`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onVisibleRangeChanged(firstIndex = 0, lastIndex = 10, offsetPx = 0)
        advanceUntilIdle()
        vm.onReturnedFromViewer("id3", fallbackIndex = 3)
        advanceUntilIdle()

        assertNull(vm.uiState.value.scrollTarget)
        assertEquals(0L, vm.uiState.value.returnRequestId)
    }

    @Test
    fun `削除済み画像でもフォールバック位置を返す`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onReturnedFromViewer("deleted", fallbackIndex = 99)
        advanceUntilIdle()
        val target = vm.uiState.value.scrollTarget!!
        val resolved = ScrollPositionResolver.resolve(
            images = vm.uiState.value.images,
            anchorItemId = target.itemId,
            fallbackIndex = target.fallbackIndex
        )
        assertEquals(4, resolved)
    }

    // ---- Issue #77: 読み込みに失敗した画像の扱い ----
    @Test
    fun `読み込み失敗はその画像だけ実体確認する`() = runTest {
        val repo = FakeRepository(images(5))
        val vm = ImageGridViewModel(
            repository = repo,
            savedStateHandle = SavedStateHandle(mapOf("folderKey" to "v:Pictures/")),
            viewSettings = FakeViewSettings()
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val items = vm.uiState.value.images
        vm.onImageLoadError(items[0])
        vm.onImageLoadError(items[2])
        advanceUntilIdle()

        // フォルダ全体ではなく、失敗した画像だけを確認する
        assertEquals(listOf("id0", "id2"), repo.verifyImageCalls)
        assertTrue(repo.verifyCalls.isEmpty())
    }

    @Test
    fun `同じ画像の失敗は1回だけ確認する`() = runTest {
        val repo = FakeRepository(images(5))
        val vm = ImageGridViewModel(
            repository = repo,
            savedStateHandle = SavedStateHandle(mapOf("folderKey" to "v:Pictures/")),
            viewSettings = FakeViewSettings()
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val first = vm.uiState.value.images.first()
        repeat(3) { vm.onImageLoadError(first) }
        advanceUntilIdle()

        assertEquals(listOf("id0"), repo.verifyImageCalls)
    }

    @Test
    fun `読めた画像は次回の失敗で再確認できる`() = runTest {
        val repo = FakeRepository(images(5))
        val vm = ImageGridViewModel(
            repository = repo,
            savedStateHandle = SavedStateHandle(mapOf("folderKey" to "v:Pictures/")),
            viewSettings = FakeViewSettings()
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val first = vm.uiState.value.images.first()
        repo.verifyImageResult = false
        vm.onImageLoadError(first)
        advanceUntilIdle()
        vm.onImageLoadError(first)
        advanceUntilIdle()

        assertEquals(2, repo.verifyImageCalls.size)
    }

    @Test
    fun `実体確認の例外で一覧が壊れない`() = runTest {
        val base = FakeRepository(images(5))
        val repo = object : GalleryRepository by base {
            override suspend fun verifyImageReadable(item: ImageItem): Boolean =
                throw IllegalStateException("probe failed")
        }
        val vm = ImageGridViewModel(
            repository = repo,
            savedStateHandle = SavedStateHandle(mapOf("folderKey" to "v:Pictures/")),
            viewSettings = FakeViewSettings()
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onImageLoadError(vm.uiState.value.images.first())
        advanceUntilIdle()

        assertEquals(5, vm.uiState.value.images.size)
    }

    // ---- フォルダ単位の並び順 (Issue #143) ----

    @Test
    fun `このフォルダだけ並び順を変えられる`() = runTest {
        val settings = FakeViewSettings()
        val vm = viewModel(settings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 既定は全体に従う
        assertFalse(vm.uiState.value.hasFolderSortOverride)
        assertEquals(ImageSortMode.NAME, vm.uiState.value.sortMode)

        vm.setFolderSortMode(ImageSortMode.DATE_OLDEST)
        advanceUntilIdle()

        assertTrue("このフォルダの個別設定が立っていない", vm.uiState.value.hasFolderSortOverride)
        assertEquals(ImageSortMode.DATE_OLDEST, vm.uiState.value.sortMode)
        // 全体設定は変わらない
        assertEquals(ImageSortMode.NAME, vm.uiState.value.globalSortMode)
        assertEquals(ImageSortMode.NAME, settings.sortMode.value)
    }

    @Test
    fun `個別設定を解除すると全体に従う`() = runTest {
        val settings = FakeViewSettings()
        val vm = viewModel(settings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setFolderSortMode(ImageSortMode.DATE_NEWEST)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasFolderSortOverride)

        vm.setFolderSortMode(null)
        advanceUntilIdle()

        assertFalse("個別設定が残っている", vm.uiState.value.hasFolderSortOverride)
        assertEquals(ImageSortMode.NAME, vm.uiState.value.sortMode)
    }

    @Test
    fun `全体の並び順を変えても個別設定は残る`() = runTest {
        val settings = FakeViewSettings()
        val vm = viewModel(settings)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setFolderSortMode(ImageSortMode.DATE_OLDEST)
        advanceUntilIdle()

        // 全体を新しい順に変えても、このフォルダは古い順のまま
        vm.setSortMode(ImageSortMode.DATE_NEWEST)
        advanceUntilIdle()

        assertEquals(ImageSortMode.DATE_OLDEST, vm.uiState.value.sortMode)
        assertEquals(ImageSortMode.DATE_NEWEST, vm.uiState.value.globalSortMode)
    }

    // ---- スクロール位置の復元 (Issue #147) ----

    @Test
    fun `復元が無効なら保存位置を読まずに先頭から表示する`() = runTest {
        val repo = FakeRepository(images(5))
        // 保存済みの位置を 3 にしておく
        repo.savedScroll = FolderScrollPositionEntity(
            folderKey = "v:Pictures/",
            anchorItemId = "id3",
            anchorIndex = 3,
            anchorOffsetPx = 0,
            updatedAtSec = 1L
        )
        val settings = FakeViewSettings().apply { setRestoreScrollPosition(false) }
        val vm = viewModel(settings, repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 復元しないので先頭から
        assertEquals(0, vm.uiState.value.initialIndex)
        assertFalse(vm.uiState.value.restoreScrollPosition)
    }

    @Test
    fun `復元が有効なら保存位置から表示する`() = runTest {
        val repo = FakeRepository(images(5))
        repo.savedScroll = FolderScrollPositionEntity(
            folderKey = "v:Pictures/",
            anchorItemId = "id3",
            anchorIndex = 3,
            anchorOffsetPx = 0,
            updatedAtSec = 1L
        )
        val settings = FakeViewSettings() // 既定は有効
        val vm = viewModel(settings, repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(3, vm.uiState.value.initialIndex)
        assertTrue(vm.uiState.value.restoreScrollPosition)
    }

    @Test
    fun `復元の切り替えが UI 状態に反映される`() = runTest {
        val vm = viewModel(FakeViewSettings())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertTrue(vm.uiState.value.restoreScrollPosition)

        vm.setRestoreScrollPosition(false)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.restoreScrollPosition)
    }

    @Test
    fun `引っ張って更新で現在のフォルダだけを読み直す`() = runTest {
        val repo = FakeRepository(images(5))
        repo.refreshResult = FolderRefreshResult(addedCount = 2, removedCount = 1)
        val vm = viewModel(repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.refreshFolder(canDelete = true)
        advanceUntilIdle()

        // 完全アクセスなら、見つからない画像も一覧から外してよい
        assertEquals(1, repo.refreshCalls)
        assertEquals(true, repo.lastRefreshCanDelete)
        assertFalse(vm.isRefreshing.value)
        val notice = vm.refreshNotice.value as UserMessage.Text
        assertEquals(R.string.grid_refresh_done, notice.resId)
        // 書式引数を配列に包むと Context.getString の %d 変換でクラッシュするため、
        // 追加・更新・削除の件数を個別の引数として渡していることを確認する
        assertEquals(listOf(2, 0, 1), notice.args.toList())
    }

    @Test
    fun `部分アクセスでは削除を許可しない`() = runTest {
        val repo = FakeRepository(images(5))
        val vm = viewModel(repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.refreshFolder(canDelete = false)
        advanceUntilIdle()

        assertEquals(false, repo.lastRefreshCanDelete)
    }

    @Test
    fun `読み直し中は実行中になり二重に走らない`() = runTest {
        val repo = FakeRepository(images(5))
        repo.refreshGate = CompletableDeferred()
        val vm = viewModel(repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.refreshFolder(canDelete = true)
        advanceUntilIdle()
        assertTrue(vm.isRefreshing.value)

        // 連続で引っ張られても走査は重ねない
        vm.refreshFolder(canDelete = true)
        advanceUntilIdle()
        assertEquals(1, repo.refreshCalls)

        repo.refreshGate?.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.isRefreshing.value)
    }

    @Test
    fun `読み直し結果に応じた文言を表示して消せる`() = runTest {
        val repo = FakeRepository(images(5))
        val vm = viewModel(repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // SD カードが抜けているときは、消えたと誤解させない文言にする
        repo.refreshResult = FolderRefreshResult(failure = FolderRefreshFailure.VOLUME_UNAVAILABLE)
        vm.refreshFolder(canDelete = true)
        advanceUntilIdle()
        assertEquals(
            R.string.grid_refresh_unavailable,
            (vm.refreshNotice.value as UserMessage.Text).resId
        )

        vm.clearRefreshNotice()
        assertNull(vm.refreshNotice.value)

        // 見つからない画像を残した場合は、その旨を伝える
        repo.refreshResult = FolderRefreshResult(
            skippedRemoval = FolderRefreshPolicy.Reason.PARTIAL_ACCESS
        )
        vm.refreshFolder(canDelete = false)
        advanceUntilIdle()
        assertEquals(
            R.string.grid_refresh_partial,
            (vm.refreshNotice.value as UserMessage.Text).resId
        )
    }

    @Test
    fun `絞り込み中の位置は通常一覧の保存位置を汚さない`() = runTest {
        val repo = FakeRepository(images(5))
        val vm = viewModel(repo = repo)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        vm.onVisibleRangeChanged(2, 2, 100)
        vm.flushScrollPosition()
        advanceUntilIdle()
        assertEquals(0, repo.savedScrollCalls)

        // 解除したあとは通常どおり保存する
        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        vm.onVisibleRangeChanged(3, 4, 50)
        vm.flushScrollPosition()
        advanceUntilIdle()
        assertTrue(repo.savedScrollCalls > 0)
    }

    @Test
    fun `絞り込み中に詳細から戻ると見えていた位置から表示する`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // お気に入りを 2 件作って絞り込む (id1, id2 の順)
        vm.toggleFavorite("id1", currentFavorite = false)
        vm.toggleFavorite("id2", currentFavorite = false)
        advanceUntilIdle()
        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        assertEquals(listOf("id1", "id2"), vm.uiState.value.images.map { it.id })

        // 2 件目 (id2) を先頭にして見ていた状態から戻る
        vm.onVisibleRangeChanged(1, 1, 0)
        advanceUntilIdle()
        vm.onReturnedFromViewer("id2", fallbackIndex = 1)
        advanceUntilIdle()

        // 画面内の画像なので位置は動かさず、記憶した位置から表示する
        assertNull(vm.uiState.value.scrollTarget)
        assertEquals(1, vm.uiState.value.initialIndex)
    }

    @Test
    fun `絞り込み中でも範囲外の画像から戻るとその画像が先頭になる`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleFavorite("id1", currentFavorite = false)
        vm.toggleFavorite("id2", currentFavorite = false)
        advanceUntilIdle()
        vm.toggleFavoritesOnly()
        advanceUntilIdle()

        // 1 件目だけが見えている状態で、2 件目の画像を見て戻る
        vm.onVisibleRangeChanged(0, 0, 0)
        advanceUntilIdle()
        vm.onReturnedFromViewer("id2", fallbackIndex = 1)
        advanceUntilIdle()

        assertEquals("id2", vm.uiState.value.scrollTarget?.itemId)
    }

    @Test
    fun `絞り込み条件を変えたときだけ先頭へ戻す`() = runTest {
        val vm = viewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 詳細から戻ったときと同じ条件では、先頭へ戻さない
        assertTrue(vm.consumeFilterChange())
        assertFalse(vm.consumeFilterChange())

        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        assertTrue(vm.consumeFilterChange())
        assertFalse(vm.consumeFilterChange())
    }
}
