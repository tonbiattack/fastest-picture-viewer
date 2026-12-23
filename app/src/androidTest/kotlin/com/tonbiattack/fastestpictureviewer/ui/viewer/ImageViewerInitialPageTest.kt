package com.tonbiattack.fastestpictureviewer.ui.viewer

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.tonbiattack.fastestpictureviewer.repository.StaleCleanupResult
import com.tonbiattack.fastestpictureviewer.repository.SyncMode
import com.tonbiattack.fastestpictureviewer.repository.SyncResult
import com.tonbiattack.fastestpictureviewer.repository.SyncStatus
import com.tonbiattack.fastestpictureviewer.repository.UnreadableFolderSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 画像一覧が空の状態でビューアを開き、読み込み後に画像 ID の位置へ移動できることを確認する。
 *
 * 検索やお気に入りで絞り込んだグリッドから開くと、渡される index は絞り込み後の位置だが、
 * ビューアの画像一覧はフォルダ全体を読み込む。画像 ID から解決した位置が Pager に反映されないと、
 * 絞り込み前の位置の画像（前の画像）が表示されてしまう。
 */
@RunWith(AndroidJUnit4::class)
class ImageViewerInitialPageTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun 画像読み込み後にタップした画像の位置から開く() {
        val images = (1..6).map { index ->
            ImageItem(
                id = "content://media/external/images/media/$index",
                mediaId = index.toLong(),
                volumeName = "external_primary",
                uri = "content://media/external/images/media/$index",
                displayName = "bugtest-$index.png",
                sortName = "bugtest-$index.png",
                relativePath = "Pictures/PictobiBugTest/",
                folderKey = "external_primary:Pictures/PictobiBugTest/",
                folderName = "PictobiBugTest",
                dateModifiedSec = 1_700_000_000L + index,
                size = 1_000L,
                mimeType = "image/png",
                width = 1200,
                height = 900
            )
        }
        val repository = FakeGalleryRepository()
        val viewModel = ImageViewerViewModel(
            repository = repository,
            savedStateHandle = SavedStateHandle(
                mapOf(
                    "folderKey" to "external_primary:Pictures/PictobiBugTest/",
                    // 絞り込み後の先頭をタップした想定。フォルダ全体では 5 番目
                    "startIndex" to 0,
                    "itemId" to images[4].id
                )
            ),
            trashSupported = { false }
        )

        composeRule.setContent {
            ImageViewerScreen(
                viewModel = viewModel,
                onBack = { _, _ -> }
            )
        }
        composeRule.waitForIdle()

        // 最初は画像一覧が空で、あとからフォルダ全体の画像が届く
        repository.imagesFlow.value = images

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("5 / 6").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText("5 / 6").assertCountEquals(2)
        composeRule.onNodeWithText("bugtest-5.png").assertIsDisplayed()
    }

    /**
     * ビューアのテストで使う最小限のリポジトリ。画像一覧だけを差し替えられる。
     */
    private class FakeGalleryRepository : GalleryRepository {
        val imagesFlow = MutableStateFlow<List<ImageItem>>(emptyList())

        override fun observeFolderSummaries(): Flow<List<FolderSummaryRow>> = flowOf(emptyList())

        override fun observeRepresentatives(): Flow<List<RepresentativeImageRow>> = flowOf(emptyList())

        override suspend fun rebuildFolderSummaryCache() = Unit

        override fun observeImages(folderKey: String, sortMode: ImageSortMode): Flow<List<ImageItem>> =
            imagesFlow

        override val syncStatus: StateFlow<SyncStatus> = MutableStateFlow(SyncStatus.IDLE)

        override suspend fun sync(mode: SyncMode, canDelete: Boolean): SyncResult = TODO()

        override suspend fun refreshFolder(folderKey: String, canDelete: Boolean): FolderRefreshResult =
            TODO()

        override suspend fun setFavorite(itemId: String, favorite: Boolean) = Unit

        override fun observeFavorites(): Flow<List<FavoriteImageEntity>> = flowOf(emptyList())

        override suspend fun forgetDeletedImages(itemIds: Collection<String>): Int = 0

        override fun observeExcludedFolders(): Flow<List<ExcludedFolderEntity>> = flowOf(emptyList())

        override suspend fun excludeFolder(volumeName: String, relativePath: String) = Unit

        override suspend fun includeFolder(folderKey: String) = Unit

        override fun observeFavoriteFolders(): Flow<List<FavoriteFolderEntity>> = flowOf(emptyList())

        override suspend fun setFolderFavorite(
            folderKey: String,
            volumeName: String,
            relativePath: String,
            favorite: Boolean
        ) = Unit

        override fun observeFavoriteImages(folderKey: String?): Flow<List<ImageItem>> = imagesFlow

        override fun observeRecentFolders(): Flow<List<RecentFolderEntity>> = flowOf(emptyList())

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

        override fun observeTags(): Flow<List<TagEntity>> = flowOf(emptyList())

        override fun observeTagsWithCount(): Flow<List<TagWithCount>> = flowOf(emptyList())

        override fun observeFolderTagNames(): Flow<List<FolderTagNameRow>> = flowOf(emptyList())

        override suspend fun findOrCreateTag(rawName: String): TagEntity? = null

        override suspend fun setFolderTags(folderKey: String, tagIds: Set<Long>) = Unit

        override suspend fun addTagsToFolders(tagIds: Set<Long>, folderKeys: Collection<String>) = Unit

        override suspend fun renameTag(tagId: Long, rawName: String): Boolean = false

        override suspend fun deleteTag(tagId: Long) = Unit

        override suspend fun backfillMissingNaturalSortKeys() = Unit

        override suspend fun verifyFolderReadability(folderKey: String, limit: Int): Int = 0

        override suspend fun clearUnreadableImages() = Unit

        override suspend fun validateAllFolders(): Int = 0

        override suspend fun getUnreadableFolderSummary(): List<UnreadableFolderSummary> = emptyList()

        override suspend fun cleanupStaleEntries(dryRun: Boolean): StaleCleanupResult =
            StaleCleanupResult(0, 0, 0)

        override suspend fun verifyImageReadable(item: ImageItem): Boolean = false

        override suspend fun verifyFolderFromThumbnailFailure(folderKey: String): Int = 0
    }
}
