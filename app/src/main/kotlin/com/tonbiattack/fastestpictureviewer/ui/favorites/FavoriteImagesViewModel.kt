package com.tonbiattack.fastestpictureviewer.ui.favorites

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tonbiattack.fastestpictureviewer.core.util.FolderNames
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepository
import com.tonbiattack.fastestpictureviewer.ui.grid.ImageGridViewSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** お気に入り画像の表示モード */
enum class FavoriteViewMode {
    /** フォルダ別 */
    FOLDERS,

    /** 全件まとめて */
    ALL
}

/** フォルダ別表示の 1 グループ */
data class FavoriteFolderGroup(
    val folderKey: String,
    val folderName: String,
    val images: List<ImageItem>
) {
    val imageCount: Int get() = images.size
    val representativeImage: ImageItem? get() = images.firstOrNull()
}

/** お気に入り画像をフォルダ単位にまとめる純粋ロジック (入力順を維持する) */
object FavoriteGrouping {
    fun group(images: List<ImageItem>): List<FavoriteFolderGroup> =
        images
            .groupBy { it.folderKey }
            .map { (folderKey, folderImages) ->
                FavoriteFolderGroup(
                    folderKey = folderKey,
                    folderName = FolderNames.parse(folderImages.first().relativePath),
                    images = folderImages
                )
            }
}

/** お気に入り画像画面の状態 */
data class FavoriteImagesUiState(
    val isLoading: Boolean = true,
    val mode: FavoriteViewMode = FavoriteViewMode.FOLDERS,
    val groups: List<FavoriteFolderGroup> = emptyList(),
    val selectedFolderKey: String? = null,
    val selectedFolderName: String? = null,
    val selectedImages: List<ImageItem> = emptyList(),
    val allImages: List<ImageItem> = emptyList(),
    val allIndexById: Map<String, Int> = emptyMap()
)

/**
 * お気に入り画像の一覧 ViewModel。
 *
 * 全件表示は「フォルダの最終更新日時降順 → フォルダキー昇順 → フォルダ内の自然順」で
 * 取得した一覧をそのまま使い、フォルダ単位のまとまりを維持する。
 *
 * スクロール位置は一覧ごと (フォルダ別・全件・選択中のフォルダ) に保存し、
 * 画面を開き直したときに同じ位置へ戻す。
 */
class FavoriteImagesViewModel(
    private val repository: GalleryRepository,
    private val gridViewSettings: ImageGridViewSettings
) : ViewModel() {

    private val mode = MutableStateFlow(FavoriteViewMode.FOLDERS)
    private val selectedFolderKey = MutableStateFlow<String?>(null)
    private val favoriteMutex = Mutex()

    private val scroll = FavoriteScrollCoordinator(
        scope = viewModelScope,
        load = { listKey ->
            repository.getScrollPosition(listKey)?.let { saved ->
                FavoriteScrollRestore(
                    loaded = true,
                    anchorKey = saved.anchorItemId,
                    fallbackIndex = saved.anchorIndex,
                    offsetPx = saved.anchorOffsetPx
                )
            }
        },
        save = { listKey, anchorKey, index, offsetPx ->
            repository.saveScrollPosition(listKey, anchorKey, index, offsetPx)
        },
        isEnabled = { gridViewSettings.restoreScrollPosition.value }
    )

    /** 一覧キーごとの復元情報 */
    val scrollRestores: StateFlow<Map<String, FavoriteScrollRestore>> = scroll.restores

    init {
        scroll.restore(FavoriteScrollKeys.FOLDERS)
        scroll.restore(FavoriteScrollKeys.ALL)
        // 復元を無効にしたら、次に開いたときに古い位置へ飛ばないよう状態を捨てる
        viewModelScope.launch {
            gridViewSettings.restoreScrollPosition.collect { enabled ->
                if (!enabled) scroll.reset()
            }
        }
    }

    val uiState: StateFlow<FavoriteImagesUiState> = combine(
        repository.observeFavoriteImages(null),
        mode,
        selectedFolderKey
    ) { images: List<ImageItem>, currentMode: FavoriteViewMode, selected: String? ->
        val groups = FavoriteGrouping.group(images)
        val selectedGroup = selected?.let { key -> groups.firstOrNull { it.folderKey == key } }
        FavoriteImagesUiState(
            isLoading = false,
            mode = currentMode,
            groups = groups,
            selectedFolderKey = selected,
            selectedFolderName = selectedGroup?.folderName
                ?: selected?.let { FolderNames.fromFolderKey(it) },
            selectedImages = selectedGroup?.images ?: emptyList(),
            allImages = images,
            allIndexById = images.mapIndexed { index, item -> item.id to index }.toMap()
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FavoriteImagesUiState()
    )

    /** 表示モードを切り替える。フォルダ選択中なら解除する */
    fun setMode(newMode: FavoriteViewMode) {
        mode.value = newMode
        selectedFolderKey.value = null
    }

    /** フォルダ別表示からフォルダを選ぶ */
    fun selectFolder(folderKey: String) {
        selectedFolderKey.value = folderKey
        scroll.restore(FavoriteScrollKeys.folder(folderKey))
    }

    /** 選択中のフォルダを閉じる */
    fun clearSelection() {
        selectedFolderKey.value = null
    }

    /** 一覧のスクロール位置を受け取る。落ち着いてから保存する */
    fun onScrollPositionChanged(
        listKey: String,
        anchorKey: String?,
        index: Int,
        offsetPx: Int
    ) {
        scroll.onScroll(listKey, anchorKey, index, offsetPx)
    }

    /** 画面を離れるときに待ち中のスクロール位置を書き出す */
    fun flushScrollPosition() {
        scroll.flushAll()
    }

    /** お気に入りを解除する。一覧は Room の Flow 経由で更新される */
    fun removeFavorite(itemId: String) {
        viewModelScope.launch {
            favoriteMutex.withLock {
                runCatching { repository.setFavorite(itemId, false) }
            }
        }
    }
}
