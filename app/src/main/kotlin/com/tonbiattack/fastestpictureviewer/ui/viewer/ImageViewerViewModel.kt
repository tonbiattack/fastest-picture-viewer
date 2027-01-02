package com.tonbiattack.fastestpictureviewer.ui.viewer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.media.ImageTrash
import com.tonbiattack.fastestpictureviewer.core.ui.UserMessage
import com.tonbiattack.fastestpictureviewer.data.FavoriteImageEntity
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.ui.grid.ImageGridViewSettings
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepository
import com.tonbiattack.fastestpictureviewer.ui.navigation.AdjacentFolders
import com.tonbiattack.fastestpictureviewer.ui.navigation.FolderSequenceStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 画像ビューアの状態 */
data class ImageViewerUiState(
    /** 表示対象の画像一覧 (前後移動はこのリスト内で行う) */
    val images: List<ImageItem> = emptyList(),
    /** 起動時に指していた位置 */
    val initialIndex: Int = 0,
    /** お気に入り登録済みの画像 ID */
    val favoriteIds: Set<String> = emptySet(),
    /** 前のフォルダから移動してきたので末尾の画像から開く (Issue #57) */
    val startsWithLastImage: Boolean = false
)

/**
 * 画像詳細画面の ViewModel。
 *
 * - フォルダ識別子・初期位置は SavedStateHandle から復元する (Issue #4)
 * - 通常フォルダのほか、お気に入り画像だけの連続ビューアにも対応する
 * - 画像お気に入りはフォルダお気に入りとは独立して Room に保存する
 */
class ImageViewerViewModel(
    private val repository: GalleryRepository,
    private val savedStateHandle: SavedStateHandle,
    private val folderSequenceStore: FolderSequenceStore = FolderSequenceStore(),
    private val slideshowSettings: SlideshowSettings? = null,
    /**
     * 画像一覧の並び順 (Issue #137)。
     *
     * グリッドと同じ並び順で読まないと、グリッドで選んだ位置と
     * ビューアが開く画像がずれる。null なら名前順（従来の動作）。
     */
    private val gridViewSettings: ImageGridViewSettings? = null,
    /**
     * この OS がゴミ箱移動の要求に対応しているか。
     *
     * Android 11 未満では確認ダイアログを出せないため、メニューを出さずに案内する。
     * テストでは実機に依存させないよう差し替えられるようにしておく (Issue #202)。
     */
    private val trashSupported: () -> Boolean = { ImageTrash.isSupported() }
) : ViewModel() {

    private val rawFolderKey: String = savedStateHandle.get<String>(KEY_FOLDER).orEmpty()

    private val favoritesOnly: Boolean = when (val raw: Any? = savedStateHandle[KEY_FAVORITES_ONLY]) {
        is Boolean -> raw
        is String -> raw.toBoolean()
        else -> false
    }

    /** お気に入りビューアの「全件」はフォルダ指定なしを表す */
    private val favoriteFolderFilter: String? =
        rawFolderKey.takeIf { it.isNotEmpty() && it != ALL_FAVORITES }

    /**
     * ナビゲーション引数は型を宣言していないと String で入るため、
     * Int / String / Long のいずれでも安全に読み取る。
     */
    private val requestedIndex: Int = run {
        val raw: Any? = savedStateHandle[KEY_INDEX]
        val index = when (raw) {
            is Int -> raw
            is Long -> raw.toInt()
            is String -> raw.toIntOrNull() ?: 0
            else -> 0
        }
        index.takeIf { it >= 0 } ?: 0
    }

    /** 前のフォルダから移動してきたか。末尾の画像から開く (Issue #57) */
    private val openFromEnd: Boolean = when (val raw: Any? = savedStateHandle[KEY_FROM_END]) {
        is Boolean -> raw
        is String -> raw.toBoolean()
        else -> false
    }

    /**
     * グリッドでタップした画像の ID。
     *
     * お気に入りのみ表示など絞り込み中は、グリッドの並び順と
     * ここで読む一覧の並び順が一致しないことがある。位置ではなく ID を
     * 手がかりにすることで、タップした画像を確実に開く (Issue #157)
     */
    private val requestedItemId: String? =
        savedStateHandle.get<String>(KEY_ITEM_ID)?.takeIf { it.isNotEmpty() }

    private val imagesFlow: Flow<List<ImageItem>> =
        if (favoritesOnly && favoriteFolderFilter == null) {
            // フォルダをまたぐお気に入り一覧は専用クエリで読む
            repository.observeFavoriteImages(null)
        } else {
            // グリッドと同じ並び順で読む (Issue #137)。
            // フォルダ個別の上書きも反映する (Issue #143)
            val settings = gridViewSettings
            if (settings == null) {
                repository.observeImages(rawFolderKey)
            } else {
                @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                combine(settings.sortMode, settings.folderSortOverrides) { global, overrides ->
                    overrides[rawFolderKey] ?: global
                }.flatMapLatest { mode ->
                    repository.observeImages(rawFolderKey, mode)
                }
            }
        }

    /** 連打時も最後の操作が勝つよう、DB 書き込みを直列化する */
    private val favoriteMutex = Mutex()

    /** DB 反映を待たずに星の状態を即時反映する */
    private val favoriteOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    val uiState: StateFlow<ImageViewerUiState> = combine(
        imagesFlow,
        repository.observeFavorites(),
        favoriteOverrides
    ) { images: List<ImageItem>, favorites: List<FavoriteImageEntity>, overrides: Map<String, Boolean> ->
        val favoriteIds = favorites.mapTo(hashSetOf()) { it.itemId }
        overrides.forEach { (itemId, favorite) ->
            if (favorite) favoriteIds.add(itemId) else favoriteIds.remove(itemId)
        }
        // フォルダ内のお気に入りは、グリッドと同じ並び順で読んだ一覧を絞り込む。
        // 専用クエリ（常に名前順）だと並び順がグリッドとずれる (Issue #157)。
        // フォルダをまたぐ一覧はクエリ側で絞り込み済みなのでそのまま使う
        val visibleImages = if (favoritesOnly && favoriteFolderFilter != null) {
            images.filter { it.id in favoriteIds }
        } else {
            images
        }
        ImageViewerUiState(
            images = visibleImages,
            initialIndex = if (openFromEnd && visibleImages.isNotEmpty()) {
                // 前のフォルダから移動したときは末尾の画像から開く (Issue #57)
                visibleImages.lastIndex
            } else {
                resolveInitialIndex(visibleImages)
            },
            favoriteIds = favoriteIds,
            startsWithLastImage = openFromEnd
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ImageViewerUiState(images = emptyList(), initialIndex = requestedIndex)
    )

    /**
     * 起動時に表示する位置を決める。
     *
     * タップした画像の ID が分かっていればその位置を優先し、無い場合だけ
     * 経路で渡された位置を使う (Issue #157)
     */
    private fun resolveInitialIndex(images: List<ImageItem>): Int {
        if (images.isEmpty()) return 0
        val byId = requestedItemId?.let { id -> images.indexOfFirst { it.id == id } } ?: -1
        if (byId >= 0) return byId
        return requestedIndex.coerceIn(0, images.lastIndex)
    }

    /** ページ移動時の位置保持 (プロセス再生成後に同じ画像を開く) */
    fun onPageChanged(index: Int) {
        savedStateHandle[KEY_PAGE] = index
    }

    // ---- スライドショー (Issue #124) ----

    /**
     * スライドショーの再生状態。
     *
     * 保存はしない。画面を開き直した直後に勝手に再生が始まらないよう、既定は停止。
     */
    private val _slideshowState = MutableStateFlow(SlideshowState.STOPPED)
    val slideshowState: StateFlow<SlideshowState> = _slideshowState.asStateFlow()

    /** 表示間隔。設定が無い場合は既定値で動く */
    val slideshowInterval: StateFlow<SlideshowInterval> =
        slideshowSettings?.interval ?: MutableStateFlow(SlideshowInterval.DEFAULT)

    /** スライドショーを開始する。画像が 1 枚以下なら何もしない */
    fun startSlideshow() {
        if (uiState.value.images.size <= 1) return
        _slideshowState.value = SlideshowState.PLAYING
    }

    /** 再生と一時停止を切り替える */
    fun toggleSlideshow() {
        _slideshowState.value = when (_slideshowState.value) {
            SlideshowState.PLAYING -> SlideshowState.PAUSED
            SlideshowState.STOPPED, SlideshowState.PAUSED -> {
                if (uiState.value.images.size <= 1) {
                    SlideshowState.STOPPED
                } else {
                    SlideshowState.PLAYING
                }
            }
        }
    }

    /** 一時停止する（状態は保持し、再開できるようにする） */
    fun pauseSlideshow() {
        if (_slideshowState.value == SlideshowState.PLAYING) {
            _slideshowState.value = SlideshowState.PAUSED
        }
    }

    /** スライドショーを終了する。操作 UI も通常表示に戻す */
    fun stopSlideshow() {
        _slideshowState.value = SlideshowState.STOPPED
    }

    /**
     * バックグラウンドへ移行したときに呼ぶ。
     *
     * 復帰時に意図せず再生が再開しないよう、停止ではなく一時停止にする。
     * 利用者が明示的に再開したときだけ進む。
     */
    fun onEnterBackground() {
        pauseSlideshow()
    }

    /** 表示間隔を変更して保存する。再生中なら次の切り替えから新しい間隔になる */
    fun setSlideshowInterval(interval: SlideshowInterval) {
        slideshowSettings?.setInterval(interval)
    }

    /**
     * ランダムジャンプのジャンプ先インデックスを返す (Issue #58)。
     * 画像が無ければ null。現在表示中の画像は可能な限り避ける。
     * 画面履歴や戻る階層は増やさず、同じビューア内でページを移るだけ。
     */
    fun randomJumpTarget(currentIndex: Int): Int? =
        RandomJumpMath.pickTarget(
            count = uiState.value.images.size,
            currentIndex = currentIndex
        )

    /**
     * 前後のフォルダ (Issue #57)。フォルダ一覧で表示中の並び・絞り込み結果を引き継ぐ。
     * お気に入り画像の全件ビューアなどフォルダに紐付かない画面では常に NONE。
     */
    val adjacentFolders: StateFlow<AdjacentFolders> =
        folderSequenceStore.folderKeys
            .map { keys -> adjacentOf(keys) }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = AdjacentFolders.NONE
            )

    private fun adjacentOf(keys: List<String>): AdjacentFolders {
        if (favoritesOnly || rawFolderKey.isEmpty() || rawFolderKey == ALL_FAVORITES) {
            return AdjacentFolders.NONE
        }
        val index = keys.indexOf(rawFolderKey)
        if (index < 0) return AdjacentFolders.NONE
        return AdjacentFolders(
            previous = keys.getOrNull(index - 1),
            next = keys.getOrNull(index + 1)
        )
    }

    /** 画像のお気に入りをワンタップで切り替える */
    fun toggleFavorite(itemId: String, currentFavorite: Boolean) {
        // 再コンポーズ前の連打でも、最新の override を優先して次の状態を決める
        val next = !(favoriteOverrides.value[itemId] ?: currentFavorite)
        favoriteOverrides.update { it + (itemId to next) }
        viewModelScope.launch {
            favoriteMutex.withLock {
                try {
                    repository.setFavorite(itemId, next)
                    // DB の Flow が追いつくまで override を残し、表示のちらつきを防ぐ
                    withTimeoutOrNull(1_000L) {
                        repository.observeFavorites().first { favorites ->
                            favorites.any { it.itemId == itemId } == next
                        }
                    }
                    favoriteOverrides.update { current ->
                        if (current[itemId] == next) current - itemId else current
                    }
                } catch (t: Exception) {
                    // 失敗時は楽観更新を戻し、DB の状態に整合させる
                    favoriteOverrides.update { current ->
                        if (current[itemId] == next) current - itemId else current
                    }
                }
            }
        }
    }

    // ---- 画像のゴミ箱移動 (Issue #202) ----

    /** ゴミ箱移動の確認ダイアログに出す画像 ID。null ならダイアログを出さない */
    private val _trashTarget = MutableStateFlow<String?>(null)
    val trashTarget: StateFlow<String?> = _trashTarget.asStateFlow()

    /** 移動の結果メッセージ (表示したら [clearTrashMessage] で消す) */
    private val _trashMessage = MutableStateFlow<UserMessage?>(null)
    val trashMessage: StateFlow<UserMessage?> = _trashMessage.asStateFlow()

    /**
     * 承認待ちの画像 ID。
     * OS の確認ダイアログから戻ってきたとき、結果と対象を突き合わせるために保持する。
     */
    private var pendingTrashIds: List<String> = emptyList()

    /** ゴミ箱移動の確認ダイアログを開く。非対応の OS では案内だけ出す */
    fun requestTrash(itemId: String) {
        if (itemId.isEmpty()) return
        if (!trashSupported()) {
            _trashMessage.value = UserMessage.Text(R.string.trash_unsupported)
            return
        }
        _trashTarget.value = itemId
    }

    /** 確認ダイアログを閉じる */
    fun cancelTrash() {
        _trashTarget.value = null
    }

    /**
     * 確認ダイアログで「ゴミ箱へ移動」が押されたときに、OS へ渡す対象を確定する。
     *
     * @return 移動対象の content URI (画像 ID)。対象が無ければ null
     */
    fun beginTrash(): List<String>? {
        val itemId = _trashTarget.value
        _trashTarget.value = null
        if (itemId == null) return null
        if (uiState.value.images.none { it.id == itemId }) {
            _trashMessage.value = UserMessage.Text(R.string.trash_target_gone)
            return null
        }
        pendingTrashIds = listOf(itemId)
        return pendingTrashIds
    }

    /** ゴミ箱移動の要求 (IntentSender) を作れなかったときに呼ぶ */
    fun onTrashRequestFailed() {
        pendingTrashIds = emptyList()
        _trashMessage.value = UserMessage.Text(R.string.trash_failed)
    }

    /**
     * OS の確認ダイアログの結果を受け取る。
     * 承認されたときだけ、このアプリの記録からも画像を取り除く。
     */
    fun onTrashResult(approved: Boolean) {
        val targets = pendingTrashIds
        pendingTrashIds = emptyList()
        if (targets.isEmpty()) return
        if (!approved) {
            _trashMessage.value = UserMessage.Text(R.string.trash_cancelled)
            return
        }
        viewModelScope.launch {
            try {
                val removed = repository.forgetDeletedImages(targets)
                _trashMessage.value = if (removed > 0) {
                    UserMessage.Plural(R.plurals.trash_done, removed)
                } else {
                    UserMessage.Text(R.string.trash_target_gone)
                }
            } catch (t: Exception) {
                _trashMessage.value = UserMessage.Text(R.string.trash_failed)
            }
        }
    }

    /** 表示済みの移動メッセージを消す */
    fun clearTrashMessage() {
        _trashMessage.value = null
    }

    companion object {
        /** お気に入りビューアで全フォルダを対象にする場合の folderKey */
        const val ALL_FAVORITES = "_all_"

        private const val KEY_FOLDER = "folderKey"
        private const val KEY_INDEX = "startIndex"
        private const val KEY_PAGE = "currentPage"
        private const val KEY_FROM_END = "fromEnd"
        private const val KEY_FAVORITES_ONLY = "favoritesOnly"
        private const val KEY_ITEM_ID = "itemId"
    }
}
