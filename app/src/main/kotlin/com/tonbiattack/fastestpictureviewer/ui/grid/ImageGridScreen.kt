package com.tonbiattack.fastestpictureviewer.ui.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.image.toImageRequest
import com.tonbiattack.fastestpictureviewer.core.permission.MediaAccessLevel
import com.tonbiattack.fastestpictureviewer.core.ui.resolve
import com.tonbiattack.fastestpictureviewer.core.util.ImageSortMode
import com.tonbiattack.fastestpictureviewer.perf.StartupTrace
import com.tonbiattack.fastestpictureviewer.ui.components.ActiveFavoritesFilterBar
import com.tonbiattack.fastestpictureviewer.ui.components.CompactSearchBar
import com.tonbiattack.fastestpictureviewer.ui.components.FastScroller
import com.tonbiattack.fastestpictureviewer.ui.components.ScrollToTopButton
import kotlinx.coroutines.flow.distinctUntilChanged
import android.content.res.Configuration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource

/**
 * フォルダ内の画像をグリッド表示する画面。
 * 大量画像に耐えるよう LazyVerticalGrid で遅延描画し、表示中セルのコールバックで
 * スクロール基準位置を SavedStateHandle に書き込む (Issue #4)。
 *
 * 列数はフォルダ一覧とは独立して 1〜8 列から選択できる (Issue #34 / Issue #163)。
 * 詳細画面から戻った際は最後に見ていた画像 ID を基準に位置を復元する (Issue #35)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageGridScreen(
    viewModel: ImageGridViewModel,
    accessLevel: MediaAccessLevel,
    onBack: () -> Unit,
    onOpenViewer: (folderKey: String, index: Int, itemId: String, favoritesOnly: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val refreshNotice by viewModel.refreshNotice.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val containerSize = LocalWindowInfo.current.containerSize
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    // ピンチ開始時に最新の向きを読むための状態。回転後も古い向きを掴まない
    val currentIsLandscape by rememberUpdatedState(isLandscape)
    var showFullFolderName by remember { mutableStateOf(false) }
    var showDisplaySettings by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var searchActive by rememberSaveable { mutableStateOf(state.isSearching) }
    // 検索バーを開いた回数。増えたときだけフォーカスとキーボードを出す (Issue #100)
    var searchFocusRequest by remember { mutableIntStateOf(0) }
    val scrollAnchor = remember { GridScrollAnchor() }
    // ピンチ操作中の一時的な列数。null なら保存済みの列数を使う (Issue #45)
    var pinchColumns by remember { mutableStateOf<Int?>(null) }

    // 画面の向きに応じて、その向きで保存した列数を適用する (Issue #44)
    LaunchedEffect(isLandscape) {
        viewModel.onOrientationChanged(isLandscape)
    }

    // グリッドが最初に描画された時点を記録する (Issue #112)。
    // フォルダを開いてから画像が並ぶまでの体感時間を測るために使う
    LaunchedEffect(Unit) {
        withFrameNanos { }
        StartupTrace.mark("grid_first_frame")
        StartupTrace.span("grid_open", "grid_first_frame")
    }

    // 読み直しの結果はスナックバーで一度だけ伝える (Issue #196)
    LaunchedEffect(refreshNotice) {
        val notice = refreshNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice.resolve(context))
        viewModel.clearRefreshNotice()
    }

    if (showFullFolderName) {
        AlertDialog(
            onDismissRequest = { showFullFolderName = false },
            title = { Text(stringResource(R.string.grid_folder_name)) },
            text = { Text(state.folderName) },
            confirmButton = {
                TextButton(onClick = { showFullFolderName = false }) { Text(stringResource(R.string.common_close)) }
            }
        )
    }

    if (showDisplaySettings) {
        ImageGridDisplaySettingsDialog(
            columnCount = state.columnCount,
            portraitColumnCount = state.portraitColumnCount,
            landscapeColumnCount = state.landscapeColumnCount,
            isLandscape = isLandscape,
            folderSortMode = state.sortMode,
            globalSortMode = state.globalSortMode,
            hasFolderSortOverride = state.hasFolderSortOverride,
            restoreScrollPosition = state.restoreScrollPosition,
            onRestoreScrollPositionChange = viewModel::setRestoreScrollPosition,
            onColumnCountChange = viewModel::setColumnCount,
            onSortModeChange = viewModel::setSortMode,
            onFolderSortModeChange = viewModel::setFolderSortMode,
            onDismiss = { showDisplaySettings = false }
        )
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        // 長いフォルダ名でもヘッダーの高さが増えないよう1行固定にする
                        Text(
                            text = state.folderName.ifBlank { stringResource(R.string.common_loading) },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(
                                enabled = state.folderName.isNotBlank()
                            ) { showFullFolderName = true }
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                if (searchActive || state.isSearching) {
                                    searchActive = false
                                    viewModel.clearSearch()
                                } else {
                                    searchActive = true
                                    searchFocusRequest++
                                }
                            }
                        ) {
                            // 検索中は閉じるアイコンにして、同じ位置で解除できることを示す (Issue #100)
                            if (searchActive || state.isSearching) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_search_close))
                            } else {
                                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.common_search_images))
                            }
                        }
                        IconButton(onClick = viewModel::toggleFavoritesOnly) {
                            Icon(
                                Icons.Filled.Star,
                                contentDescription = stringResource(R.string.common_favorites_only),
                                tint = if (state.favoritesOnly) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        if (state.isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(20.dp),
                                strokeWidth = 2.dp
                            )
                        }
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.common_menu))
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.common_display_settings)) },
                                    onClick = {
                                        menuExpanded = false
                                        showDisplaySettings = true
                                    }
                                )
                            }
                        }
                    }
                )
                if (searchActive || state.isSearching) {
                    // 1 行のコンパクトな検索バー。一覧の表示領域を削らない (Issue #100)
                    CompactSearchBar(
                        query = state.searchQuery,
                        onQueryChange = viewModel::onSearchQueryChange,
                        onClear = viewModel::clearSearch,
                        placeholder = stringResource(R.string.common_search_filename),
                        focusRequestKey = searchFocusRequest,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
                // お気に入りのみ表示中は、解除できることをはっきり示す。
                // ヘッダーの星は小さく、絞り込み中だと気づかずに戻れないことがあった
                if (state.favoritesOnly) {
                    ActiveFavoritesFilterBar(
                        count = state.images.size,
                        onClear = viewModel::toggleFavoritesOnly
                    )
                }
            }
        }
    ) { padding ->
        // 一覧を一番上まで戻し、さらに下へ引っ張るとこのフォルダだけを読み直す (Issue #196)。
        // 全件同期と違い、そのフォルダの MediaStore だけを問い合わせるので短時間で終わる
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                viewModel.refreshFolder(canDelete = accessLevel == MediaAccessLevel.Full)
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.allImages.isEmpty() && state.isSyncing -> {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(40.dp)
                    )
                }
                state.allImages.isEmpty() -> {
                    EmptyGridMessage(
                        text = stringResource(R.string.common_no_images),
                        modifier = Modifier.fillMaxSize()
                    )
                }
                !state.isScrollRestored -> {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(40.dp)
                    )
                }
                state.images.isEmpty() -> {
                    EmptyGridMessage(
                        text = if (state.isFiltered) {
                            stringResource(R.string.grid_no_search_results)
                        } else {
                            stringResource(R.string.common_no_images)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                else -> {
                    // 絞り込み中も、見ていた画像が範囲外ならその画像まで戻す (Issue #198)
                    val target = state.scrollTarget
                    // 列数変更時は、変更前に見えていた画像をアンカーにして再生成する
                    val anchorIndex = if (state.isFiltered) {
                        null
                    } else {
                        scrollAnchor.itemId
                            ?.let { id -> state.images.indexOfFirst { it.id == id } }
                            ?.takeIf { it >= 0 }
                    }
                    val initialIndex = if (state.isFiltered) {
                        target?.let {
                            ScrollPositionResolver.resolve(
                                images = state.images,
                                anchorItemId = it.itemId,
                                fallbackIndex = it.fallbackIndex
                            )
                        } ?: state.initialIndex
                    } else {
                        target?.let {
                            ScrollPositionResolver.resolve(
                                images = state.images,
                                anchorItemId = it.itemId,
                                fallbackIndex = it.fallbackIndex
                            )
                        } ?: anchorIndex ?: state.initialIndex
                    }
                    val initialOffset = when {
                        target != null -> 0
                        state.isFiltered -> state.initialOffset
                        else -> scrollAnchor.offsetPx
                    }
                    // ピンチ中は一時的な列数を使い、離したら保存値へ戻る (Issue #45)
                    val effectiveColumns = pinchColumns ?: state.columnCount
                    // ピンチ中に列数が細かく変わってもデコードサイズを作り直さないよう、
                    // サムネイルのデコードサイズは保存済みの列数を基準にする (メモリ・IO 保護)
                    val cellSizePx = (containerSize.width / state.columnCount).takeIf { it > 0 }
                    val starMetrics = remember(effectiveColumns) {
                        ImageGridStarMetrics.forColumns(effectiveColumns)
                    }

                    // 列数変更・詳細からの復帰時は、保存位置ジャンプのちらつきを避けるため
                    // グリッドState自体を復元先インデックスで作り直す。
                    // ピンチ中の一時列数は key に含めない (ジェスチャー中に State を作り直さない)。
                    // LazyGrid はアイテムキーを基準に列数変更後も先頭の画像を維持する。
                    key(state.columnCount, state.returnRequestId, state.isFiltered) {
                        val gridState = rememberLazyGridState(
                            initialFirstVisibleItemIndex = initialIndex,
                            initialFirstVisibleItemScrollOffset = initialOffset
                        )
                        LaunchedEffect(gridState) {
                            snapshotFlow {
                                gridState.firstVisibleItemIndex to
                                    gridState.firstVisibleItemScrollOffset
                            }
                                .distinctUntilChanged()
                                .collect { (first, offset) ->
                                    val last = gridState.layoutInfo.visibleItemsInfo
                                        .lastOrNull()?.index ?: first
                                    if (!state.isFiltered) {
                                        scrollAnchor.itemId =
                                            state.images.getOrNull(first)?.id
                                        scrollAnchor.offsetPx = offset
                                    }
                                    // 絞り込み中は ViewModel 側がメモリに控える (Issue #198)
                                    viewModel.onVisibleRangeChanged(first, last, offset)
                                }
                        }
                        // 検索・お気に入り絞り込みを変えたときだけ、結果の先頭から表示する。
                        // 詳細画面から戻ったときは同じ条件なので、位置を動かさない (Issue #198)
                        LaunchedEffect(state.searchQuery, state.favoritesOnly) {
                            // 条件が変わったかを必ず確認し、変わったときだけ先頭へ戻す
                            val changed = viewModel.consumeFilterChange()
                            if (changed && state.isFiltered) {
                                gridState.scrollToItem(state.initialIndex)
                            }
                        }
                        LaunchedEffect(state.scrollTarget) {
                            state.scrollTarget?.let {
                                viewModel.consumeScrollTarget(it.requestId)
                            }
                        }
                        DisposableEffect(gridState) {
                            onDispose { viewModel.flushScrollPosition() }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                // 2本指のピンチで列数を変える (Issue #45 / Issue #163)。
                                // グリッドの外側で検出し、列数の変化で再構成されても途切れないようにする。
                                // ピンチ中はプレビューだけを更新し、指を離した時点で保存する
                                .pinchToColumns(
                                    baseColumns = state.columnCount,
                                    onPreviewChange = { columns -> pinchColumns = columns },
                                    onCommit = { columns, startedLandscape ->
                                        viewModel.setColumnCount(columns, startedLandscape)
                                    },
                                    isLandscapeAtStart = { currentIsLandscape }
                                )
                        ) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(effectiveColumns),
                                state = gridState,
                                // 右端の FastScroller と重ならないよう終端に余白を確保する
                                contentPadding = PaddingValues(end = 20.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                itemsIndexed(
                                    state.images,
                                    key = { _, item -> item.id },
                                    contentType = { _, _ -> "imageCell" }
                                ) { index, image ->
                                    // 更新日時とサイズをキャッシュキーに含め、上書きされた画像を再読込する。
                                    // 列数に応じたサイズでデコードし、大量画像でもメモリ使用量を抑える。
                                    val request = remember(
                                        image.id,
                                        image.dateModifiedSec,
                                        image.size,
                                        cellSizePx
                                    ) {
                                        if (cellSizePx != null) {
                                            image.toImageRequest(context, cellSizePx, cellSizePx)
                                        } else {
                                            image.toImageRequest(context)
                                        }
                                    }
                                    val isFavorite = image.id in state.favoriteIds
                                    Box(
                                        modifier = Modifier
                                            .aspectRatio(1f)
                                            .padding(1.dp)
                                    ) {
                                        AsyncImage(
                                            model = request,
                                            contentDescription = image.displayName,
                                            contentScale = ContentScale.Crop,
                                            error = painterResource(R.drawable.ic_broken_image),
                                            // 読めない画像を通知し、フォルダごと非表示にできるようにする (Issue #77)
                                            onError = { viewModel.onImageLoadError(image) },
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(2.dp))
                                                // 絞り込み中は位置が一覧と一致しないため、
                                                // 画像 ID と絞り込み状態もビューアへ渡す (Issue #157)
                                                .clickable {
                                                    onOpenViewer(
                                                        state.folderKey ?: "",
                                                        index,
                                                        image.id,
                                                        state.favoritesOnly
                                                    )
                                                }
                                        )
                                        // 右上の星でお気に入りを直接切り替える。
                                        // 6列などセルが小さい場合は星を縮小して画像を隠しすぎないようにする。
                                        IconButton(
                                            onClick = {
                                                viewModel.toggleFavorite(image.id, isFavorite)
                                            },
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(starMetrics.buttonSize)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(starMetrics.circleSize)
                                                    .background(
                                                        Color.Black.copy(alpha = 0.35f),
                                                        CircleShape
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (isFavorite) {
                                                    Icon(
                                                        Icons.Filled.Star,
                                                        contentDescription = stringResource(R.string.common_favorite_remove),
                                                        tint = Color(0xFFFFC107),
                                                        modifier = Modifier.size(starMetrics.iconSize)
                                                    )
                                                } else {
                                                    Icon(
                                                        painterResource(R.drawable.ic_star_outline),
                                                        contentDescription = stringResource(R.string.common_favorite_add),
                                                        tint = Color.White.copy(alpha = 0.85f),
                                                        modifier = Modifier.size(starMetrics.iconSize)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            FastScroller(
                                state = gridState,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                            )
                            // ワンタップで先頭へ戻る (Issue #200)。
                            // FastScroller (右端 28dp) と重ならないよう右に余白を取る
                            ScrollToTopButton(
                                state = gridState,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 36.dp, bottom = 16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageGridDisplaySettingsDialog(
    columnCount: Int,
    portraitColumnCount: Int,
    landscapeColumnCount: Int,
    isLandscape: Boolean,
    /** このフォルダに適用中の並び順 (Issue #143) */
    folderSortMode: ImageSortMode,
    /** 全体の並び順 */
    globalSortMode: ImageSortMode,
    /** このフォルダだけ並び順を変えているか */
    hasFolderSortOverride: Boolean,
    /** フォルダを開いたときに前回の位置へ戻すか (Issue #147) */
    restoreScrollPosition: Boolean,
    onColumnCountChange: (Int) -> Unit,
    onSortModeChange: (ImageSortMode) -> Unit,
    /** null でこのフォルダの個別設定を解除する */
    onFolderSortModeChange: (ImageSortMode?) -> Unit,
    onRestoreScrollPositionChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.common_display_settings)) },
        text = {
            // 小さい画面でも設定項目が切れないよう縦スクロール可能にする
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                // スクロール位置の復元 (Issue #147)。
                // ダイアログの下端に置くと画面から見切れて気づけないため、先頭に出す
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = restoreScrollPosition,
                            role = Role.Switch,
                            onValueChange = onRestoreScrollPositionChange
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.grid_resume_title),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            if (restoreScrollPosition) {
                                stringResource(R.string.grid_resume_on)
                            } else {
                                stringResource(R.string.grid_resume_off)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = restoreScrollPosition,
                        // 行側で切り替えるため、スイッチ自身は表示専用にする
                        onCheckedChange = null
                    )
                }
                Spacer(Modifier.height(16.dp))

                // このフォルダだけの並び順 (Issue #143)。
                // 特定のフォルダだけ更新日時順にしたい、という使い方のために先に出す
                Text(stringResource(R.string.grid_folder_sort_title), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !hasFolderSortOverride,
                        onClick = { onFolderSortModeChange(null) },
                        label = { Text(stringResource(R.string.grid_sort_follow_global)) }
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImageSortMode.ALL.forEach { mode ->
                        FilterChip(
                            selected = hasFolderSortOverride && folderSortMode == mode,
                            onClick = { onFolderSortModeChange(mode) },
                            label = { Text(stringResource(mode.labelRes)) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (hasFolderSortOverride) {
                        stringResource(
                            R.string.grid_folder_sort_override_note,
                            stringResource(folderSortMode.labelRes)
                        )
                    } else {
                        stringResource(
                            R.string.grid_folder_sort_global_note,
                            stringResource(globalSortMode.labelRes)
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))

                // 全体の並び順 (Issue #130)
                Text(stringResource(R.string.grid_global_sort_title), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ImageSortMode.ALL.forEach { mode ->
                        FilterChip(
                            selected = globalSortMode == mode,
                            onClick = { onSortModeChange(mode) },
                            label = { Text(stringResource(mode.labelRes)) }
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when (globalSortMode) {
                        ImageSortMode.NAME -> stringResource(R.string.grid_sort_desc_name)
                        ImageSortMode.DATE_NEWEST -> stringResource(R.string.grid_sort_desc_newest)
                        ImageSortMode.DATE_OLDEST -> stringResource(R.string.grid_sort_desc_oldest)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(16.dp))

                Text(
                    text = if (isLandscape) stringResource(R.string.grid_columns_landscape) else stringResource(R.string.grid_columns_portrait),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (count in 1..4) {
                        ColumnCountChip(
                            count = count,
                            selected = columnCount == count,
                            onClick = { onColumnCountChange(count) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (count in 5..8) {
                        ColumnCountChip(
                            count = count,
                            selected = columnCount == count,
                            onClick = { onColumnCountChange(count) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.grid_columns_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.grid_columns_current, portraitColumnCount, landscapeColumnCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.grid_pinch_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    )
}

@Composable
private fun ColumnCountChip(
    count: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(pluralStringResource(R.plurals.grid_column_count, count, count)) }
    )
}

/** 列数変更時に現在位置を引き継ぐための、Composition を再描画しないアンカー */
private class GridScrollAnchor(
    var itemId: String? = null,
    var offsetPx: Int = 0
)

/** 列数に応じたお気に入り星のサイズ。小さいセルでは画像を隠しすぎないよう縮小する */
private data class ImageGridStarMetrics(
    val buttonSize: Dp,
    val circleSize: Dp,
    val iconSize: Dp
) {
    companion object {
        fun forColumns(columns: Int): ImageGridStarMetrics = when {
            columns >= 6 -> ImageGridStarMetrics(34.dp, 20.dp, 13.dp)
            columns == 5 -> ImageGridStarMetrics(38.dp, 22.dp, 15.dp)
            columns == 4 -> ImageGridStarMetrics(42.dp, 24.dp, 16.dp)
            else -> ImageGridStarMetrics(48.dp, 26.dp, 17.dp)
        }
    }
}

/**
 * 画像が無いときの案内。
 *
 * 空の一覧でも引っ張って更新できるよう、縦スクロール可能な領域に置く (Issue #200)。
 */
@Composable
private fun EmptyGridMessage(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            textAlign = TextAlign.Center
        )
    }
}
