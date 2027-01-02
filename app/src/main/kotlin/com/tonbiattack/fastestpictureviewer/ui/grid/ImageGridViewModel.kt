package com.tonbiattack.fastestpictureviewer.ui.grid

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.ui.UserMessage
import com.tonbiattack.fastestpictureviewer.core.util.FolderNames
import com.tonbiattack.fastestpictureviewer.core.util.ImageSortMode
import com.tonbiattack.fastestpictureviewer.data.FavoriteImageEntity
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.perf.StartupTrace
import com.tonbiattack.fastestpictureviewer.repository.FolderRefreshFailure
import com.tonbiattack.fastestpictureviewer.repository.FolderRefreshResult
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 画像詳細から戻ったときにグリッドで表示する位置 */
data class ImageGridScrollTarget(
    val itemId: String?,
    val fallbackIndex: Int,
    val requestId: Long
)

/** 画像グリッド画面の状態 */
data class ImageGridUiState(
    /** フォルダ識別子 (未初期化の場合は null) */
    val folderKey: String? = null,
    /** フォルダ表示名 */
    val folderName: String = "",
    /** フィルタ適用後の画像一覧。同期中でも決して空配列に戻さない */
    val images: List<ImageItem> = emptyList(),
    /** フィルタ前の全画像一覧 (スクロール保存・復帰解決用) */
    val allImages: List<ImageItem> = emptyList(),
    /** お気に入り登録済みの画像 ID */
    val favoriteIds: Set<String> = emptySet(),
    /** ファイル名検索クエリ */
    val searchQuery: String = "",
    /** お気に入りのみ表示中か */
    val favoritesOnly: Boolean = false,
    /** このフォルダに実際に適用中の並び順 (Issue #130 / #143) */
    val sortMode: ImageSortMode = ImageSortMode.DEFAULT,
    /** 全体の並び順 (Issue #143)。フォルダ個別の上書きが無いときに使う */
    val globalSortMode: ImageSortMode = ImageSortMode.DEFAULT,
    /** このフォルダだけ並び順を変えているか (Issue #143) */
    val hasFolderSortOverride: Boolean = false,
    /** フォルダを開いたときに前回の位置へ戻すか (Issue #147) */
    val restoreScrollPosition: Boolean = true,
    /** 復元する先頭インデックス */
    val initialIndex: Int = 0,
    /** 復元する先頭アイテムのピクセルオフセット */
    val initialOffset: Int = 0,
    /** フォルダ別スクロール位置の読み込みが完了したか */
    val isScrollRestored: Boolean = false,
    /** 画像グリッドの列数 (1〜8) */
    val columnCount: Int = 3,
    /** 縦向き用に保存されている列数 (Issue #44) */
    val portraitColumnCount: Int = 3,
    /** 横向き用に保存されている列数 (Issue #44) */
    val landscapeColumnCount: Int = 3,
    /** 詳細画面から戻った際のスクロール先 */
    val scrollTarget: ImageGridScrollTarget? = null,
    /** 詳細画面から戻るたびに増える世代。グリッド再生成のキーに使う */
    val returnRequestId: Long = 0L,
    /** 背景同期中 */
    val isSyncing: Boolean = false
) {
    /** ルート引数がまだ届いていない (ナビ引数なしで生成された) 場合のみ true */
    val isWaitingNavArgs: Boolean get() = folderKey == null

    /** ファイル名検索中か */
    val isSearching: Boolean get() = searchQuery.isNotBlank()

    /**
     * 検索・お気に入りフィルタ中か。
     *
     * この間のスクロール位置は DB へ保存しない (通常一覧の保存位置を汚さないため)。
     * ただし画面内の位置はメモリに控え、詳細から戻ったときに使う (Issue #198)
     */
    val isFiltered: Boolean get() = isSearching || favoritesOnly
}

/** スクロール位置の復元情報 */
private data class ScrollRestore(
    val loaded: Boolean,
    val anchorItemId: String?,
    val fallbackIndex: Int,
    val offsetPx: Int
)

/** 検索とお気に入りフィルタ */
private data class GridFilter(
    val query: String,
    val favoritesOnly: Boolean
)

/**
 * 絞り込み中に見ていた位置 (Issue #198)。
 *
 * 検索・お気に入りのみ表示の間は、通常一覧の保存位置を汚さないよう DB へは書かない。
 * 詳細画面から戻ったときや列数変更で同じ位置へ戻すために、メモリ上だけに控える。
 */
private data class FilteredScroll(
    /** この位置を記録したときの絞り込み条件 */
    val signature: String,
    /** 画面先頭にあった画像 ID */
    val anchorItemId: String?,
    /** 先頭インデックス */
    val firstIndex: Int,
    /** 末尾インデックス */
    val lastIndex: Int,
    /** 先頭アイテムのピクセルオフセット */
    val offsetPx: Int
)

/** 絞り込み条件と、その条件で最後に見ていた位置 */
private data class FilterContext(
    val overrides: Map<String, Boolean>,
    val filter: GridFilter,
    val filteredScroll: FilteredScroll?
)

/** UI 合成用のコンテキスト */
private data class GridUiContext(
    val favoriteOverrides: Map<String, Boolean>,
    val restore: ScrollRestore,
    val columns: ColumnSettings,
    val scrollTarget: ImageGridScrollTarget?,
    val returnRequestId: Long,
    val filter: GridFilter,
    val filteredScroll: FilteredScroll?
) {
    val isFiltered: Boolean get() = filter.query.isNotBlank() || filter.favoritesOnly

    /** 今の絞り込み条件を表す署名 */
    val filterSignature: String get() = "${filter.query}|${filter.favoritesOnly}"

    /** 今の条件で記録した位置。条件が変わっていれば null */
    val currentFilteredScroll: FilteredScroll?
        get() = filteredScroll?.takeIf { it.signature == filterSignature }
}

/** 向き別の列数設定 (Issue #44) */
private data class ColumnSettings(
    val portrait: Int,
    val landscape: Int,
    val current: Int
)

/**
 * フォルダ内画像一覧の ViewModel。
 *
 * - Room の Flow を直接購読し、同期開始時に一覧を空にしない (Issue #3)
 * - 画像お気に入りの星を一覧から直接切り替えられる (Issue #27)
 * - フォルダ別のスクロール位置を Room に保存し、再入場・再起動後も復元する (Issue #21)
 * - 列数 (1〜8) をフォルダ一覧とは独立して永続化する (Issue #34 / Issue #163)
 * - 詳細画面で最後に見ていた画像 ID を受け取り、戻り先の位置を解決する (Issue #35)
 * - お気に入りフィルタ・ファイル名検索を読み込み済みリストに対して行う (Issue #39)
 * - 絞り込み中も表示位置をメモリに控え、詳細から戻ったときに保つ (Issue #198)
 */
class ImageGridViewModel(
    private val repository: GalleryRepository,
    private val savedStateHandle: SavedStateHandle,
    private val viewSettings: ImageGridViewSettings
) : ViewModel() {

    /** ルート引数から復元されたフォルダ識別子 */
    private val folderKey: String? = savedStateHandle[KEY_FOLDER]

    /** 連打時も最後の操作が勝つよう、DB 書き込みを直列化する */
    private val favoriteMutex = Mutex()

    /** DB 反映を待たずに星の状態を即時反映する */
    private val favoriteOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    private val searchQuery = MutableStateFlow(savedStateHandle.get<String>(KEY_SEARCH_QUERY).orEmpty())
    private val favoritesOnly = MutableStateFlow(savedStateHandle.get<Boolean>(KEY_FAVORITES_ONLY) ?: false)

    /** フォルダ単体の読み直し中か (Issue #196)。引っ張って更新のインジケータに使う */
    private val refreshing = MutableStateFlow(false)

    /** 読み直しの結果を利用者に伝える文言 (Issue #196) */
    private val refreshMessage = MutableStateFlow<UserMessage?>(null)

    private val filterFlow = combine(searchQuery, favoritesOnly) { query, favorites ->
        GridFilter(query = query, favoritesOnly = favorites)
    }

    /** 絞り込み中の位置。詳細から戻ったときや列数変更で使う (Issue #198) */
    private val filteredScroll = MutableStateFlow(restoreFilteredScroll())

    /** プロセス復元時に、絞り込み中に見ていた位置を SavedStateHandle から戻す */
    private fun restoreFilteredScroll(): FilteredScroll? {
        val signature = savedStateHandle.get<String>(KEY_FILTER_SCROLL_SIGNATURE) ?: return null
        return FilteredScroll(
            signature = signature,
            anchorItemId = savedStateHandle.get<String>(KEY_FILTER_SCROLL_ANCHOR),
            firstIndex = savedStateHandle.get<Int>(KEY_FILTER_SCROLL_FIRST) ?: 0,
            lastIndex = savedStateHandle.get<Int>(KEY_FILTER_SCROLL_LAST) ?: 0,
            offsetPx = savedStateHandle.get<Int>(KEY_FILTER_SCROLL_OFFSET) ?: 0
        )
    }

    /**
     * 直近に反映した絞り込み条件の署名 (Issue #198)。
     *
     * 詳細画面から戻ったときも同じ値で再構成されるため、これが変わったときだけ
     * 「絞り込みを変えた」と判断して先頭へ戻す。
     */
    private var appliedFilterSignature = ""

    private val filterContext = combine(
        favoriteOverrides,
        filterFlow,
        filteredScroll
    ) { overrides, filter, filtered ->
        FilterContext(overrides = overrides, filter = filter, filteredScroll = filtered)
    }

    private val scrollRestore = MutableStateFlow(
        ScrollRestore(loaded = false, anchorItemId = null, fallbackIndex = 0, offsetPx = 0)
    )

    /** 詳細画面から戻ったときのスクロール先 */
    private val scrollTarget = MutableStateFlow<ImageGridScrollTarget?>(null)

    /** グリッドを再生成する世代。スクロール先の消費後も値を維持する */
    private val returnRequest = MutableStateFlow(0L)

    /** 縦横それぞれの保存値と、現在適用中の列数をまとめる (Issue #44) */
    private val columnSettings = combine(
        viewSettings.portraitColumnCount,
        viewSettings.landscapeColumnCount,
        viewSettings.columnCount
    ) { portrait, landscape, current ->
        ColumnSettings(portrait = portrait, landscape = landscape, current = current)
    }

    private val uiContext = combine(
        scrollRestore,
        columnSettings,
        scrollTarget,
        returnRequest,
        filterContext
    ) { restore, columns, target, returnId, filterContext ->
        GridUiContext(
            favoriteOverrides = filterContext.overrides,
            restore = restore,
            columns = columns,
            scrollTarget = target,
            returnRequestId = returnId,
            filter = filterContext.filter,
            filteredScroll = filterContext.filteredScroll
        )
    }

    private var latestIndex = 0
    private var latestOffset = 0
    private var visibleFirstIndex = 0
    private var visibleLastIndex = 0
    private var saveJob: Job? = null

    /** 読み込み失敗から実体を確認済みの画像 (Issue #77)。同じ画像で繰り返さない */
    private val loadErrorCheckedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 計測: 最初の画像一覧が届いたか (Issue #112)。2 回目以降は記録しない */
    private var gridImagesTraced = false

    init {
        // 計測: フォルダを開いてから最初の画像一覧が届くまで (Issue #112)
        StartupTrace.mark("grid_open")
        val key = folderKey
        if (key.isNullOrEmpty()) {
            scrollRestore.value = ScrollRestore(true, null, 0, 0)
        } else {
            viewModelScope.launch {
                // 復元が無効なら先頭から表示する (Issue #147)。
                // DB を読まないので、フォルダを開くのも速くなる
                if (!viewSettings.restoreScrollPosition.value) {
                    scrollRestore.value = ScrollRestore(true, null, 0, 0)
                    return@launch
                }
                val saved = runCatching { repository.getScrollPosition(key) }.getOrNull()
                scrollRestore.value = if (saved == null) {
                    ScrollRestore(
                        loaded = true,
                        anchorItemId = null,
                        fallbackIndex = savedStateHandle[KEY_SCROLL] ?: 0,
                        offsetPx = 0
                    )
                } else {
                    ScrollRestore(
                        loaded = true,
                        anchorItemId = saved.anchorItemId,
                        fallbackIndex = saved.anchorIndex,
                        offsetPx = saved.anchorOffsetPx
                    )
                }
            }
        }
        // 復元が無効な間は位置を保存しない。無効→有効に戻したときに
        // 古い位置へ飛ばないよう、切替時に状態をリセットする
        viewModelScope.launch {
            viewSettings.restoreScrollPosition.collect { enabled ->
                if (!enabled) {
                    scrollRestore.value = ScrollRestore(true, null, 0, 0)
                }
            }
        }
    }

    /**
     * このフォルダに実際に適用する並び順 (Issue #143)。
     *
     * フォルダ個別の上書きがあればそれを、無ければ全体の設定を使う。
     */
    private val effectiveSortMode: Flow<ImageSortMode> = run {
        val key = folderKey
        if (key.isNullOrEmpty()) {
            viewSettings.sortMode
        } else {
            combine(viewSettings.sortMode, viewSettings.folderSortOverrides) { global, overrides ->
                overrides[key] ?: global
            }
        }
    }

    val uiState: StateFlow<ImageGridUiState> = combine(
        // 並び順を切り替えると購読先のクエリごと変わる (Issue #130)。
        // flatMapLatest で古い購読を打ち切り、切り替え時に二重に流さない
        effectiveSortMode.flatMapLatest { mode ->
            repository.observeImages(folderKey.orEmpty(), mode)
                .onEach { images ->
                    // 計測: 最初の一覧が届いた時点を記録する (Issue #112)。
                    // 空フォルダは 1 回目の空リストで確定とする
                    if (!gridImagesTraced) {
                        gridImagesTraced = true
                        StartupTrace.mark("grid_images_ready")
                        StartupTrace.span("grid_open", "grid_images_ready")
                    }
                }
        },
        repository.syncStatus,
        repository.observeFavorites(),
        uiContext,
        // スクロール位置の復元は設定で切り替わるため、依存に含める (Issue #147)
        viewSettings.restoreScrollPosition
    ) { images: List<ImageItem>, sync, favorites: List<FavoriteImageEntity>, context: GridUiContext,
        restoreScroll ->
        val favoriteIds = favorites.mapTo(hashSetOf()) { it.itemId }
        context.favoriteOverrides.forEach { (itemId, favorite) ->
            if (favorite) favoriteIds.add(itemId) else favoriteIds.remove(itemId)
        }
        val visibleImages = if (context.isFiltered) {
            images.filter { image ->
                val matchesQuery = context.filter.query.isBlank() ||
                    image.displayName.contains(context.filter.query, ignoreCase = true)
                val matchesFavorite =
                    !context.filter.favoritesOnly || image.id in favoriteIds
                matchesQuery && matchesFavorite
            }
        } else {
            images
        }
        ImageGridUiState(
            folderKey = folderKey,
            folderName = images.firstOrNull()?.folderName
                ?: folderKey?.let { FolderNames.fromFolderKey(it) } ?: "",
            images = visibleImages,
            allImages = images,
            favoriteIds = favoriteIds,
            searchQuery = context.filter.query,
            favoritesOnly = context.filter.favoritesOnly,
            sortMode = viewSettings.sortModeFor(folderKey),
            globalSortMode = viewSettings.sortMode.value,
            hasFolderSortOverride = !folderKey.isNullOrEmpty() &&
                viewSettings.folderSortOverrides.value.containsKey(folderKey),
            restoreScrollPosition = restoreScroll,
            // 絞り込み中も、その条件で最後に見ていた位置へ戻す (Issue #198)。
            // 詳細から戻った再構成や列数変更では、ここで決めた位置が使われる
            initialIndex = if (context.isFiltered) {
                context.currentFilteredScroll?.let { filtered ->
                    ScrollPositionResolver.resolve(
                        images = visibleImages,
                        anchorItemId = filtered.anchorItemId,
                        fallbackIndex = filtered.firstIndex
                    )
                } ?: 0
            } else {
                ScrollPositionResolver.resolve(
                    images = images,
                    anchorItemId = context.restore.anchorItemId,
                    fallbackIndex = context.restore.fallbackIndex
                )
            },
            initialOffset = if (context.isFiltered) {
                context.currentFilteredScroll?.offsetPx ?: 0
            } else {
                context.restore.offsetPx
            },
            isScrollRestored = context.restore.loaded,
            columnCount = context.columns.current,
            portraitColumnCount = context.columns.portrait,
            landscapeColumnCount = context.columns.landscape,
            scrollTarget = context.scrollTarget,
            returnRequestId = context.returnRequestId,
            isSyncing = sync.isRunning
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ImageGridUiState()
    )

    /** ファイル名検索の入力を更新する */
    fun onSearchQueryChange(query: String) {
        searchQuery.value = query
        savedStateHandle[KEY_SEARCH_QUERY] = query
    }

    /** 検索を解除して全件表示に戻す */
    fun clearSearch() {
        searchQuery.value = ""
        savedStateHandle[KEY_SEARCH_QUERY] = ""
    }

    /** お気に入りのみ表示を切り替える */
    fun toggleFavoritesOnly() {
        val next = !favoritesOnly.value
        favoritesOnly.value = next
        savedStateHandle[KEY_FAVORITES_ONLY] = next
    }

    /**
     * 画像一覧の並び順を変更して永続化する (Issue #130)。
     *
     * 並び順が変わると画像の位置が変わるため、スクロール位置は先頭に戻す。
     * 元の位置を保つと、別の画像を指したまま復元されてしまう。
     */
    fun setSortMode(mode: ImageSortMode) {
        if (viewSettings.sortMode.value == mode) return
        viewSettings.setSortMode(mode)
        // 並び順ごとに保存された位置が別物になるため、復帰位置をリセットする
        scrollRestore.value = ScrollRestore(
            loaded = true,
            anchorItemId = null,
            fallbackIndex = 0,
            offsetPx = 0
        )
        returnRequest.value += 1
    }

    /**
     * このフォルダだけの並び順を変更する (Issue #143)。
     *
     * @param mode null を渡すと個別設定を解除し、全体の設定に従うようになる
     */
    fun setFolderSortMode(mode: ImageSortMode?) {
        val key = folderKey?.takeIf { it.isNotEmpty() } ?: return
        // 上書きが無い状態で null を渡されたら何もしない
        val current = viewSettings.folderSortOverrides.value[key]
        if (current == mode) return
        viewSettings.setFolderSortMode(key, mode)
        // 並び順が変わると画像の位置も変わるため、復帰位置をリセットする
        scrollRestore.value = ScrollRestore(
            loaded = true,
            anchorItemId = null,
            fallbackIndex = 0,
            offsetPx = 0
        )
        returnRequest.value += 1
    }

    /**
     * 表示中の範囲を受け取る。詳細から戻った画像が既に画面内なら位置を動かさないために使う。
     */
    fun onVisibleRangeChanged(firstIndex: Int, lastIndex: Int, offsetPx: Int) {
        visibleFirstIndex = firstIndex
        visibleLastIndex = lastIndex
        val state = uiState.value
        if (state.isFiltered) {
            // 絞り込み中も位置を控えておく (Issue #198)。
            // 通常一覧の保存位置を上書きしないよう、DB へは書かず SavedStateHandle に保存する
            val scroll = FilteredScroll(
                signature = currentFilterSignature(),
                anchorItemId = state.images.getOrNull(firstIndex)?.id,
                firstIndex = firstIndex,
                lastIndex = lastIndex,
                offsetPx = offsetPx
            )
            filteredScroll.value = scroll
            savedStateHandle[KEY_FILTER_SCROLL_SIGNATURE] = scroll.signature
            savedStateHandle[KEY_FILTER_SCROLL_ANCHOR] = scroll.anchorItemId
            savedStateHandle[KEY_FILTER_SCROLL_FIRST] = scroll.firstIndex
            savedStateHandle[KEY_FILTER_SCROLL_LAST] = scroll.lastIndex
            savedStateHandle[KEY_FILTER_SCROLL_OFFSET] = scroll.offsetPx
            return
        }
        onScrollPositionChanged(firstIndex, offsetPx)
    }

    /** 今の絞り込み条件の署名 */
    private fun currentFilterSignature(): String = "${searchQuery.value}|${favoritesOnly.value}"

    /**
     * 絞り込み条件が実際に変わったかを返す (Issue #198)。
     *
     * 詳細画面から戻ったときも一覧は作り直されるが、条件が同じなら先頭へ戻さない。
     * 条件が変わったときだけ true を返す。
     */
    fun consumeFilterChange(): Boolean {
        val signature = currentFilterSignature()
        if (signature == appliedFilterSignature) return false
        appliedFilterSignature = signature
        return true
    }

    /**
     * サムネイルの読み込みに失敗した画像を受ける (Issue #77)。
     *
     * OPPO/ColorOS では削除済み画像の行が MediaStore に残るため、実体を確認して
     * 開けなければ一覧から外す。フォルダ全体ではなく、失敗した画像だけを対象にする。
     * 同じ画像で何度も確認しないよう記録する。
     */
    fun onImageLoadError(image: ImageItem) {
        if (!loadErrorCheckedIds.add(image.id)) return
        viewModelScope.launch {
            val removed = runCatching {
                repository.verifyImageReadable(image)
            }.getOrDefault(false)
            if (!removed) {
                // 読めた場合は次回また失敗したときに再確認できるようにする
                loadErrorCheckedIds.remove(image.id)
            }
        }
    }

    /** スクロール中の位置を軽量に受け取り、500ms の debounce 後に永続化する */
    fun onScrollPositionChanged(index: Int, offsetPx: Int) {
        latestIndex = index
        latestOffset = offsetPx
        savedStateHandle[KEY_SCROLL] = index
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            persistScrollPosition()
        }
    }

    /** 画面離脱時に最後の位置を即座に保存する */
    fun flushScrollPosition() {
        saveJob?.cancel()
        if (folderKey.isNullOrEmpty()) return
        viewModelScope.launch {
            persistScrollPosition()
        }
    }

    private suspend fun persistScrollPosition() {
        val key = folderKey ?: return
        // 復元が無効なら位置を記録しない (Issue #147)。
        // 記録しても使わないうえ、後で有効に戻したときに古い位置へ飛ぶのを防ぐ
        if (!viewSettings.restoreScrollPosition.value) return
        val state = uiState.value
        if (state.isFiltered) return
        val images = state.allImages
        if (images.isEmpty()) return
        val index = latestIndex.coerceIn(0, images.lastIndex)
        repository.saveScrollPosition(
            folderKey = key,
            anchorItemId = images.getOrNull(index)?.id,
            anchorIndex = index,
            anchorOffsetPx = latestOffset
        )
    }

    /** スクロール位置の復元を切り替える (Issue #147) */
    fun setRestoreScrollPosition(enabled: Boolean) {
        viewSettings.setRestoreScrollPosition(enabled)
    }

    /** 列数を変更して永続化する。縦横それぞれの保存値へ書き込む (Issue #44) */
    fun setColumnCount(count: Int) {
        viewSettings.setColumnCount(count)
    }

    /**
     * ピンチを始めた向きを指定して列数を保存する。
     *
     * 指を離す前に画面が回転しても、操作を始めた向きの保存値を汚さないために使う。
     */
    fun setColumnCount(count: Int, isLandscape: Boolean) {
        viewSettings.setColumnCount(count, isLandscape)
    }

    /**
     * 画面の向きを通知する。保存値は変えず、その向きで最後に設定した列数を適用する。
     */
    fun onOrientationChanged(isLandscape: Boolean) {
        viewSettings.setLandscape(isLandscape)
    }

    /**
     * 詳細画面から戻った際の最後の閲覧画像を受け取る。
     * 画像 ID が見つからない場合は [fallbackIndex] を近傍位置として使う。
     */
    fun onReturnedFromViewer(itemId: String?, fallbackIndex: Int) {
        val state = uiState.value
        if (state.isFiltered) {
            onReturnedFromFilteredViewer(state, itemId, fallbackIndex)
            return
        }
        val images = state.allImages
        if (images.isNotEmpty()) {
            val targetIndex = ScrollPositionResolver.resolve(
                images = images,
                anchorItemId = itemId,
                fallbackIndex = fallbackIndex.coerceAtLeast(0)
            )
            // 最後に見ていた画像がすでに画面内なら、元のグリッド位置を維持する
            if (targetIndex in visibleFirstIndex..visibleLastIndex) return
        }

        val next = returnRequest.value + 1
        returnRequest.value = next
        scrollTarget.value = ImageGridScrollTarget(
            itemId = itemId,
            fallbackIndex = fallbackIndex.coerceAtLeast(0),
            requestId = next
        )
    }

    /**
     * 絞り込み中に画像を見て戻ってきたときの位置決め (Issue #198)。
     *
     * 見ていた画像が今の表示範囲内なら、元のスクロール位置をそのまま使う。
     * 範囲外まで移動していた場合だけ、その画像が先頭に来るよう位置を決め直す。
     */
    private fun onReturnedFromFilteredViewer(
        state: ImageGridUiState,
        itemId: String?,
        fallbackIndex: Int
    ) {
        val images = state.images
        if (images.isEmpty()) return
        // 一覧に無い画像 (解除されたお気に入りなど) では位置を動かさない
        val index = itemId?.let { id -> images.indexOfFirst { it.id == id } } ?: return
        if (index < 0) return
        val visible = filteredScroll.value
            ?.takeIf { it.signature == currentFilterSignature() }
        if (visible != null && index in visible.firstIndex..visible.lastIndex) return

        val next = returnRequest.value + 1
        returnRequest.value = next
        scrollTarget.value = ImageGridScrollTarget(
            itemId = itemId,
            fallbackIndex = fallbackIndex.coerceAtLeast(0),
            requestId = next
        )
    }

    /** スクロール先を適用済みにする。新しい要求が来ていれば消さない */
    fun consumeScrollTarget(requestId: Long) {
        scrollTarget.update { current ->
            if (current?.requestId == requestId) null else current
        }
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
                    favoriteOverrides.update { current ->
                        if (current[itemId] == next) current - itemId else current
                    }
                }
            }
        }
    }

    /** 読み直し中か (Issue #196)。引っ張って更新のインジケータに使う */
    val isRefreshing: StateFlow<Boolean> = refreshing.asStateFlow()

    /** 読み直し結果の文言 (Issue #196) */
    val refreshNotice: StateFlow<UserMessage?> = refreshMessage.asStateFlow()

    /**
     * フォルダ単体を読み直す (Issue #196)。
     *
     * 連続で引っ張られても走査が重ならないよう、実行中は何もしない。
     */
    fun refreshFolder(canDelete: Boolean) {
        if (refreshing.value) return
        val key = folderKey ?: return
        refreshing.value = true
        viewModelScope.launch {
            try {
                refreshMessage.value = repository.refreshFolder(key, canDelete).toNotice()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Exception) {
                refreshMessage.value = UserMessage.Text(R.string.grid_refresh_failed)
            } finally {
                refreshing.value = false
            }
        }
    }

    /** 読み直し結果の文言を表示し終えたら消す */
    fun clearRefreshNotice() {
        refreshMessage.value = null
    }

    /** 読み直し結果を利用者向けの文言に直す */
    private fun FolderRefreshResult.toNotice(): UserMessage = when {
        failure == FolderRefreshFailure.VOLUME_UNAVAILABLE ->
            UserMessage.Text(R.string.grid_refresh_unavailable)

        failure != null -> UserMessage.Text(R.string.grid_refresh_failed)

        // 外さなかった画像が残っていることは一言伝える
        skippedRemoval != null -> UserMessage.Text(R.string.grid_refresh_partial)

        hasChanges -> UserMessage.Text(
            R.string.grid_refresh_done,
            addedCount,
            updatedCount,
            removedCount
        )

        else -> UserMessage.Text(R.string.grid_refresh_no_changes)
    }

    private companion object {
        const val KEY_FOLDER = "folderKey"
        const val KEY_SCROLL = "gridScrollIndex"
        const val KEY_SEARCH_QUERY = "gridSearchQuery"
        const val KEY_FAVORITES_ONLY = "gridFavoritesOnly"
        const val KEY_FILTER_SCROLL_SIGNATURE = "gridFilterScrollSignature"
        const val KEY_FILTER_SCROLL_ANCHOR = "gridFilterScrollAnchor"
        const val KEY_FILTER_SCROLL_FIRST = "gridFilterScrollFirst"
        const val KEY_FILTER_SCROLL_LAST = "gridFilterScrollLast"
        const val KEY_FILTER_SCROLL_OFFSET = "gridFilterScrollOffset"
        const val SAVE_DEBOUNCE_MS = 500L
    }
}
