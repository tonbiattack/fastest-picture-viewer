package com.tonbiattack.fastestpictureviewer.ui.folder

import com.tonbiattack.fastestpictureviewer.core.media.ImageTrash
import com.tonbiattack.fastestpictureviewer.core.ui.UserMessage
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.util.FolderKeys
import com.tonbiattack.fastestpictureviewer.core.util.FolderSortMode
import com.tonbiattack.fastestpictureviewer.core.util.ImageSortMode
import com.tonbiattack.fastestpictureviewer.core.util.TagNames
import com.tonbiattack.fastestpictureviewer.data.ExcludedFolderEntity
import com.tonbiattack.fastestpictureviewer.data.FavoriteFolderEntity
import com.tonbiattack.fastestpictureviewer.data.FavoriteImageEntity
import com.tonbiattack.fastestpictureviewer.data.FolderListScrollPositionEntity
import com.tonbiattack.fastestpictureviewer.data.FolderScrollPositionEntity
import com.tonbiattack.fastestpictureviewer.data.FolderTagEntity
import com.tonbiattack.fastestpictureviewer.data.FolderTagNameRow
import com.tonbiattack.fastestpictureviewer.data.LastViewedFolder
import com.tonbiattack.fastestpictureviewer.data.LastViewedStore
import com.tonbiattack.fastestpictureviewer.data.FolderSummaryRow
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * フォルダ一覧 ViewModel の挙動テスト。
 *
 * Issue #3 の核心:
 * - 同期を開始しても既存一覧 (folders) を emptyList に戻さない
 * - isSyncing は一覧データとは独立して変化する
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FolderListViewModelTest {

    /** テスト用の列数設定 */
    private class FakeViewSettings(
        initial: Int = 2,
        initialSortMode: FolderSortMode = FolderSortMode.LATEST,
        initialShowResumeCard: Boolean = true,
        initialShowStaleMediaNotice: Boolean = true
    ) : FolderViewSettings {
        private val _columnCount = MutableStateFlow(initial)
        override val columnCount: StateFlow<Int> = _columnCount

        private val _sortMode = MutableStateFlow(initialSortMode)
        override val sortMode: StateFlow<FolderSortMode> = _sortMode

        private val _showResumeCard = MutableStateFlow(initialShowResumeCard)
        override val showResumeCard: StateFlow<Boolean> = _showResumeCard

        private val _showStaleMediaNotice = MutableStateFlow(initialShowStaleMediaNotice)
        override val showStaleMediaNotice: StateFlow<Boolean> = _showStaleMediaNotice

        override fun setColumnCount(count: Int) {
            _columnCount.value = count.coerceIn(1, 4)
        }

        override fun setSortMode(mode: FolderSortMode) {
            _sortMode.value = mode
        }

        override fun setShowResumeCard(show: Boolean) {
            _showResumeCard.value = show
        }

        override fun setShowStaleMediaNotice(show: Boolean) {
            _showStaleMediaNotice.value = show
        }
    }

    /** テスト用の「前回の続き」ストア */
    private class FakeLastViewedStore(
        initial: LastViewedFolder? = null
    ) : LastViewedStore {
        private val _lastViewed = MutableStateFlow(initial)
        override val lastViewed: StateFlow<LastViewedFolder?> = _lastViewed

        override fun save(folderKey: String, itemId: String, itemIndex: Int) {
            _lastViewed.value = LastViewedFolder(folderKey, itemId, itemIndex, 1L)
        }

        override fun clear() {
            _lastViewed.value = null
        }
    }

    /** テスト用の固定リポジトリ */
    private class FakeRepository(
        /**
         * true にすると、代表サムネイルを明示的に設定するまで発行しない。
         * 実機の Room は「まだ読めていない」状態を発行しないため、その挙動を再現する (Issue #110)
         */
        private val deferRepresentatives: Boolean = false
    ) : GalleryRepository {
        val foldersFlow = MutableStateFlow<List<FolderSummaryRow>>(emptyList())
        val representativesFlow = MutableStateFlow<List<RepresentativeImageRow>>(emptyList())

        /** [deferRepresentatives] が true のときだけ使う。null の間は発行しない */
        val representativesGate = MutableStateFlow<List<RepresentativeImageRow>?>(null)

        val statusFlow = MutableStateFlow(SyncStatus.IDLE)

        override val syncStatus: StateFlow<SyncStatus> = statusFlow

        override fun observeFolderSummaries(): Flow<List<FolderSummaryRow>> = foldersFlow
        override suspend fun rebuildFolderSummaryCache() = Unit

        override fun observeRepresentatives(): Flow<List<RepresentativeImageRow>> =
            if (deferRepresentatives) {
                representativesGate.filterNotNull()
            } else {
                representativesFlow
            }
        override fun observeImages(
            folderKey: String,
            sortMode: ImageSortMode
        ): Flow<List<ImageItem>> = MutableStateFlow(
            // 複数フォルダのテストではフォルダキーごとの画像を返す (Issue #213)。
            // 未設定なら従来どおり [imagesForFolder] を使う
            imagesByFolder[folderKey] ?: imagesForFolder
        )

        override suspend fun sync(mode: SyncMode, canDelete: Boolean): SyncResult =
            SyncResult(0, 0, 0, emptyList())

        override suspend fun setFavorite(itemId: String, favorite: Boolean) {
            // テストでは無視
        }

        // ---- 削除の検証用 (Issue #180) ----

        /** [observeImages] が返す固定の画像一覧 */
        var imagesForFolder: List<ImageItem> = emptyList()

        /** フォルダキーごとの画像一覧。複数フォルダのゴミ箱移動テスト用 (Issue #213) */
        var imagesByFolder: Map<String, List<ImageItem>> = emptyMap()

        /** 削除対象として報告された ID */
        val forgottenIds = mutableListOf<String>()

        override suspend fun forgetDeletedImages(itemIds: Collection<String>): Int {
            forgottenIds += itemIds
            return itemIds.size
        }

        // フォルダ一覧のテストでは単体読み直しは使わない (Issue #196)
        override suspend fun refreshFolder(
            folderKey: String,
            canDelete: Boolean
        ): FolderRefreshResult = FolderRefreshResult()

        override fun observeFavorites(): Flow<List<FavoriteImageEntity>> =
            MutableStateFlow(emptyList())

        override fun observeExcludedFolders(): Flow<List<ExcludedFolderEntity>> =
            MutableStateFlow(emptyList())

        override suspend fun excludeFolder(volumeName: String, relativePath: String) = Unit

        override suspend fun includeFolder(folderKey: String) = Unit

        val favoriteFoldersFlow = MutableStateFlow<List<FavoriteFolderEntity>>(emptyList())

        override fun observeFavoriteFolders(): Flow<List<FavoriteFolderEntity>> = favoriteFoldersFlow

        override suspend fun setFolderFavorite(
            folderKey: String,
            volumeName: String,
            relativePath: String,
            favorite: Boolean
        ) {
            favoriteFoldersFlow.value = if (favorite) {
                favoriteFoldersFlow.value.filterNot { it.folderKey == folderKey } +
                    FavoriteFolderEntity(folderKey, volumeName, relativePath, 1L)
            } else {
                favoriteFoldersFlow.value.filterNot { it.folderKey == folderKey }
            }
        }

        override fun observeFavoriteImages(folderKey: String?): Flow<List<ImageItem>> =
            MutableStateFlow(emptyList())

        val recentFoldersFlow = MutableStateFlow<List<RecentFolderEntity>>(emptyList())
        override fun observeRecentFolders(): Flow<List<RecentFolderEntity>> = recentFoldersFlow

        override suspend fun markFolderOpened(folderKey: String) = Unit
        override suspend fun getScrollPosition(folderKey: String): FolderScrollPositionEntity? = null
        override suspend fun saveScrollPosition(
            folderKey: String,
            anchorItemId: String?,
            anchorIndex: Int,
            anchorOffsetPx: Int
        ) = Unit

        val folderListScroll =
            mutableMapOf<FolderSortMode, FolderListScrollPositionEntity>()

        override suspend fun getFolderListScrollPosition(
            sortMode: FolderSortMode
        ): FolderListScrollPositionEntity? = folderListScroll[sortMode]

        override suspend fun saveFolderListScrollPosition(
            sortMode: FolderSortMode,
            anchorFolderKey: String?,
            anchorIndex: Int,
            anchorOffsetPx: Int
        ) {
            folderListScroll[sortMode] = FolderListScrollPositionEntity(
                sortMode = sortMode.name,
                anchorFolderKey = anchorFolderKey,
                anchorIndex = anchorIndex,
                anchorOffsetPx = anchorOffsetPx,
                updatedAtSec = 1L
            )
        }

        val tagsFlow = MutableStateFlow<List<TagEntity>>(emptyList())
        val tagCountsFlow = MutableStateFlow<List<TagWithCount>>(emptyList())
        val folderTagsFlow = MutableStateFlow<List<FolderTagEntity>>(emptyList())
        val folderTagNamesFlow = MutableStateFlow<List<FolderTagNameRow>>(emptyList())
        val folderTagMap = mutableMapOf<String, MutableSet<Long>>()

        override fun observeTags(): Flow<List<TagEntity>> = tagsFlow
        override fun observeTagsWithCount(): Flow<List<TagWithCount>> = tagCountsFlow
        override fun observeFolderTagNames(): Flow<List<FolderTagNameRow>> = folderTagNamesFlow

        override suspend fun findOrCreateTag(rawName: String): TagEntity? {
            val name = TagNames.display(rawName) ?: return null
            val existing = tagsFlow.value.firstOrNull { it.displayName == name }
            if (existing != null) return existing
            val entity = TagEntity(
                tagId = (tagsFlow.value.maxOfOrNull { it.tagId } ?: 0L) + 1L,
                displayName = name,
                normalizedName = TagNames.key(name) ?: name,
                createdAtSec = 1L
            )
            tagsFlow.value = tagsFlow.value + entity
            return entity
        }

        override suspend fun setFolderTags(folderKey: String, tagIds: Set<Long>) {
            folderTagMap[folderKey] = tagIds.toMutableSet()
        }

        val bulkAssigned = mutableListOf<Pair<Set<Long>, List<String>>>()

        override suspend fun addTagsToFolders(tagIds: Set<Long>, folderKeys: Collection<String>) {
            bulkAssigned += tagIds to folderKeys.toList()
            folderKeys.forEach { key ->
                folderTagMap.getOrPut(key) { mutableSetOf() }.addAll(tagIds)
            }
        }

        override suspend fun renameTag(tagId: Long, rawName: String): Boolean {
            val name = TagNames.display(rawName) ?: return false
            tagsFlow.value = tagsFlow.value.map {
                if (it.tagId == tagId) it.copy(displayName = name, normalizedName = TagNames.key(name)!!)
                else it
            }
            return true
        }

        override suspend fun deleteTag(tagId: Long) {
            tagsFlow.value = tagsFlow.value.filterNot { it.tagId == tagId }
            folderTagMap.values.forEach { it.remove(tagId) }
        }

        var backfilled = false

        override suspend fun backfillMissingNaturalSortKeys() {
            backfilled = true
        }


        override suspend fun verifyFolderReadability(folderKey: String, limit: Int): Int = 0

        override suspend fun verifyImageReadable(item: ImageItem): Boolean = false

        /** Issue #77: 呼ばれたフォルダと、返す件数をテストから制御する */
        val verifyCalls = mutableListOf<String>()
        var verifyResult = 0

        override suspend fun verifyFolderFromThumbnailFailure(folderKey: String): Int {
            verifyCalls += folderKey
            return verifyResult
        }

        override suspend fun clearUnreadableImages() = Unit

        override suspend fun validateAllFolders(): Int = 0

        // Issue #80: 実体の無い行の整理。テストでは何もしない
        override suspend fun getUnreadableFolderSummary(): List<UnreadableFolderSummary> =
            emptyList()

        override suspend fun cleanupStaleEntries(dryRun: Boolean): StaleCleanupResult =
            StaleCleanupResult(0, 0, 0)
    }

    @Before
    fun setup() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    private fun summary(
        key: String,
        count: Long = 1L,
        modifiedSec: Long = 100L
    ) = FolderSummaryRow(
        folderKey = key,
        volumeName = "v",
        relativePath = key.substringAfter(':'),
        imageCount = count,
        latestModifiedSec = modifiedSec
    )

    private fun representative(folderKey: String) = RepresentativeImageRow(
        id = "content-1",
        folderKey = folderKey,
        dateModifiedSec = 1234L,
        size = 5678L
    )

    @Test
    fun `代表サムネイルが届くまで一覧を確定しない`() = runTest {
        // Issue #110: 代表サムネイルを onStart で空リストにすると、2,667 件を
        // サムネイル無しで 1 回描画し、届いた時点でもう一度全件描画していた。
        // 実機では 2 回目の描画に約 1.2 秒かかり、起動が遅くなる主因だった。
        // 集計だけ先に届いても、代表が揃うまで一覧を出さないことを固定する。
        val repo = FakeRepository(deferRepresentatives = true)
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val key = FolderKeys.create("v", "Pictures/a/")
        repo.foldersFlow.value = listOf(summary(key))
        advanceUntilIdle()

        // 集計だけ届いた段階では、まだ一覧を確定しない (初回フレーム待ちのまま)
        val beforeRepresentatives = vm.uiState.value
        assertTrue(
            "代表サムネイル到着前に一覧を確定してしまっている",
            beforeRepresentatives.isLoadingFirstFrame
        )
        assertTrue(beforeRepresentatives.folders.isEmpty())

        // 代表が届いたら、サムネイル付きで 1 回だけ確定する
        repo.representativesGate.value = listOf(representative(key))
        advanceUntilIdle()

        val afterRepresentatives = vm.uiState.value
        assertFalse(afterRepresentatives.isLoadingFirstFrame)
        assertEquals(1, afterRepresentatives.folders.size)
        assertEquals("content-1", afterRepresentatives.folders.first().representativeImageUri)
    }

    @Test
    fun `同期開始中でも既存の一覧はクリアされない`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        // StateFlow は購読されないと開始しないため、背景で購読する
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        repo.foldersFlow.value = listOf(summary(FolderKeys.create("v", "Pictures/a/")))
        repo.representativesFlow.value =
            listOf(representative(FolderKeys.create("v", "Pictures/a/")))
        advanceUntilIdle()

        // 同期を開始して書き換えなしの一覧が保たれることを確認する (Issue #3)
        repo.statusFlow.value = SyncStatus(isRunning = true)
        advanceUntilIdle()

        val midSync = vm.uiState.value
        assertTrue("同期中に一覧が消えた", midSync.folders.isNotEmpty())
        assertTrue(midSync.isSyncing)
        assertFalse(midSync.showInitialScanProgress)
        assertEquals(1L, midSync.folders.first().imageCount)
        assertEquals(
            FolderKeys.create("v", "Pictures/a/"),
            midSync.folders.first().folderKey
        )
        assertEquals("content-1", midSync.folders.first().representativeImageUri)
        // サムネイルキャッシュに使う代表画像自身の日時・サイズも UI 状態へ渡す (Issue #49)
        assertEquals(1234L, midSync.folders.first().representativeModifiedSec)
        assertEquals(5678L, midSync.folders.first().representativeSize)
    }

    @Test
    fun `キャッシュが全く無い初回スキャン中は進捗表示になる`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        repo.statusFlow.value = SyncStatus(isRunning = true, isInitialScan = true)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.showInitialScanProgress)
    }

    @Test
    fun `同期失敗メッセージは一覧とは別に保持される`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val key = FolderKeys.create("v", "Pictures/a/")
        repo.foldersFlow.value = listOf(summary(key))
        advanceUntilIdle()
        repo.statusFlow.value = SyncStatus(
            isRunning = false,
            failedVolumeCount = 1,
            syncMessage = UserMessage.Text(R.string.sync_volume_unverified, 1)
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        val message = state.errorMessage as UserMessage.Text
        assertEquals(R.string.sync_volume_unverified, message.resId)
        assertEquals("件数が渡されていること", 1, message.args.first())
        assertEquals(1, state.folders.size)
    }

    @Test
    fun `同期後の並び替えがUI状態に反映される`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val a = summary(FolderKeys.create("v", "Pictures/A/"), modifiedSec = 100L)
        val b = summary(FolderKeys.create("v", "Pictures/B/"), modifiedSec = 200L)

        repo.foldersFlow.value = listOf(b, a)
        advanceUntilIdle()
        assertEquals(listOf(b.folderKey, a.folderKey), vm.uiState.value.folders.map { it.folderKey })

        // 同期で A の最新日時が新しくなった場合、一覧を消さずに順序だけ更新する
        val aUpdated = summary(FolderKeys.create("v", "Pictures/A/"), modifiedSec = 300L)
        repo.foldersFlow.value = listOf(aUpdated, b)
        advanceUntilIdle()
        assertEquals(
            listOf(aUpdated.folderKey, b.folderKey),
            vm.uiState.value.folders.map { it.folderKey }
        )
        assertEquals(300L, vm.uiState.value.folders.first().latestModifiedSec)
    }

    @Test
    fun `検索は大文字小文字を区別せず部分一致で絞り込む`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val chatGpt = summary(FolderKeys.create("v", "Pictures/ChatGPT/"))
        val camera = summary(FolderKeys.create("v", "Pictures/Camera/"))
        repo.foldersFlow.value = listOf(chatGpt, camera)
        advanceUntilIdle()

        vm.onSearchQueryChange("chatg")
        advanceUntilIdle()
        assertEquals(listOf(chatGpt.folderKey), vm.uiState.value.folders.map { it.folderKey })

        vm.onSearchQueryChange("CAM")
        advanceUntilIdle()
        assertEquals(listOf(camera.folderKey), vm.uiState.value.folders.map { it.folderKey })

        vm.clearSearch()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.folders.size)
    }

    @Test
    fun `日本語フォルダ名でも部分一致検索できる`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val trip = summary(FolderKeys.create("v", "Pictures/旅行写真/"))
        val food = summary(FolderKeys.create("v", "Pictures/食べ物/"))
        repo.foldersFlow.value = listOf(trip, food)
        advanceUntilIdle()

        vm.onSearchQueryChange("旅行")
        advanceUntilIdle()
        assertEquals(listOf(trip.folderKey), vm.uiState.value.folders.map { it.folderKey })
    }

    @Test
    fun `お気に入りのみ表示で絞り込める`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val favoriteKey = FolderKeys.create("v", "Pictures/Favorite/")
        val otherKey = FolderKeys.create("v", "Pictures/Other/")
        repo.foldersFlow.value = listOf(summary(favoriteKey), summary(otherKey))
        repo.favoriteFoldersFlow.value = listOf(
            FavoriteFolderEntity(favoriteKey, "v", "Pictures/Favorite/", 1L)
        )
        advanceUntilIdle()

        assertTrue(vm.uiState.value.folders.first { it.folderKey == favoriteKey }.isFavorite)
        assertFalse(vm.uiState.value.folders.first { it.folderKey == otherKey }.isFavorite)

        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        assertEquals(listOf(favoriteKey), vm.uiState.value.folders.map { it.folderKey })
        assertTrue(vm.uiState.value.favoritesOnly)

        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.folders.size)
    }

    @Test
    fun `フォルダのお気に入りを連打しても最後の操作が勝つ`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val key = FolderKeys.create("v", "Pictures/Rapid/")
        repo.foldersFlow.value = listOf(summary(key))
        advanceUntilIdle()
        val folder = vm.uiState.value.folders.first()
        assertFalse(folder.isFavorite)

        // 再コンポーズ前の古い表示値のまま2回押した想定
        vm.toggleFolderFavorite(folder)
        vm.toggleFolderFavorite(folder)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.folders.first().isFavorite)
        assertTrue(repo.favoriteFoldersFlow.value.none { it.folderKey == key })
    }

    @Test
    fun `検索とお気に入りフィルタを併用できる`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val favoriteA = FolderKeys.create("v", "Pictures/TravelA/")
        val favoriteB = FolderKeys.create("v", "Pictures/TravelB/")
        repo.foldersFlow.value = listOf(summary(favoriteA), summary(favoriteB))
        repo.favoriteFoldersFlow.value = listOf(
            FavoriteFolderEntity(favoriteA, "v", "Pictures/TravelA/", 1L),
            FavoriteFolderEntity(favoriteB, "v", "Pictures/TravelB/", 2L)
        )
        advanceUntilIdle()

        vm.toggleFavoritesOnly()
        vm.onSearchQueryChange("TravelA")
        advanceUntilIdle()

        assertEquals(listOf(favoriteA), vm.uiState.value.folders.map { it.folderKey })
    }

    @Test
    fun `列数を変更すると設定とUI状態に即時反映される`() = runTest {
        val settings = FakeViewSettings(initial = 3)
        val vm = FolderListViewModel(FakeRepository(), settings, FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        assertEquals(3, vm.uiState.value.columnCount)

        vm.setColumnCount(4)
        advanceUntilIdle()
        assertEquals(4, vm.uiState.value.columnCount)
        assertEquals(4, settings.columnCount.value)

        // 範囲外は 1〜4 に丸める
        vm.setColumnCount(9)
        advanceUntilIdle()
        assertEquals(4, vm.uiState.value.columnCount)
    }

    @Test
    fun `最近閲覧順は閲覧済みを先頭にし未閲覧は更新日時順にする`() = runTest {
        val repo = FakeRepository()
        val settings = FakeViewSettings()
        val vm = FolderListViewModel(repo, settings, FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }

        val a = summary(FolderKeys.create("v", "Pictures/A/"), modifiedSec = 100L)
        val b = summary(FolderKeys.create("v", "Pictures/B/"), modifiedSec = 200L)
        val c = summary(FolderKeys.create("v", "Pictures/C/"), modifiedSec = 300L)
        // DAO は更新日時降順で返す想定
        repo.foldersFlow.value = listOf(c, b, a)
        repo.recentFoldersFlow.value = listOf(
            RecentFolderEntity(a.folderKey, openedAtSec = 100L),
            RecentFolderEntity(b.folderKey, openedAtSec = 200L)
        )
        advanceUntilIdle()

        vm.setSortMode(FolderSortMode.RECENT)
        advanceUntilIdle()
        assertEquals(
            listOf(b.folderKey, a.folderKey, c.folderKey),
            vm.uiState.value.folders.map { it.folderKey }
        )
        assertEquals(FolderSortMode.RECENT, vm.uiState.value.sortMode)

        vm.setSortMode(FolderSortMode.LATEST)
        advanceUntilIdle()
        assertEquals(
            listOf(c.folderKey, b.folderKey, a.folderKey),
            vm.uiState.value.folders.map { it.folderKey }
        )
    }

    @Test
    fun `保存済みのスクロール位置をアンカーから復元する`() = runTest {
        val repo = FakeRepository()
        val a = summary(FolderKeys.create("v", "Pictures/A/"), modifiedSec = 100L)
        val b = summary(FolderKeys.create("v", "Pictures/B/"), modifiedSec = 200L)
        val c = summary(FolderKeys.create("v", "Pictures/C/"), modifiedSec = 300L)
        // DAO は更新日時降順で返す想定
        repo.foldersFlow.value = listOf(c, b, a)
        repo.folderListScroll[FolderSortMode.LATEST] = FolderListScrollPositionEntity(
            sortMode = FolderSortMode.LATEST.name,
            anchorFolderKey = b.folderKey,
            anchorIndex = 1,
            anchorOffsetPx = 48,
            updatedAtSec = 1L
        )
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.isScrollRestored)
        assertEquals(1, state.initialIndex)
        assertEquals(48, state.initialOffset)
        assertEquals(listOf(c.folderKey, b.folderKey, a.folderKey), state.allFolderKeys)
    }

    @Test
    fun `スクロール位置はdebounce後にフォルダキーで保存される`() = runTest {
        val repo = FakeRepository()
        val a = summary(FolderKeys.create("v", "Pictures/A/"), modifiedSec = 300L)
        val b = summary(FolderKeys.create("v", "Pictures/B/"), modifiedSec = 200L)
        val c = summary(FolderKeys.create("v", "Pictures/C/"), modifiedSec = 100L)
        repo.foldersFlow.value = listOf(a, b, c)
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onScrollPositionChanged(index = 2, offsetPx = 32)
        advanceUntilIdle()

        val saved = repo.folderListScroll[FolderSortMode.LATEST]
        assertEquals(c.folderKey, saved?.anchorFolderKey)
        assertEquals(2, saved?.anchorIndex)
        assertEquals(32, saved?.anchorOffsetPx)
    }

    @Test
    fun `検索中やお気に入り絞り込み中のスクロールは保存しない`() = runTest {
        val repo = FakeRepository()
        val a = summary(FolderKeys.create("v", "Pictures/A/"))
        val b = summary(FolderKeys.create("v", "Pictures/B/"))
        repo.foldersFlow.value = listOf(a, b)
        repo.favoriteFoldersFlow.value = listOf(
            FavoriteFolderEntity(a.folderKey, "v", "Pictures/A/", 1L)
        )
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleFavoritesOnly()
        advanceUntilIdle()
        vm.onScrollPositionChanged(index = 0, offsetPx = 10)
        advanceUntilIdle()
        assertTrue(repo.folderListScroll.isEmpty())

        vm.toggleFavoritesOnly()
        vm.onSearchQueryChange("A")
        advanceUntilIdle()
        vm.onScrollPositionChanged(index = 0, offsetPx = 10)
        advanceUntilIdle()
        assertTrue(repo.folderListScroll.isEmpty())

        // フィルタ解除後の通常一覧では保存される
        vm.clearSearch()
        advanceUntilIdle()
        vm.onScrollPositionChanged(index = 1, offsetPx = 20)
        advanceUntilIdle()
        assertEquals(b.folderKey, repo.folderListScroll[FolderSortMode.LATEST]?.anchorFolderKey)
    }

    @Test
    fun `並び順ごとに独立したスクロール位置を復元する`() = runTest {
        val repo = FakeRepository()
        val a = summary(FolderKeys.create("v", "Pictures/A/"), modifiedSec = 300L)
        val b = summary(FolderKeys.create("v", "Pictures/B/"), modifiedSec = 200L)
        val c = summary(FolderKeys.create("v", "Pictures/C/"), modifiedSec = 100L)
        repo.foldersFlow.value = listOf(a, b, c)
        repo.folderListScroll[FolderSortMode.LATEST] = FolderListScrollPositionEntity(
            sortMode = FolderSortMode.LATEST.name,
            anchorFolderKey = b.folderKey,
            anchorIndex = 1,
            anchorOffsetPx = 12,
            updatedAtSec = 1L
        )
        repo.folderListScroll[FolderSortMode.RECENT] = FolderListScrollPositionEntity(
            sortMode = FolderSortMode.RECENT.name,
            anchorFolderKey = c.folderKey,
            anchorIndex = 2,
            anchorOffsetPx = 24,
            updatedAtSec = 1L
        )
        val settings = FakeViewSettings()
        val vm = FolderListViewModel(repo, settings, FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.initialIndex)
        assertEquals(12, vm.uiState.value.initialOffset)

        vm.setSortMode(FolderSortMode.RECENT)
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.initialIndex)
        assertEquals(24, vm.uiState.value.initialOffset)
        assertEquals(FolderSortMode.RECENT, vm.uiState.value.sortMode)

        // 位置を動かさずに戻した場合、LATEST の保存位置を上書きしない
        vm.setSortMode(FolderSortMode.LATEST)
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.initialIndex)
        assertEquals(12, vm.uiState.value.initialOffset)
        assertEquals(b.folderKey, repo.folderListScroll[FolderSortMode.LATEST]?.anchorFolderKey)
    }

    @Test
    fun `前回の続きを状態に反映しクリアできる`() = runTest {
        val repo = FakeRepository()
        val key = FolderKeys.create("v", "Pictures/Resume/")
        repo.foldersFlow.value = listOf(summary(key))
        val store = FakeLastViewedStore(
            LastViewedFolder(
                folderKey = key,
                itemId = "content://image/42",
                itemIndex = 3,
                updatedAtSec = 1L
            )
        )
        val vm = FolderListViewModel(repo, FakeViewSettings(), store)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(key, vm.uiState.value.resumeFolder?.folderKey)
        assertEquals("content://image/42", vm.uiState.value.resumeItemId)
        assertEquals(3, vm.uiState.value.resumeItemIndex)

        vm.clearResume()
        advanceUntilIdle()
        assertNull(vm.uiState.value.resumeFolder)
        assertNull(vm.uiState.value.resumeItemId)
    }

    @Test
    fun `前回の続きカードを非表示にできる`() = runTest {
        val repo = FakeRepository()
        val key = FolderKeys.create("v", "Pictures/Resume/")
        repo.foldersFlow.value = listOf(summary(key))
        val store = FakeLastViewedStore(
            LastViewedFolder(
                folderKey = key,
                itemId = "content://image/42",
                itemIndex = 3,
                updatedAtSec = 1L
            )
        )
        val settings = FakeViewSettings(initialShowResumeCard = true)
        val vm = FolderListViewModel(repo, settings, store)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 既定は表示
        assertTrue(vm.uiState.value.showResumeCard)
        assertEquals(key, vm.uiState.value.resumeFolder?.folderKey)

        vm.setShowResumeCard(false)
        advanceUntilIdle()

        val hidden = vm.uiState.value
        assertFalse(hidden.showResumeCard)
        assertNull("非表示時はカードのフォルダを渡さない", hidden.resumeFolder)
        assertNull("非表示時はカードの画像を渡さない", hidden.resumeItemId)
        // 一覧そのものは変わらない
        assertEquals(1, hidden.folders.size)
        assertFalse(hidden.isFiltered)
        // 設定オブジェクトにも反映される (永続化される値)
        assertFalse(settings.showResumeCard.value)

        // 履歴は消さずに残すので、再表示すると同じフォルダ・画像が出る
        vm.setShowResumeCard(true)
        advanceUntilIdle()
        val shown = vm.uiState.value
        assertTrue(shown.showResumeCard)
        assertEquals(key, shown.resumeFolder?.folderKey)
        assertEquals("content://image/42", shown.resumeItemId)
        assertEquals(3, shown.resumeItemIndex)
    }

    @Test
    fun `前回の続き非表示でも検索やタグ絞り込みは動く`() = runTest {
        val repo = FakeRepository()
        val a = FolderKeys.create("v", "Pictures/TravelA/")
        val b = FolderKeys.create("v", "Pictures/TravelB/")
        repo.foldersFlow.value = listOf(summary(a), summary(b))
        repo.folderTagNamesFlow.value = listOf(FolderTagNameRow(a, 1L, "旅行"))
        val vm = FolderListViewModel(repo, FakeViewSettings(initialShowResumeCard = false), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onSearchQueryChange("TravelA")
        advanceUntilIdle()
        assertEquals(listOf(a), vm.uiState.value.folders.map { it.folderKey })

        vm.clearSearch()
        vm.toggleTagFilter(1L)
        advanceUntilIdle()
        assertEquals(listOf(a), vm.uiState.value.folders.map { it.folderKey })
    }

    @Test
    fun `フォルダに付いたタグがセルに表示される`() = runTest {
        val repo = FakeRepository()
        val key = FolderKeys.create("v", "Pictures/A/")
        repo.foldersFlow.value = listOf(summary(key))
        val tag = TagEntity(tagId = 1L, displayName = "旅行", normalizedName = "旅行", createdAtSec = 1L)
        repo.tagsFlow.value = listOf(tag)
        repo.tagCountsFlow.value = listOf(TagWithCount(1L, "旅行", "旅行", 1L))
        repo.folderTagNamesFlow.value = listOf(FolderTagNameRow(key, 1L, "旅行"))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val folder = vm.uiState.value.folders.single()
        assertEquals(listOf("旅行"), folder.tags.map { it.displayName })
        assertEquals(1, vm.uiState.value.allTags.size)
    }

    @Test
    fun `タグが未設定のフォルダも通常表示される`() = runTest {
        val repo = FakeRepository()
        val withTag = FolderKeys.create("v", "Pictures/A/")
        val withoutTag = FolderKeys.create("v", "Pictures/B/")
        repo.foldersFlow.value = listOf(summary(withTag), summary(withoutTag))
        repo.folderTagNamesFlow.value = listOf(FolderTagNameRow(withTag, 1L, "旅行"))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.folders.size)
        assertEquals(0, vm.uiState.value.folders.first { it.folderKey == withoutTag }.tags.size)
    }

    @Test
    fun `タグのOR絞り込みは指定タグを1つでも持つフォルダを表示する`() = runTest {
        val repo = FakeRepository()
        val a = FolderKeys.create("v", "Pictures/A/")
        val b = FolderKeys.create("v", "Pictures/B/")
        val c = FolderKeys.create("v", "Pictures/C/")
        repo.foldersFlow.value = listOf(summary(a), summary(b), summary(c))
        repo.folderTagNamesFlow.value = listOf(
            FolderTagNameRow(a, 1L, "旅行"),
            FolderTagNameRow(b, 2L, "家族"),
            FolderTagNameRow(c, 2L, "家族")
        )
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleTagFilter(1L)
        advanceUntilIdle()
        assertEquals(listOf(a), vm.uiState.value.folders.map { it.folderKey })
        assertTrue(vm.uiState.value.isFiltered)

        vm.toggleTagFilter(2L)
        advanceUntilIdle()
        assertEquals(setOf(a, b, c), vm.uiState.value.folders.map { it.folderKey }.toSet())

        vm.clearTagFilter()
        advanceUntilIdle()
        assertEquals(3, vm.uiState.value.folders.size)
        assertFalse(vm.uiState.value.isFiltered)
    }

    @Test
    fun `タグのAND絞り込みはすべてのタグを持つフォルダだけを表示する`() = runTest {
        val repo = FakeRepository()
        val both = FolderKeys.create("v", "Pictures/Both/")
        val onlyOne = FolderKeys.create("v", "Pictures/One/")
        repo.foldersFlow.value = listOf(summary(both), summary(onlyOne))
        repo.folderTagNamesFlow.value = listOf(
            FolderTagNameRow(both, 1L, "旅行"),
            FolderTagNameRow(both, 2L, "家族"),
            FolderTagNameRow(onlyOne, 1L, "旅行")
        )
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setTagFilterMode(TagFilterMode.AND)
        vm.toggleTagFilter(1L)
        vm.toggleTagFilter(2L)
        advanceUntilIdle()

        assertEquals(listOf(both), vm.uiState.value.folders.map { it.folderKey })
        assertEquals(TagFilterMode.AND, vm.uiState.value.tagFilter.mode)
    }

    @Test
    fun `タグ絞り込み中はスクロール位置を保存しない`() = runTest {
        val repo = FakeRepository()
        val a = summary(FolderKeys.create("v", "Pictures/A/"))
        repo.foldersFlow.value = listOf(a)
        repo.folderTagNamesFlow.value = listOf(FolderTagNameRow(a.folderKey, 1L, "旅行"))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.toggleTagFilter(1L)
        advanceUntilIdle()
        vm.onScrollPositionChanged(index = 0, offsetPx = 10)
        advanceUntilIdle()

        assertTrue(repo.folderListScroll.isEmpty())
    }

    @Test
    fun `個別付与は既存タグを検索して選択でき、未登録なら新規作成できる`() = runTest {
        val repo = FakeRepository()
        val key = FolderKeys.create("v", "Pictures/A/")
        repo.foldersFlow.value = listOf(summary(key))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.addTagByName(key, "旅行", emptySet())
        advanceUntilIdle()
        assertEquals(setOf(1L), repo.folderTagMap[key])

        // 既存タグと同じ表記ゆれ (全角・空白) でも重複作成しない
        vm.addTagByName(key, "　旅行　", repo.folderTagMap[key]!!)
        advanceUntilIdle()
        assertEquals(1, repo.tagsFlow.value.size)
        assertEquals(setOf(1L), repo.folderTagMap[key])

        vm.setFolderTags(key, emptySet())
        advanceUntilIdle()
        assertEquals(emptySet<Long>(), repo.folderTagMap[key])
        // タグ自体は残る
        assertEquals(1, repo.tagsFlow.value.size)
    }

    @Test
    fun `検索結果の複数フォルダへ既存タグを一括付与できる`() = runTest {
        val repo = FakeRepository()
        val a = FolderKeys.create("v", "Pictures/A/")
        val b = FolderKeys.create("v", "Pictures/B/")
        repo.foldersFlow.value = listOf(summary(a), summary(b))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.addTagsToFolders(setOf(1L, 2L), listOf(a, b))
        advanceUntilIdle()

        assertEquals(setOf(1L, 2L), repo.folderTagMap[a])
        assertEquals(setOf(1L, 2L), repo.folderTagMap[b])
        assertEquals(setOf(1L, 2L), repo.bulkAssigned.single().first)
        assertEquals(listOf(a, b), repo.bulkAssigned.single().second)
    }

    @Test
    fun `一括付与で新規タグを作成できる`() = runTest {
        val repo = FakeRepository()
        val a = FolderKeys.create("v", "Pictures/A/")
        repo.foldersFlow.value = listOf(summary(a))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.addNewTagToFolders("家族", listOf(a))
        advanceUntilIdle()

        assertEquals(1, repo.tagsFlow.value.size)
        assertEquals("家族", repo.tagsFlow.value.single().displayName)
        assertEquals(setOf(1L), repo.folderTagMap[a])
    }

    // ---- Issue #77: 実体が読めないフォルダの扱い ----

    private fun folderUi(key: String, name: String = "folder") = FolderUiModel(
        folderKey = key,
        volumeName = "v",
        relativePath = key.substringAfter(':'),
        folderName = name,
        imageCount = 1L,
        latestModifiedSec = 100L,
        representativeImageUri = "content://img/1"
    )

    @Test
    fun `サムネイル失敗でフォルダの実体確認が1回だけ走る`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val target = folderUi(FolderKeys.create("v", "Pictures/gone/"))
        // 同じフォルダのセルが再コンポーズで何度も失敗通知を出しても、確認は 1 回だけ
        repeat(3) { vm.onFolderThumbnailError(target) }
        advanceUntilIdle()

        assertEquals(
            listOf(FolderKeys.create("v", "Pictures/gone/")),
            repo.verifyCalls
        )
    }

    @Test
    fun `読めたフォルダは次回の失敗で再確認できる`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        val target = folderUi(FolderKeys.create("v", "Pictures/maybe/"))
        repo.verifyResult = 0
        vm.onFolderThumbnailError(target)
        advanceUntilIdle()

        // 一時的なデコード失敗だった場合は、また失敗したら再確認する
        vm.onFolderThumbnailError(target)
        advanceUntilIdle()

        assertEquals(2, repo.verifyCalls.size)
    }

    @Test
    fun `消えたフォルダの前回の続き履歴はクリアされる`() = runTest {
        val repo = FakeRepository()
        val key = FolderKeys.create("v", "Pictures/gone/")
        val store = FakeLastViewedStore(LastViewedFolder(key, "content://img/1", 0, 1L))
        val vm = FolderListViewModel(repo, FakeViewSettings(), store)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        repo.verifyResult = 5
        vm.onFolderThumbnailError(folderUi(key))
        advanceUntilIdle()

        // 消えたフォルダを指したままだと開けないため履歴を消す
        assertNull(store.lastViewed.value)
    }

    @Test
    fun `別フォルダの前回の続き履歴は消さない`() = runTest {
        val repo = FakeRepository()
        val gone = FolderKeys.create("v", "Pictures/gone/")
        val alive = FolderKeys.create("v", "Pictures/alive/")
        val store = FakeLastViewedStore(LastViewedFolder(alive, "content://img/9", 3, 1L))
        val vm = FolderListViewModel(repo, FakeViewSettings(), store)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        repo.verifyResult = 5
        vm.onFolderThumbnailError(folderUi(gone))
        advanceUntilIdle()

        assertEquals(alive, store.lastViewed.value?.folderKey)
        assertEquals(3, store.lastViewed.value?.itemIndex)
    }

    @Test
    fun `確認処理が例外でも一覧は壊れない`() = runTest {
        val base = FakeRepository()
        val repo = object : GalleryRepository by base {
            override suspend fun verifyFolderFromThumbnailFailure(folderKey: String): Int =
                throw IllegalStateException("probe failed")
        }
        val key = FolderKeys.create("v", "Pictures/a/")
        base.foldersFlow.value = listOf(summary(key))
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.onFolderThumbnailError(folderUi(key))
        advanceUntilIdle()

        // 例外が出ても一覧は保持される (表示を守る)
        assertEquals(1, vm.uiState.value.folders.size)
        assertEquals(key, vm.uiState.value.folders.single().folderKey)
    }

    // ---- 「見つからない画像」バナーのスワイプ (Issue #132) ----

    @Test
    fun `スワイプで見つからない画像のバナーを消せる`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 既定では表示する
        assertTrue(vm.uiState.value.showStaleMediaNotice)

        vm.dismissStaleNotice()
        advanceUntilIdle()

        assertFalse("スワイプしても消えていない", vm.uiState.value.showStaleMediaNotice)
    }

    @Test
    fun `手動更新するとスワイプで消したバナーが再表示される`() = runTest {
        val repo = FakeRepository()
        val vm = FolderListViewModel(repo, FakeViewSettings(), FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.dismissStaleNotice()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.showStaleMediaNotice)

        vm.onManualRefreshStarted()
        advanceUntilIdle()

        // 更新後は件数が変わっている可能性があるため、改めて知らせる
        assertTrue("手動更新しても再表示されない", vm.uiState.value.showStaleMediaNotice)
    }

    @Test
    fun `設定で通知をオフにするとスワイプ状態に関係なく表示しない`() = runTest {
        val repo = FakeRepository()
        val settings = FakeViewSettings(initialShowStaleMediaNotice = false)
        val vm = FolderListViewModel(repo, settings, FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showStaleMediaNotice)

        // 手動更新しても、設定がオフなら出さない
        vm.onManualRefreshStarted()
        advanceUntilIdle()

        assertFalse("設定がオフなのに表示している", vm.uiState.value.showStaleMediaNotice)
    }

    @Test
    fun `スワイプで消しても設定は変わらない`() = runTest {
        val repo = FakeRepository()
        val settings = FakeViewSettings()
        val vm = FolderListViewModel(repo, settings, FakeLastViewedStore())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.dismissStaleNotice()
        advanceUntilIdle()

        // スワイプは今回の表示だけを控えめにする操作で、永続設定は変えない
        assertTrue("設定が書き換わっている", settings.showStaleMediaNotice.value)
    }

    // ---- フォルダ内の画像の削除 (Issue #180) ----

    /** 削除に対応した OS として組み立てる (実機の API レベルに依存させない) */
    private fun deletionViewModel(repo: GalleryRepository): FolderListViewModel =
        FolderListViewModel(
            repo,
            FakeViewSettings(),
            FakeLastViewedStore(),
            trashSupported = { true }
        )

    /** フォルダ内画像の固定リスト */
    private fun folderImages(count: Int): List<ImageItem> = (0 until count).map { index ->
        ImageItem(
            id = "id$index",
            mediaId = index.toLong(),
            volumeName = "v",
            uri = "content://image/$index",
            displayName = "$index.jpg",
            sortName = "$index.jpg",
            relativePath = "Pictures/a/",
            folderKey = "v:Pictures/a/",
            folderName = "a",
            dateModifiedSec = index.toLong(),
            size = 1L,
            mimeType = "image/jpeg",
            width = null,
            height = null
        )
    }

    @Test
    fun `フォルダ削除を要求すると確認対象になり取り消せる`() = runTest {
        val vm = deletionViewModel(FakeRepository())
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)
        assertEquals(folder, vm.folderTrashTarget.value)

        vm.cancelTrashFolder()
        assertNull("取り消しても対象が残っている", vm.folderTrashTarget.value)
    }

    @Test
    fun `削除を確認すると最初のバッチが画面に渡る`() = runTest {
        val repo = FakeRepository()
        repo.imagesForFolder = folderImages(3)
        val vm = deletionViewModel(repo)
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)
        vm.confirmTrashFolder()
        advanceUntilIdle()

        assertEquals(listOf("id0", "id1", "id2"), vm.trashRequestUris.value)

        vm.onTrashRequestLaunched()
        assertNull("起動後に残っている", vm.trashRequestUris.value)
    }

    @Test
    fun `承認されると記憶から消えて結果が伝わる`() = runTest {
        val repo = FakeRepository()
        repo.imagesForFolder = folderImages(2)
        val vm = deletionViewModel(repo)
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)
        vm.confirmTrashFolder()
        advanceUntilIdle()
        vm.onTrashRequestLaunched()

        vm.onTrashResult(true)
        advanceUntilIdle()

        assertEquals(listOf("id0", "id1"), repo.forgottenIds)
        val message = vm.lastTrashMessage.value
        assertTrue("結果が件数付きの文言になっていない: $message", message is UserMessage.Plural)
        message as UserMessage.Plural
        assertEquals(R.plurals.trash_done, message.resId)
        assertEquals(2, message.count)
        assertNull(vm.trashRequestUris.value)
    }

    @Test
    fun `承認されなければ何も記憶から消さない`() = runTest {
        val repo = FakeRepository()
        repo.imagesForFolder = folderImages(2)
        val vm = deletionViewModel(repo)
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)
        vm.confirmTrashFolder()
        advanceUntilIdle()
        vm.onTrashRequestLaunched()

        vm.onTrashResult(false)
        advanceUntilIdle()

        assertTrue("未承認なのに忘れている", repo.forgottenIds.isEmpty())
        val message = vm.lastTrashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_cancelled, (message as UserMessage.Text).resId)
    }

    @Test
    fun `上限を超えるフォルダは分けて承認を求める`() = runTest {
        val repo = FakeRepository()
        repo.imagesForFolder = folderImages(ImageTrash.MAX_URIS_PER_REQUEST + 1)
        val vm = deletionViewModel(repo)
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)
        vm.confirmTrashFolder()
        advanceUntilIdle()

        assertEquals(
            ImageTrash.MAX_URIS_PER_REQUEST,
            vm.trashRequestUris.value?.size
        )

        vm.onTrashRequestLaunched()
        vm.onTrashResult(true)
        advanceUntilIdle()

        // 残り 1 件のバッチが続けて渡る
        assertEquals(listOf("id${ImageTrash.MAX_URIS_PER_REQUEST}"), vm.trashRequestUris.value)

        vm.onTrashRequestLaunched()
        vm.onTrashResult(true)
        advanceUntilIdle()

        assertEquals(
            ImageTrash.MAX_URIS_PER_REQUEST + 1,
            repo.forgottenIds.size
        )
        val message = vm.lastTrashMessage.value
        assertTrue(message is UserMessage.Plural)
        assertEquals(ImageTrash.MAX_URIS_PER_REQUEST + 1, (message as UserMessage.Plural).count)
    }

    @Test
    fun `画像が無いフォルダは削除を要求しない`() = runTest {
        val vm = deletionViewModel(FakeRepository())
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)
        vm.confirmTrashFolder()
        advanceUntilIdle()

        assertNull("空フォルダなのに削除要求が立った", vm.trashRequestUris.value)
        val message = vm.lastTrashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_no_target, (message as UserMessage.Text).resId)
    }

    @Test
    fun `非対応のOSでは確認を出さず案内する`() = runTest {
        val vm = FolderListViewModel(
            FakeRepository(),
            FakeViewSettings(),
            FakeLastViewedStore(),
            trashSupported = { false }
        )
        val folder = folderUi(FolderKeys.create("v", "Pictures/a/"), "a")

        vm.requestTrashFolder(folder)

        assertNull("非対応なのに確認対象が立っている", vm.folderTrashTarget.value)
        val message = vm.lastTrashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_unsupported, (message as UserMessage.Text).resId)
    }

    // ---- 複数フォルダのゴミ箱移動 (Issue #213) ----

    @Test
    fun `複数フォルダの削除を要求すると画像のあるフォルダだけ確認対象になる`() = runTest {
        val vm = deletionViewModel(FakeRepository())
        val aKey = FolderKeys.create("v", "Pictures/a/")
        val bKey = FolderKeys.create("v", "Pictures/b/")
        val a = folderUi(aKey, "a").copy(imageCount = 2L)
        val b = folderUi(bKey, "b").copy(imageCount = 0L)

        vm.requestTrashFolders(listOf(a, b))

        assertEquals(listOf(a), vm.bulkTrashTargets.value)

        vm.cancelTrashFolders()
        assertTrue("取り消しても対象が残っている", vm.bulkTrashTargets.value.isEmpty())
    }

    @Test
    fun `複数フォルダの削除を確認すると全フォルダの画像がまとめて渡る`() = runTest {
        val repo = FakeRepository()
        val aKey = FolderKeys.create("v", "Pictures/a/")
        val bKey = FolderKeys.create("v", "Pictures/b/")
        repo.imagesByFolder = mapOf(
            aKey to folderImages(2),
            bKey to folderImages(1).map { it.copy(id = "b0", folderKey = bKey) }
        )
        val vm = deletionViewModel(repo)
        val a = folderUi(aKey, "a").copy(imageCount = 2L)
        val b = folderUi(bKey, "b").copy(imageCount = 1L)

        vm.requestTrashFolders(listOf(a, b))
        vm.confirmTrashFolders()
        advanceUntilIdle()

        assertEquals(listOf("id0", "id1", "b0"), vm.trashRequestUris.value)
        assertTrue("確認対象が残っている", vm.bulkTrashTargets.value.isEmpty())
    }

    @Test
    fun `複数フォルダに画像が無ければ削除を要求しない`() = runTest {
        val vm = deletionViewModel(FakeRepository())
        val aKey = FolderKeys.create("v", "Pictures/a/")
        val a = folderUi(aKey, "a").copy(imageCount = 0L)

        vm.requestTrashFolders(listOf(a))

        assertTrue("空フォルダなのに確認対象が立った", vm.bulkTrashTargets.value.isEmpty())
        val message = vm.lastTrashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_no_target, (message as UserMessage.Text).resId)
    }

    @Test
    fun `複数フォルダの削除でも非対応のOSでは確認を出さない`() = runTest {
        val vm = FolderListViewModel(
            FakeRepository(),
            FakeViewSettings(),
            FakeLastViewedStore(),
            trashSupported = { false }
        )
        val aKey = FolderKeys.create("v", "Pictures/a/")
        val a = folderUi(aKey, "a").copy(imageCount = 2L)

        vm.requestTrashFolders(listOf(a))

        assertTrue("非対応なのに確認対象が立っている", vm.bulkTrashTargets.value.isEmpty())
        val message = vm.lastTrashMessage.value
        assertTrue(message is UserMessage.Text)
        assertEquals(R.string.trash_unsupported, (message as UserMessage.Text).resId)
    }
}
