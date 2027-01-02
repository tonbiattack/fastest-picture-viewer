package com.tonbiattack.fastestpictureviewer.ui.folder

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.tonbiattack.fastestpictureviewer.core.media.ImageTrash
import com.tonbiattack.fastestpictureviewer.core.ui.resolve

import kotlin.math.roundToInt

import kotlin.math.abs

import kotlinx.coroutines.launch

import androidx.compose.ui.unit.IntOffset

import androidx.compose.ui.platform.LocalDensity

import androidx.compose.foundation.layout.offset

import androidx.compose.runtime.rememberCoroutineScope

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures

import androidx.compose.animation.core.tween

import androidx.compose.animation.core.spring

import androidx.compose.animation.core.Animatable

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.ui.common.folderNameLabel
import com.tonbiattack.fastestpictureviewer.core.image.folderThumbnailRequest
import com.tonbiattack.fastestpictureviewer.core.util.FolderSortMode
import com.tonbiattack.fastestpictureviewer.core.permission.MediaAccessLevel
import com.tonbiattack.fastestpictureviewer.data.TagWithCount
import com.tonbiattack.fastestpictureviewer.perf.StartupTrace
import com.tonbiattack.fastestpictureviewer.ui.components.ActiveFavoritesFilterBar
import com.tonbiattack.fastestpictureviewer.ui.components.CompactSearchBar
import com.tonbiattack.fastestpictureviewer.ui.components.FastScroller
import com.tonbiattack.fastestpictureviewer.ui.components.ScrollToTopButton
import com.tonbiattack.fastestpictureviewer.ui.grid.pinchToColumns
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.tonbiattack.fastestpictureviewer.core.ui.text

/** フォルダ一覧の複数選択を何のために使うか */
private enum class FolderSelectionPurpose {
    /** 検索結果へのタグ一括付与 (Issue #46) */
    TAGS,

    /** 選択した複数フォルダの画像をゴミ箱へ移す (Issue #213) */
    TRASH
}

/**
 * フォルダ一覧画面。
 *
 * 設計原則: キャッシュ済み一覧を即座に表示し、同期は背景で行う。
 * 同期中も表示中のリストは一切クリアしない。
 * 検索・お気に入り・除外はキャッシュ済みデータに対して適用する。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderListScreen(
    viewModel: FolderListViewModel,
    accessLevel: MediaAccessLevel,
    onRequestPermission: () -> Unit,
    onManualRefresh: () -> Unit,
    onClearImageCache: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenExcludedFolders: () -> Unit,
    onOpenBackup: () -> Unit,
    /** アプリ内ヘルプを開く (Issue #127) */
    onOpenHelp: () -> Unit = {},
    onExcludeFolder: (FolderUiModel) -> Unit,
    onOpenFolder: (FolderUiModel) -> Unit,
    onOpenResume: (FolderUiModel, String, Int) -> Unit,
    /** 一覧の初回フレームが描画されたことを通知する (Issue #98: 同期の開始に使う) */
    onFirstFrameDrawn: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    // 一覧の初回描画が終わった時点を記録する (Issue #99)。
    // 「操作可能になった」の定義は、初回フレームが画面に出た時点とする。
    // あわせて、起動直後の重い同期をこの時点まで遅らせる (Issue #98)。
    // 同期は MediaStore の全件走査でディスクを占有し、一覧の初回クエリを待たせるため
    LaunchedEffect(state.isLoadingFirstFrame) {
        if (!state.isLoadingFirstFrame) {
            StartupTrace.mark("folder_list_drawn")
            StartupTrace.span("app_oncreate_start", "folder_list_drawn")
            onFirstFrameDrawn()
        }
    }

    // アプリ復帰 (バックグラウンド→前面) の計測 (Issue #99)。
    // 復帰はプロセスが生きているため、起動の mark は打たれない。
    // ON_RESUME の時点を基準に、その後の描画までの時間を測る
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeCount by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    StartupTrace.mark("resume_start")
                    resumeCount++
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 復帰後の再コンポーズで 1 度だけ記録する
    LaunchedEffect(resumeCount) {
        if (resumeCount > 0 && !state.isLoadingFirstFrame) {
            StartupTrace.mark("folder_list_resumed")
            StartupTrace.span("resume_start", "folder_list_resumed")
        }
    }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showDisplaySettings by remember { mutableStateOf(false) }
    var showTagFilter by remember { mutableStateOf(false) }
    var showTagManagement by remember { mutableStateOf(false) }
    var tagEditorFolder by remember { mutableStateOf<FolderUiModel?>(null) }
    var tagEditorSelected by remember { mutableStateOf(emptySet<Long>()) }
    var bulkAssignTargets by remember { mutableStateOf<List<String>?>(null) }
    var topMenuExpanded by remember { mutableStateOf(false) }
    var searchActive by rememberSaveable { mutableStateOf(state.isSearching) }
    // 検索バーを開いた回数。増えたときだけフォーカスとキーボードを出す (Issue #100)
    var searchFocusRequest by remember { mutableIntStateOf(0) }
    var pendingExclude by remember { mutableStateOf<FolderUiModel?>(null) }
    // 検索結果から複数フォルダを選んで一括付与するモード (Issue #46)
    var selectionMode by remember { mutableStateOf(false) }
    var selectedKeys by remember { mutableStateOf(emptySet<String>()) }
    // 選択モードの目的。タグ一括付与と、複数フォルダのゴミ箱移動で操作バーを切り替える (Issue #213)
    var selectionPurpose by remember { mutableStateOf(FolderSelectionPurpose.TAGS) }
    // 見つからない画像の整理の確認ダイアログ (Issue #80)
    var showCleanupDialog by remember { mutableStateOf(false) }

    // ---- フォルダ内画像のゴミ箱移動 (Issue #202) ----

    val appContext = LocalContext.current
    // OS のゴミ箱移動の確認ダイアログの結果を受け取る。承認されると次のバッチへ進む
    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onTrashResult(result.resultCode == Activity.RESULT_OK)
    }
    val folderTrashTarget by viewModel.folderTrashTarget.collectAsStateWithLifecycle()
    val bulkTrashTargets by viewModel.bulkTrashTargets.collectAsStateWithLifecycle()
    val trashRequestUris by viewModel.trashRequestUris.collectAsStateWithLifecycle()
    val lastTrashMessage by viewModel.lastTrashMessage.collectAsStateWithLifecycle()
    // 非対応の古い OS ではメニュー項目を出さない
    val folderTrashSupported = remember { ImageTrash.isSupported() }

    // ViewModel がバッチを用意したら、まとめて OS の確認ダイアログを出す。
    // 大量に移動する場合は 500 件ずつに分かれるが、確認は 1 回で済ませる
    LaunchedEffect(trashRequestUris) {
        val uris = trashRequestUris?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        val sender = ImageTrash.createRequest(
            appContext.contentResolver,
            uris.map(Uri::parse)
        )
        if (sender == null) {
            viewModel.onTrashRequestFailed()
        } else {
            // 結果待ちの間に再度起動しないよう、先にフラグを落とす
            viewModel.onTrashRequestLaunched()
            trashLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }

    // 移動の結果は一覧に戻った後も伝わるよう Toast で出す
    LaunchedEffect(lastTrashMessage) {
        val message = lastTrashMessage ?: return@LaunchedEffect
        Toast.makeText(appContext, message.resolve(appContext), Toast.LENGTH_SHORT).show()
        viewModel.clearTrashMessage()
    }

    // 検索が終わったら、検索結果を対象にしたタグ一括付与の選択モードだけを解除する。
    // ゴミ箱移動の選択モードは検索と関係なく続けられるようにする (Issue #213)
    LaunchedEffect(state.isSearching) {
        if (!state.isSearching && selectionPurpose == FolderSelectionPurpose.TAGS) {
            selectionMode = false
            selectedKeys = emptySet()
        }
    }

    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            title = { Text(stringResource(R.string.folder_cache_clear_title)) },
            text = { Text(stringResource(R.string.folder_cache_clear_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheDialog = false
                        onClearImageCache()
                    }
                ) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheDialog = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showDisplaySettings) {
        DisplaySettingsDialog(
            columnCount = state.columnCount,
            sortMode = state.sortMode,
            showResumeCard = state.showResumeCard,
            showStaleMediaNotice = state.showStaleMediaNotice,
            staleImageCount = state.staleImageCount,
            onColumnCountChange = viewModel::setColumnCount,
            onSortModeChange = viewModel::setSortMode,
            onShowResumeCardChange = viewModel::setShowResumeCard,
            onShowStaleMediaNoticeChange = viewModel::setShowStaleMediaNotice,
            onDismiss = { showDisplaySettings = false }
        )
    }

    pendingExclude?.let { folder ->
        AlertDialog(
            onDismissRequest = { pendingExclude = null },
            title = { Text(stringResource(R.string.folder_exclude_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.folder_exclude_message,
                        folderNameLabel(folder.folderName)
                    ) +
                        stringResource(R.string.folder_exclude_note)
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingExclude = null
                        onExcludeFolder(folder)
                    }
                ) { Text(stringResource(R.string.folder_exclude_action)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingExclude = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    // タグ編集: 選択状態はダイアログ側のローカル集合で保持し、操作のたびに全体を保存する
    tagEditorFolder?.let { target ->
        FolderTagEditorDialog(
            folderName = target.folderName,
            selectedTagIds = tagEditorSelected,
            allTags = state.allTags,
            onToggle = { tagId, add ->
                val next = if (add) tagEditorSelected + tagId else tagEditorSelected - tagId
                tagEditorSelected = next
                viewModel.setFolderTags(target.folderKey, next)
            },
            onCreateAndAdd = { name ->
                viewModel.addTagByName(
                    folderKey = target.folderKey,
                    rawName = name,
                    currentTagIds = tagEditorSelected
                ) { createdId ->
                    // 作成直後に選択済みとして表示する (Room の反映を待たない)
                    tagEditorSelected = tagEditorSelected + createdId
                }
            },
            onDismiss = { tagEditorFolder = null }
        )
    }

    bulkAssignTargets?.let { targets ->
        BulkTagAssignDialog(
            targetCount = targets.size,
            allTags = state.allTags,
            onApply = { tagIds, newTagName ->
                if (newTagName != null) {
                    viewModel.addNewTagToFolders(newTagName, targets)
                } else {
                    viewModel.addTagsToFolders(tagIds, targets)
                }
            },
            onDismiss = { bulkAssignTargets = null }
        )
    }

    if (showTagFilter) {
        TagFilterDialog(
            allTags = state.allTags,
            filter = state.tagFilter,
            onToggle = viewModel::toggleTagFilter,
            onModeChange = viewModel::setTagFilterMode,
            onClear = viewModel::clearTagFilter,
            onDismiss = { showTagFilter = false }
        )
    }

    if (showTagManagement) {
        TagManagementDialog(
            allTags = state.allTags,
            onRename = viewModel::renameTag,
            onDelete = viewModel::deleteTag,
            onDismiss = { showTagManagement = false }
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.folder_title)) },
                    actions = {
                        // 複数フォルダを選んでまとめてゴミ箱へ移す入口 (Issue #213)。
                        // 選択中は操作バー側で解除できるため、ここでは出さない
                        if (!selectionMode && state.folders.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    selectionMode = true
                                    selectionPurpose = FolderSelectionPurpose.TRASH
                                    selectedKeys = emptySet()
                                }
                            ) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = stringResource(R.string.folder_select_action)
                                )
                            }
                        }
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
                                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.folder_search_images))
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
                                    .size(24.dp),
                                strokeWidth = 3.dp
                            )
                        } else {
                            IconButton(
                                onClick = {
                                    // 案内を閉じていても、更新したら再判定する (Issue #86)
                                    viewModel.onManualRefreshStarted()
                                    onManualRefresh()
                                }
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.folder_resync))
                            }
                        }
                        Box {
                            IconButton(onClick = { topMenuExpanded = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.common_menu))
                            }
                            DropdownMenu(
                                expanded = topMenuExpanded,
                                onDismissRequest = { topMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.common_display_settings)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        showDisplaySettings = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.favorites_title)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        onOpenFavorites()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.tags_filter_title)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        showTagFilter = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.tags_manage_title)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        showTagManagement = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.excluded_title)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        onOpenExcludedFolders()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.folder_cache_clear_title)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        showClearCacheDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.backup_title)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        onOpenBackup()
                                    }
                                )
                                // アプリ内ヘルプ (Issue #127)。オフラインで読める
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.folder_help)) },
                                    onClick = {
                                        topMenuExpanded = false
                                        onOpenHelp()
                                    }
                                )
                            }
                        }
                    }
                )

                if (searchActive || state.isSearching) {
                    // 1 行のコンパクトな検索バー。一覧の表示領域を削らない (Issue #100)。
                    // 検索モードの終了はヘッダーの検索アイコンで行う
                    CompactSearchBar(
                        query = state.searchQuery,
                        onQueryChange = viewModel::onSearchQueryChange,
                        onClear = viewModel::clearSearch,
                        placeholder = stringResource(R.string.folder_search_hint),
                        focusRequestKey = searchFocusRequest,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
                // 選択モードの操作バー。目的（タグ付与 / ゴミ箱移動）で内容を切り替える
                // 対象件数を常に見えるようにして誤操作を防ぐ (Issue #46, #213)
                val allVisibleSelected =
                    state.folders.isNotEmpty() && state.folders.all { it.folderKey in selectedKeys }
                if (selectionMode) {
                    when (selectionPurpose) {
                        FolderSelectionPurpose.TAGS -> BulkAssignBar(
                            selectedCount = selectedKeys.size,
                            resultCount = state.folders.size,
                            onAssignSelected = {
                                val targets = state.folders
                                    .map { it.folderKey }
                                    .filter { it in selectedKeys }
                                if (targets.isNotEmpty()) bulkAssignTargets = targets
                            },
                            onAssignAll = {
                                val targets = state.folders.map { it.folderKey }
                                if (targets.isNotEmpty()) bulkAssignTargets = targets
                            },
                            onCancel = {
                                selectionMode = false
                                selectedKeys = emptySet()
                            }
                        )

                        FolderSelectionPurpose.TRASH -> FolderTrashSelectionBar(
                            selectedCount = selectedKeys.size,
                            totalCount = state.folders.size,
                            allSelected = allVisibleSelected,
                            onToggleAll = {
                                selectedKeys = if (allVisibleSelected) {
                                    emptySet()
                                } else {
                                    state.folders.mapTo(hashSetOf()) { it.folderKey }
                                }
                            },
                            onTrashSelected = {
                                val targets = state.folders.filter { it.folderKey in selectedKeys }
                                if (targets.isNotEmpty()) {
                                    viewModel.requestTrashFolders(targets)
                                    // 確認ダイアログを出したら選択モードを終える。
                                    // キャンセル時は何も移らないので、選択を残す必要はない
                                    selectionMode = false
                                    selectedKeys = emptySet()
                                }
                            },
                            onCancel = {
                                selectionMode = false
                                selectedKeys = emptySet()
                            }
                        )
                    }
                } else if (state.isSearching) {
                    TextButton(
                        onClick = {
                            selectionMode = true
                            selectionPurpose = FolderSelectionPurpose.TAGS
                            selectedKeys = emptySet()
                        },
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        Text(stringResource(R.string.folder_bulk_tag))
                    }
                }
                if (state.tagFilter.isActive) {
                    ActiveTagFilterBar(
                        filter = state.tagFilter,
                        tags = state.allTags,
                        onClear = viewModel::clearTagFilter
                    )
                }
                // お気に入りのみ表示中は、解除できることをはっきり示す。
                // ヘッダーの星は小さく、絞り込み中だと気づかずに戻れないことがあった
                if (state.favoritesOnly) {
                    ActiveFavoritesFilterBar(
                        count = state.folders.size,
                        onClear = viewModel::toggleFavoritesOnly
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                // 真の初回フレーム (Room からまだ 1 度も発行されていない) のみローディング表示
                state.isLoadingFirstFrame -> LoadingHint()

                // 初回スキャン中でまだデータが無い
                state.showInitialScanProgress -> InitialScanHint()

                // 並び順ごとのスクロール位置を読み込み中
                !state.isScrollRestored -> LoadingHint()

                // フィルタ後に 0 件
                state.folders.isEmpty() && !state.isSyncing -> EmptyHint(
                    searchQuery = state.searchQuery,
                    favoritesOnly = state.favoritesOnly,
                    hasFolders = state.hasFolders,
                    tagFilterActive = state.tagFilter.isActive
                )

                else -> Column(modifier = Modifier.fillMaxSize()) {
                    val resumeFolder = state.resumeFolder
                    val resumeItemId = state.resumeItemId
                    if (!state.isFiltered && resumeFolder != null && resumeItemId != null) {
                        ResumeFolderCard(
                            folder = resumeFolder,
                            onOpen = {
                                onOpenResume(
                                    resumeFolder,
                                    resumeItemId,
                                    state.resumeItemIndex
                                )
                            },
                            onClear = viewModel::clearResume
                        )
                    }
                    key(state.sortMode, state.isFiltered) {
                        FolderGrid(
                            folders = state.folders,
                            columnCount = state.columnCount,
                            onColumnCountChange = viewModel::setColumnCount,
                            initialIndex = state.initialIndex,
                            initialOffset = state.initialOffset,
                            onScrollPositionChanged = viewModel::onScrollPositionChanged,
                            onFlushScrollPosition = viewModel::flushScrollPosition,
                            onFavoriteToggle = viewModel::toggleFolderFavorite,
                            onExcludeRequest = { pendingExclude = it },
                            onOpenFolder = onOpenFolder,
                            onThumbnailError = viewModel::onFolderThumbnailError,
                            selectionMode = selectionMode,
                            selectedKeys = selectedKeys,
                            onToggleSelection = { key ->
                                selectedKeys = if (key in selectedKeys) {
                                    selectedKeys - key
                                } else {
                                    selectedKeys + key
                                }
                            },
                            onEditTags = { folder ->
                                tagEditorSelected = folder.tags.mapTo(hashSetOf()) { it.tagId }
                                tagEditorFolder = folder
                            },
                            onTrashRequest = { folder ->
                                viewModel.requestTrashFolder(folder)
                            },
                            trashSupported = folderTrashSupported,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            }

            // FR-07: 権限不足でも既存キャッシュは表示し、案内だけ重ねる
            if (accessLevel == MediaAccessLevel.Denied) {
                PermissionBanner(
                    onRequestPermission = onRequestPermission,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                )
            }

            // 同期失敗メッセージは一覧の上に重ねて表示 (既存一覧は消さない)
            state.errorMessage?.let { message ->
                SyncErrorBanner(
                    message = message.text(),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .fillMaxWidth()
                )
            }

            // 実体が見つからない画像の案内 (Issue #80)。
            // 件数だけを出し、フォルダ名などの内容は表示しない。
            // 通知が不要な場合は設定で消せる (Issue #126)。検出・整理機能は止めない
            if (state.showStaleMediaNotice && state.staleImageCount > 0L) {
                StaleMediaBanner(
                    imageCount = state.staleImageCount,
                    onCleanup = { showCleanupDialog = true },
                    onDismiss = viewModel::dismissStaleNotice,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .fillMaxWidth()
                )
            }

            // メディア再スキャンの案内 (Issue #86)。
            // 全件走査しても変化が無いときだけ出す。既存バナーと重ならないよう上に積む
            if (state.suggestRescan) {
                MediaRescanBanner(
                    onDismiss = viewModel::dismissRescanHint,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 96.dp)
                        .fillMaxWidth()
                )
            }

            // バックアップの書き出し忘れ防止 (Issue #108)。
            // 起動をブロックせず、条件を満たすときだけ控えめに出す
            val reminder = state.backupReminderMessage
            if (state.suggestBackup && reminder != null) {
                BackupReminderBanner(
                    message = reminder.text(),
                    onOpenBackup = {
                        viewModel.onBackupScreenOpened()
                        onOpenBackup()
                    },
                    onSnooze = viewModel::snoozeBackupReminder,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                        .fillMaxWidth()
                )
            }
        }
    }

    // 整理の実行前に、何が起きるかを明示して確認する (Issue #80)
    if (showCleanupDialog) {
        AlertDialog(
            onDismissRequest = { showCleanupDialog = false },
            title = { Text(stringResource(R.string.folder_stale_organize_title)) },
            text = {
                Text(
                            pluralStringResource(
                                R.plurals.folder_stale_organize_message,
                                state.staleImageCount.toInt(),
                                state.staleImageCount
                            )
                        )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCleanupDialog = false
                        viewModel.cleanupStaleEntries()
                    }
                ) { Text(stringResource(R.string.folder_stale_organize_action)) }
            },
            dismissButton = {
                TextButton(onClick = { showCleanupDialog = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    // 整理の結果 (中止理由を含む) を案内する
    val cleanupMessage by viewModel.lastCleanupMessage.collectAsStateWithLifecycle()
    cleanupMessage?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::clearCleanupMessage,
            title = { Text(stringResource(R.string.folder_stale_result_title)) },
            text = { Text(message.text()) },
            confirmButton = {
                TextButton(onClick = viewModel::clearCleanupMessage) { Text(stringResource(R.string.common_close)) }
            }
        )
    }

    // フォルダ内の画像をまとめてゴミ箱へ移す前の確認 (Issue #202)。
    // フォルダ自体は消さず、中の画像だけを対象にする
    folderTrashTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { viewModel.cancelTrashFolder() },
            title = { Text(stringResource(R.string.folder_trash_title)) },
            text = {
                Column {
                    Text(
                        pluralStringResource(
                            R.plurals.folder_trash_message,
                            target.imageCount.toInt(),
                            target.imageCount,
                            target.folderName
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.folder_trash_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmTrashFolder() }) {
                    Text(
                        stringResource(R.string.common_move_to_trash),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelTrashFolder() }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    // 複数フォルダをまとめてゴミ箱へ移す前の確認 (Issue #213)。
    // フォルダ自体は消さず、選択したフォルダ内の画像だけを対象にする
    if (bulkTrashTargets.isNotEmpty()) {
        val folderCount = bulkTrashTargets.size
        val imageCount = bulkTrashTargets
            .sumOf { it.imageCount }
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
        AlertDialog(
            onDismissRequest = { viewModel.cancelTrashFolders() },
            title = { Text(stringResource(R.string.folder_bulk_trash_title)) },
            text = {
                Column {
                    Text(
                        pluralStringResource(
                            R.plurals.folder_bulk_trash_message,
                            imageCount,
                            folderCount,
                            imageCount
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.folder_trash_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmTrashFolders() }) {
                    Text(
                        stringResource(R.string.common_move_to_trash),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelTrashFolders() }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun DisplaySettingsDialog(
    columnCount: Int,
    sortMode: FolderSortMode,
    showResumeCard: Boolean,
    showStaleMediaNotice: Boolean,
    staleImageCount: Long,
    onColumnCountChange: (Int) -> Unit,
    onSortModeChange: (FolderSortMode) -> Unit,
    onShowResumeCardChange: (Boolean) -> Unit,
    onShowStaleMediaNoticeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.common_display_settings)) },
        text = {
            // 端末の画面が小さい場合でも設定項目が切れないよう縦スクロール可能にする (Issue #53)
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.folder_columns_title), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (count in 1..4) {
                        FilterChip(
                            selected = columnCount == count,
                            onClick = { onColumnCountChange(count) },
                            label = { Text(pluralStringResource(R.plurals.folder_column_count, count, count)) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (count in 5..8) {
                        FilterChip(
                            selected = columnCount == count,
                            onClick = { onColumnCountChange(count) },
                            label = { Text(pluralStringResource(R.plurals.folder_column_count, count, count)) }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.folder_sort_title), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = sortMode == FolderSortMode.LATEST,
                        onClick = { onSortModeChange(FolderSortMode.LATEST) },
                        label = { Text(stringResource(R.string.folder_sort_date)) }
                    )
                    FilterChip(
                        selected = sortMode == FolderSortMode.RECENT,
                        onClick = { onSortModeChange(FolderSortMode.RECENT) },
                        label = { Text(stringResource(R.string.folder_sort_recent)) }
                    )
                }

                // 前回の続きカードの表示切り替え (Issue #53)
                // スイッチだけでなく行全体をタップできるようにして押しやすくする
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = showResumeCard,
                            role = Role.Switch,
                            onValueChange = onShowResumeCardChange
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.folder_resume_show_label), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.folder_resume_show_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = showResumeCard,
                        // 行側で切り替えるため、スイッチ自身は表示専用にする
                        onCheckedChange = null
                    )
                }

                // 「見つからない画像」の通知の表示切り替え (Issue #126)。
                // 通知を消しても検出・整理機能は止まらないことを明示する
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = showStaleMediaNotice,
                            role = Role.Switch,
                            onValueChange = onShowStaleMediaNoticeChange
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.folder_stale_notice_setting),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            if (staleImageCount > 0L) {
                                pluralStringResource(
                                    R.plurals.folder_stale_notice_count,
                                    staleImageCount.toInt(),
                                    staleImageCount
                                ) +
                                    stringResource(R.string.folder_stale_notice_note)
                            } else {
                                stringResource(R.string.folder_stale_notice_note)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = showStaleMediaNotice,
                        // 行側で切り替えるため、スイッチ自身は表示専用にする
                        onCheckedChange = null
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    )
}

@Composable
private fun FolderGrid(
    folders: List<FolderUiModel>,
    columnCount: Int,
    /** ピンチで確定した列数を保存する (Issue #163) */
    onColumnCountChange: (Int) -> Unit,
    initialIndex: Int,
    initialOffset: Int,
    onScrollPositionChanged: (Int, Int) -> Unit,
    onFlushScrollPosition: () -> Unit,
    onFavoriteToggle: (FolderUiModel) -> Unit,
    onExcludeRequest: (FolderUiModel) -> Unit,
    onOpenFolder: (FolderUiModel) -> Unit,
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    onToggleSelection: (String) -> Unit,
    onEditTags: (FolderUiModel) -> Unit,
    /** フォルダ内の画像をまとめてゴミ箱へ移す (Issue #202) */
    onTrashRequest: (FolderUiModel) -> Unit,
    /** OS がゴミ箱移動の要求に対応しているか (Android 11 以降) */
    trashSupported: Boolean,
    /** 代表サムネイルの読み込みに失敗したフォルダの通知 (Issue #77) */
    onThumbnailError: (FolderUiModel) -> Unit,
    modifier: Modifier = Modifier
) {
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = initialIndex,
        initialFirstVisibleItemScrollOffset = initialOffset
    )

    // ピンチ中だけ列数を差し替える。指を離すと確定値を保存する (Issue #163)
    var previewColumns by remember { mutableStateOf<Int?>(null) }

    // Issue #28: スクロール位置を並び順ごとに ViewModel 経由で保存する
    LaunchedEffect(gridState) {
        snapshotFlow {
            gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        }
            .distinctUntilChanged()
            .collect { (index, offset) -> onScrollPositionChanged(index, offset) }
    }
    DisposableEffect(gridState) {
        onDispose { onFlushScrollPosition() }
    }

    Box(
        modifier = modifier.pinchToColumns(
            baseColumns = columnCount,
            onPreviewChange = { previewColumns = it },
            onCommit = { columns, _ -> onColumnCountChange(columns) }
        )
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(previewColumns ?: columnCount),
            state = gridState,
            // 右端の FastScroller と重ならないよう終端に余白を確保する
            contentPadding = PaddingValues(start = 8.dp, top = 8.dp, end = 24.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(folders, key = { it.folderKey }, contentType = { "folder" }) { folder ->
                FolderGridCell(
                    folder = folder,
                    selectionMode = selectionMode,
                    selected = folder.folderKey in selectedKeys,
                    onClick = {
                        if (selectionMode) {
                            onToggleSelection(folder.folderKey)
                        } else {
                            onOpenFolder(folder)
                        }
                    },
                    onFavoriteToggle = { onFavoriteToggle(folder) },
                    onExcludeRequest = { onExcludeRequest(folder) },
                    onEditTags = { onEditTags(folder) },
                    onTrashRequest = { onTrashRequest(folder) },
                    canTrash = trashSupported && folder.imageCount > 0,
                    onThumbnailError = { onThumbnailError(folder) },
                    onLongClick = {
                        if (selectionMode) {
                            onToggleSelection(folder.folderKey)
                        }
                    }
                )
            }
        }
        FastScroller(
            state = gridState,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
        )
        // ワンタップで先頭へ戻る (Issue #76)。
        // FastScroller (右端 28dp) と重ならないよう右に余白を取る
        ScrollToTopButton(
            state = gridState,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 36.dp, bottom = 16.dp)
        )
    }
}

@Composable
private fun ResumeFolderCard(
    folder: FolderUiModel,
    onOpen: () -> Unit,
    onClear: () -> Unit
) {
    val context = LocalContext.current
    val request = remember(folder.representativeImageUri, folder.representativeModifiedSec, folder.representativeSize) {
        folder.representativeImageUri?.let {
            folderThumbnailRequest(
                context = context,
                uri = it,
                modifiedSec = folder.representativeModifiedSec,
                size = folder.representativeSize
            )
        }
    }
    ElevatedCard(
        onClick = onOpen,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                AsyncImage(
                    model = request,
                    contentDescription = folderNameLabel(folder.folderName),
                    contentScale = ContentScale.Crop,
                    error = painterResource(R.drawable.ic_folder),
                    modifier = Modifier.fillMaxSize()
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.folder_resume_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = folderNameLabel(folder.folderName),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    pluralStringResource(R.plurals.common_image_count, folder.imageCount.toInt(), folder.imageCount.toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onClear) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.folder_resume_clear))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderGridCell(
    folder: FolderUiModel,
    selectionMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onFavoriteToggle: () -> Unit,
    onExcludeRequest: () -> Unit,
    onEditTags: () -> Unit,
    /** フォルダ内の画像をまとめてゴミ箱へ移す (Issue #202) */
    onTrashRequest: () -> Unit,
    /** ゴミ箱移動メニューを出すか (画像が 1 枚以上あり、OS が対応している場合のみ) */
    canTrash: Boolean,
    onLongClick: () -> Unit,
    /** 代表サムネイルの読み込みに失敗したときの通知 (Issue #77) */
    onThumbnailError: () -> Unit = {}
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var menuExpanded by remember { mutableStateOf(false) }
    val request = remember(folder.representativeImageUri, folder.representativeModifiedSec, folder.representativeSize) {
        folder.representativeImageUri?.let {
            folderThumbnailRequest(
                context = context,
                uri = it,
                modifiedSec = folder.representativeModifiedSec,
                size = folder.representativeSize
            )
        }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (selected) {
                        Modifier.border(
                            width = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(12.dp)
                        )
                    } else {
                        Modifier
                    }
                )
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        if (selectionMode) {
                            // 選択モード中は長押しも選択トグルとして扱う
                            onLongClick()
                        } else {
                            // 長押しでメニュー。スクロール中の誤表示は combinedClickable が抑止する
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            menuExpanded = true
                        }
                    },
                    onClickLabel = if (selectionMode) stringResource(R.string.folder_select_toggle) else stringResource(R.string.folder_open),
                    onLongClickLabel = stringResource(R.string.folder_menu)
                )
        ) {
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    AsyncImage(
                        model = request,
                        contentDescription = folderNameLabel(folder.folderName),
                        contentScale = ContentScale.Crop,
                        error = painterResource(R.drawable.ic_folder),
                        // 読めなかった代表画像を通知し、フォルダごと非表示にできるようにする (Issue #77)
                        onError = { onThumbnailError() },
                        modifier = Modifier.fillMaxSize()
                    )

                    // 右上の星を直接タップしてお気に入りを切り替える (タッチ領域48dp)
                    IconButton(
                        onClick = onFavoriteToggle,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(48.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (folder.isFavorite) {
                                Icon(
                                    Icons.Filled.Star,
                                    contentDescription = stringResource(R.string.folder_favorite_remove),
                                    tint = Color(0xFFFFC107),
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(
                                    painterResource(R.drawable.ic_star_outline),
                                    contentDescription = stringResource(R.string.folder_favorite_add),
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Text(
                        text = folderNameLabel(folder.folderName),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        // 枚数は日付より優先して表示する。列数が多くカード幅が狭いときでも
                        // 枚数が隠れないよう、日付側を残り幅に収める (Issue #213)
                        Text(
                            text = pluralStringResource(R.plurals.common_image_count, folder.imageCount.toInt(), folder.imageCount.toInt()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = formatShortDate(folder.latestModifiedSec),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (folder.tags.isNotEmpty()) {
                        // タグは最大 2 件だけ表示し、高さを増やしすぎない (Issue #46)
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            folder.tags.take(2).forEach { tag ->
                                FolderTagChip(name = tag.displayName)
                            }
                            if (folder.tags.size > 2) {
                                Text(
                                    "+${folder.tags.size - 2}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // 選択モード中はチェック状態を画像左上に重ねる
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(28.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    .border(2.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.folder_selected),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.folder_not_selected),
                        tint = Color.Transparent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        if (folder.isFavorite) stringResource(R.string.folder_favorite_remove_short)
                        else stringResource(R.string.folder_favorite_add_short)
                    )
                },
                onClick = {
                    menuExpanded = false
                    onFavoriteToggle()
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.folder_tag_edit)) },
                onClick = {
                    menuExpanded = false
                    onEditTags()
                }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.folder_exclude_menu)) },
                onClick = {
                    menuExpanded = false
                    onExcludeRequest()
                }
            )
            // フォルダ内の画像をまとめてゴミ箱へ移す (Issue #202)。
            // 取り返しがつかないため、他の操作と区切って一番下に置く
            if (canTrash) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(R.string.folder_trash_menu),
                            color = MaterialTheme.colorScheme.error
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onTrashRequest()
                    }
                )
            }
        }
    }
}

/** フォルダカードに出すタグの小さなバッジ */
@Composable
private fun FolderTagChip(name: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 0.dp
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

/**
 * 検索結果への一括付与バー。
 * 「選択した N 件」と「検索結果すべて N 件」を別ボタンに分け、対象件数を明示する。
 */
@Composable
private fun BulkAssignBar(
    selectedCount: Int,
    resultCount: Int,
    onAssignSelected: () -> Unit,
    onAssignAll: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.folder_selection_summary, selectedCount, resultCount),
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = selectedCount > 0,
                    onClick = onAssignSelected
                ) { Text(
                    pluralStringResource(
                        R.plurals.folder_bulk_tag_selected,
                        selectedCount,
                        selectedCount
                    )
                ) }
                TextButton(
                    enabled = resultCount > 0,
                    onClick = onAssignAll
                ) { Text(stringResource(R.string.folder_bulk_tag_all, resultCount)) }
            }
        }
    }
}

/**
 * 複数フォルダを選んでゴミ箱へ移す操作バー (Issue #213)。
 *
 * 何件選んでいるかと、選択・解除の結果を常に見えるようにする。
 */
@Composable
private fun FolderTrashSelectionBar(
    selectedCount: Int,
    totalCount: Int,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    onTrashSelected: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(
                        R.string.folder_bulk_trash_summary,
                        selectedCount,
                        totalCount
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onToggleAll) {
                    Text(
                        stringResource(
                            if (allSelected) {
                                R.string.folder_bulk_trash_clear_all
                            } else {
                                R.string.folder_bulk_trash_select_all
                            }
                        )
                    )
                }
                TextButton(
                    enabled = selectedCount > 0,
                    onClick = onTrashSelected
                ) {
                    Text(
                        stringResource(R.string.folder_bulk_trash_action, selectedCount),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

/** 適用中のタグ絞り込みを表示し、解除できるようにする */
@Composable
private fun ActiveTagFilterBar(
    filter: TagFilterState,
    tags: List<TagWithCount>,
    onClear: () -> Unit
) {
    val names = tags.filter { it.tagId in filter.tagIds }.map { it.displayName }
    // 区切り語も言語ごとに切り替える (Issue #175)
    val separator = stringResource(
        if (filter.mode == TagFilterMode.AND) R.string.tags_join_and else R.string.tags_join_or
    )
    val label = names.joinToString(separator)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (label.isBlank()) stringResource(R.string.folder_tag_filter_active) else stringResource(R.string.folder_tag_filter_label, label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onClear) { Text(stringResource(R.string.common_clear)) }
        }
    }
}

@Composable
private fun LoadingHint() {
    HintColumn(icon = { CircularProgressIndicator() }, text = stringResource(R.string.common_loading))
}

@Composable
private fun InitialScanHint() {
    HintColumn(icon = { CircularProgressIndicator() }, text = stringResource(R.string.folder_initial_scan))
}

@Composable
private fun EmptyHint(
    searchQuery: String,
    favoritesOnly: Boolean,
    hasFolders: Boolean,
    tagFilterActive: Boolean
) {
    val message = when {
        searchQuery.isNotBlank() -> stringResource(R.string.folder_empty_search)
        tagFilterActive && hasFolders -> stringResource(R.string.folder_empty_tag)
        favoritesOnly && hasFolders -> stringResource(R.string.folder_empty_favorite)
        hasFolders -> stringResource(R.string.folder_empty_hidden)
        else -> stringResource(R.string.folder_empty_no_images)
    }
    HintColumn(text = message)
}

@Composable
private fun HintColumn(icon: @Composable () -> Unit = {}, text: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        icon()
        Spacer(Modifier.height(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** 権限不足時に表示する案内。既存一覧 (キャッシュ) は消さず、要求アクションだけを提示する */
@Composable
private fun PermissionBanner(
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.folder_permission_message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onRequestPermission) {
                Text(stringResource(R.string.folder_permission_grant))
            }
        }
    }
}

@Composable
private fun SyncErrorBanner(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        tonalElevation = 4.dp
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(12.dp)
        )
    }
}

/**
 * セルに出す短い日付表記。
 *
 * [SimpleDateFormat] は生成コストが高く、スレッドセーフでもない。
 * セルごとに毎回作るとスクロール・初回描画で無視できない負荷になるため、
 * スレッドローカルで 1 個を使い回す (Issue #110)。
 */
private val shortDateFormatter = object : ThreadLocal<java.text.DateFormat>() {
    /** 作成時のロケール。実行中に言語が変わったら作り直す (Issue #175) */
    private var createdFor: Locale? = null

    override fun initialValue(): java.text.DateFormat = createForCurrentLocale()

    override fun get(): java.text.DateFormat {
        if (createdFor != Locale.getDefault()) {
            set(createForCurrentLocale())
        }
        return super.get()
    }

    private fun createForCurrentLocale(): java.text.DateFormat {
        val locale = Locale.getDefault()
        createdFor = locale
        // カード幅が狭いため、年を省いた「月/日 時:分」にする。並び順は端末の言語設定に従う
        return SimpleDateFormat(
            android.text.format.DateFormat.getBestDateTimePattern(locale, "MdHm"),
            locale
        )
    }
}

private fun formatShortDate(epochSeconds: Long): String {
    if (epochSeconds <= 0) return ""
    val formatter = shortDateFormatter.get() ?: return ""
    return formatter.format(Date(epochSeconds * 1000))
}

/**
 * メディア再スキャンの案内 (Issue #86)。
 *
 * 全件走査しても新しい写真が見つからなかったときに出す。
 * フォルダ名やファイル名は含めない。「閉じる」で消せる。
 */
@Composable
private fun MediaRescanBanner(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        tonalElevation = 4.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(R.string.folder_no_new_photos),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Text(
                text = stringResource(R.string.rescan_hint_message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(top = 4.dp)
            )
            Text(
                text = stringResource(R.string.rescan_hint_detail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(top = 4.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
            }
        }
    }
}

/**
 * バックアップの書き出しを促す控えめな案内 (Issue #108)。
 *
 * 起動をブロックしない。ダイアログではなくバナーで出し、
 * 「書き出す」でバックアップ画面へ、「あとで」で 7 日間出さない。
 * 変更が無いときや前回から日が浅いときは呼ばれない（判定は ViewModel 側）。
 */
@Composable
private fun BackupReminderBanner(
    message: String,
    onOpenBackup: () -> Unit,
    onSnooze: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 4.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = stringResource(R.string.folder_backup_reminder_title),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(top = 4.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onSnooze) { Text(stringResource(R.string.folder_backup_reminder_later)) }
                TextButton(onClick = onOpenBackup) { Text(stringResource(R.string.folder_backup_reminder_export)) }
            }
        }
    }
}

/**
 * 実体が見つからない画像の案内 (Issue #80)。
 *
 * 件数だけを表示し、フォルダ名やファイル名は出さない。
 * 「整理する」で DB の登録情報だけを片付ける (写真そのものは消さない)。
 *
 * 横にスワイプすると、今回の表示だけを消せる (Issue #132)。
 * 設定を変えるわけではないので、次に手動更新すると再び表示される。
 */
@Composable
private fun StaleMediaBanner(
    imageCount: Long,
    onCleanup: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    // スワイプ中の横移動量。離したときに閾値を超えていれば消す
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val dismissThresholdPx = with(LocalDensity.current) { SWIPE_DISMISS_THRESHOLD.toPx() }

    Surface(
        modifier = modifier
            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
            .pointerInput(imageCount) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (abs(offsetX.value) >= dismissThresholdPx) {
                            // 画面外へ流してから消す。唐突に消えるより意図が伝わる
                            val target = if (offsetX.value > 0) size.width.toFloat() else -size.width.toFloat()
                            scope.launch {
                                offsetX.animateTo(target, tween(durationMillis = 160))
                                onDismiss()
                            }
                        } else {
                            // 閾値未満なら元の位置へ戻す
                            scope.launch { offsetX.animateTo(0f, spring()) }
                        }
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        scope.launch {
                            offsetX.snapTo(offsetX.value + dragAmount)
                        }
                    }
                )
            },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 4.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = pluralStringResource(
                            R.plurals.folder_stale_banner_title,
                            imageCount.toInt(),
                            imageCount
                        ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                text = stringResource(R.string.folder_stale_banner_message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(top = 4.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onCleanup) { Text(stringResource(R.string.folder_stale_organize_action)) }
            }
        }
    }
}

/**
 * バナーをスワイプで消すと判定する横移動量 (Issue #132)。
 *
 * 画面幅の 1/4 程度を目安にしつつ、小さい画面でも操作しやすいよう下限を設ける。
 * 誤操作で消えないよう、軽く触れただけでは消さない。
 */
private val SWIPE_DISMISS_THRESHOLD = 96.dp
