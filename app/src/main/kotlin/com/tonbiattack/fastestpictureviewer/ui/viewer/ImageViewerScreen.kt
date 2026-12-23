package com.tonbiattack.fastestpictureviewer.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.imageLoader
import coil.memory.MemoryCache
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.media.ImageTrash
import com.tonbiattack.fastestpictureviewer.core.ui.resolve
import com.tonbiattack.fastestpictureviewer.ui.common.folderNameLabel
import com.tonbiattack.fastestpictureviewer.core.image.GalleryImageCacheKeys
import com.tonbiattack.fastestpictureviewer.core.image.toViewerImageRequest
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.perf.ImageLoadSurface
import com.tonbiattack.fastestpictureviewer.perf.ViewerTrace
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.ui.res.stringResource

/**
 * 画像詳細画面。
 *
 * - HorizontalPager で前後画像へスワイプ移動
 * - シングルタップでヘッダーとシステムバーを隠す没入型表示 (Issue #33)
 * - 下部のページスクラバーで大量画像を素早く移動 (Issue #37)
 * - ダブルタップした位置を中心にズーム (Issue #38)
 * - 共有・画像情報シート (Issue #40)
 * - 戻る際に最後に見ていた画像 ID を一覧へ返す (Issue #35)
 * - 前後画像の先読みと重複リクエスト抑制でスワイプを滑らかにする (Issue #101)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageViewerScreen(
    viewModel: ImageViewerViewModel,
    onBack: (itemId: String?, index: Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenAdjacentFolder: (folderKey: String, fromEnd: Boolean) -> Unit = { _, _ -> }
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    val adjacent = viewModel.adjacentFolders.collectAsStateWithLifecycle().value
    val context = LocalContext.current
    val imageLoader = context.imageLoader
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    // ビューアを開き直したら通常表示に戻る。ページ移動では維持される
    var immersive by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableStateOf(0f) }

    // ---- 画像のゴミ箱移動 (Issue #202) ----

    // OS のゴミ箱移動の確認ダイアログの結果を受け取る
    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onTrashResult(result.resultCode == Activity.RESULT_OK)
    }
    val trashTargetId by viewModel.trashTarget.collectAsStateWithLifecycle()
    val trashMessage by viewModel.trashMessage.collectAsStateWithLifecycle()
    // 非対応の古い OS ではメニュー項目自体を出さない
    val trashSupported = remember { ImageTrash.isSupported() }

    // 移動の結果は画面を閉じた後も伝わるよう Toast で出す
    LaunchedEffect(trashMessage) {
        val message = trashMessage ?: return@LaunchedEffect
        Toast.makeText(context, message.resolve(context), Toast.LENGTH_SHORT).show()
        viewModel.clearTrashMessage()
    }

    // 先読みと表示で同じデコードサイズを使う (Issue #101)。
    // 画面の利用可能サイズを基準にすると、レイアウト前から同じ値で要求できる
    val containerSize = LocalWindowInfo.current.containerSize

    // フルスクリーン中はシステムバーを隠し、画面離脱時は必ず戻す
    DisposableEffect(immersive, view) {
        val window = view.context.findActivity()?.window
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (immersive) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
            onDispose {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 画像一覧は最初は空で、読み込み後に initialIndex が画像 ID から解決される。
    // rememberPagerState の initialPage は初回コンポーズ時の値で固定されるため、
    // 空から画像ありへ変わった時点で作り直し、解決済みの位置から表示する。
    val pagerState = key(state.images.isNotEmpty()) {
        rememberPagerState(
            initialPage = state.initialIndex,
            pageCount = { state.images.size }
        )
    }
    val currentIndex = pagerState.currentPage.coerceIn(
        0,
        (state.images.size - 1).coerceAtLeast(0)
    )
    val currentImage = state.images.getOrNull(currentIndex)

    val closeViewer: () -> Unit = {
        // 戻る先の画像は「実際に表示が確定したページ」で決める。
        //
        // `currentPage` はスワイプ中に先行して切り替わるため、素早く戻ると
        // まだ表示していない次のページの ID を返してしまう。一覧に戻った直後に
        // その画像へスクロールし、「前に見ていた画像」が出たように見える。
        val page = ViewerExitPage.resolve(
            settledPage = pagerState.settledPage,
            currentPage = pagerState.currentPage,
            pageCount = state.images.size
        )
        onBack(state.images.getOrNull(page)?.id, page)
    }

    // 没入型表示中は戻る操作でまず通常表示に戻し、次の戻るで一覧へ返る
    BackHandler {
        if (immersive) immersive = false else closeViewer()
    }

    // 移動の結果、1 枚も残らなくなったら一覧へ戻る。
    // 最初から空の状態で開かれた場合は閉じない (戻り先が分からなくなるため)
    var hadImages by remember { mutableStateOf(false) }
    LaunchedEffect(state.images.isEmpty()) {
        if (state.images.isEmpty()) {
            if (hadImages) closeViewer()
        } else {
            hadImages = true
        }
    }

    // 現在ページの変化を ViewModel に記録し、プロセス再生成後に復元できるようにする。
    // スワイプ中に先行して変わる `currentPage` ではなく、確定した `settledPage` を記録する。
    // 途中で戻ったときに「まだ表示していないページ」を保存しないため。
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { viewModel.onPageChanged(it) }
    }

    // 前のフォルダから移動してきた場合は、画像が揃った時点で末尾の画像を開く (Issue #57)
    var appliedStartFromEnd by remember(state.images.size) { mutableStateOf(false) }
    LaunchedEffect(state.images.size, state.startsWithLastImage) {
        if (!appliedStartFromEnd && state.startsWithLastImage && state.images.isNotEmpty()) {
            appliedStartFromEnd = true
            pagerState.scrollToPage(state.images.lastIndex)
        }
    }

    // ---- スライドショー (Issue #124) ----

    val slideshowState = viewModel.slideshowState.collectAsStateWithLifecycle().value
    val slideshowInterval = viewModel.slideshowInterval.collectAsStateWithLifecycle().value

    // バックグラウンドへ移行したら自動再生を止める。
    // 復帰時に意図せず再開しないよう、停止ではなく一時停止にする
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onEnterBackground()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 一定間隔で次へ進む。間隔を変えると LaunchedEffect が再起動し、
    // 新しい間隔が次の待機から効く
    LaunchedEffect(slideshowState, slideshowInterval, state.images.size) {
        if (!SlideshowPaging.shouldAutoAdvance(slideshowState, state.images.size)) {
            return@LaunchedEffect
        }
        while (true) {
            delay(slideshowInterval.millis)
            // 待機中に画像が減っている可能性があるため、毎回引き直す
            val count = viewModel.uiState.value.images.size
            val next = SlideshowPaging.next(pagerState.currentPage, count)
                ?: break
            if (count <= 1) break
            pagerState.animateScrollToPage(next)
        }
    }

    // スライドショー中は操作 UI を隠して画像を大きく見せる。
    // 画面タップでいつでも出せるようにする
    var slideshowControlsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(slideshowState) {
        slideshowControlsVisible = true
    }
    val slideshowActive = slideshowState != SlideshowState.STOPPED
    val hideChrome = immersive || (slideshowActive && !slideshowControlsVisible)

    // スワイプの応答を記録する (Issue #101)。ドラッグ開始からページ確定までを出す。
    // 計測用のフラグはコンポーズを起こさないよう、状態ではなく参照で持つ
    val swipeTracker = remember { SwipeTraceTracker() }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { inProgress ->
                if (inProgress) swipeTracker.onSwipeStart()
            }
    }
    LaunchedEffect(currentIndex) {
        // ページが変わった時点を終点にする。画像はこの直後に描かれる
        swipeTracker.onPageChanged()
        // 表示する画像が既にメモリキャッシュにあるか（＝先読みが効いたか）を記録する。
        // Coil は構成済みページで onSuccess を再通知しないため、キーを直接引いて判定する
        val shown = state.images.getOrNull(currentIndex)
        if (shown != null) {
            val cached = imageLoader.memoryCache?.get(
                MemoryCache.Key(GalleryImageCacheKeys.forItem(shown))
            ) != null
            ViewerTrace.onImageLoaded(fromMemoryCache = cached)
        }
    }

    // 前後の画像を先読みする (Issue #101)。
    // 表示と同じリクエスト設定で温めておき、スワイプ時はメモリキャッシュから出せるようにする。
    // ページを素早く切り替えたときは前回の先読みを打ち切り、デコード待ちを溜めない
    val width = containerSize.width
    val height = containerSize.height
    LaunchedEffect(currentIndex, state.images.size, width, height) {
        if (width <= 0 || height <= 0 || state.images.size <= 1) return@LaunchedEffect
        // 進む向きが分かっていれば、その側を深めに先読みする。
        // 読み取りはコルーチン内で行い、スクロール中に再コンポーズを起こさない
        val direction = when {
            pagerState.lastScrolledForward -> 1
            pagerState.lastScrolledBackward -> -1
            else -> 0
        }
        // 開いた直後はいきなり 4 枚もデコードすると初回表示が遅れるため 1 枚ずつにする
        val window = if (direction == 0) 1 else ViewerPrefetch.DEFAULT_WINDOW
        val targets = ViewerPrefetch.indicesToPrefetch(
            page = currentIndex,
            count = state.images.size,
            window = window,
            direction = direction
        )
        // 先読みはこのコルーチンに閉じる。ページが変わったら LaunchedEffect ごと
        // キャンセルされ、未完了のデコードも打ち切られる
        coroutineScope {
            targets.forEach { index ->
                val image = state.images.getOrNull(index) ?: return@forEach
                launch {
                    runCatching {
                        imageLoader.execute(
                            image.toViewerImageRequest(
                                context,
                                width,
                                height,
                                surface = ImageLoadSurface.VIEWER_PREFETCH
                            )
                        )
                    }
                }
            }
        }
    }

    if (showInfo && currentImage != null) {
        ImageInfoSheet(image = currentImage, onDismiss = { showInfo = false })
    }

    // 移動前の確認。実際にゴミ箱へ移るのは OS のダイアログで承認した後
    if (trashTargetId != null) {
        val target = state.images.firstOrNull { it.id == trashTargetId }
        AlertDialog(
            onDismissRequest = { viewModel.cancelTrash() },
            title = { Text(stringResource(R.string.viewer_trash_title)) },
            text = {
                Column {
                    Text(
                        stringResource(
                            R.string.viewer_trash_message,
                            target?.displayName ?: ""
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.viewer_trash_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        // 対象の URI を確定してから OS の確認ダイアログを出す
                        val uris = viewModel.beginTrash()
                        val sender = uris?.let { ids ->
                            ImageTrash.createRequest(
                                context.contentResolver,
                                ids.map(Uri::parse)
                            )
                        }
                        if (sender == null) {
                            viewModel.onTrashRequestFailed()
                        } else {
                            trashLauncher.launch(
                                IntentSenderRequest.Builder(sender).build()
                            )
                        }
                    }
                ) {
                    Text(
                        stringResource(R.string.common_move_to_trash),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelTrash() }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    Scaffold(
        modifier = modifier.background(MaterialTheme.colorScheme.background),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (!hideChrome) {
                TopAppBar(
                    title = {
                        if (state.images.isNotEmpty()) {
                            Text("${currentIndex + 1} / ${state.images.size}")
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = closeViewer) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.common_back)
                            )
                        }
                    },
                    actions = {
                        if (currentImage != null) {
                            val isFavorite = currentImage.id in state.favoriteIds
                            IconButton(
                                onClick = {
                                    viewModel.toggleFavorite(currentImage.id, isFavorite)
                                }
                            ) {
                                Icon(
                                    Icons.Filled.Star,
                                    contentDescription = if (isFavorite) {
                                        stringResource(R.string.common_favorite_remove)
                                    } else {
                                        stringResource(R.string.common_favorite_add)
                                    },
                                    tint = if (isFavorite) {
                                        Color(0xFFFFC107)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            // ランダムジャンプ (Issue #58)。ページを移るだけなので戻る階層は増えない
                            if (state.images.size > 1) {
                                IconButton(
                                    onClick = {
                                        val target = viewModel.randomJumpTarget(currentIndex)
                                            ?: return@IconButton
                                        // 取得直後にゴミ箱へ移された場合に備え、必ず現在の一覧で確認する
                                        if (state.images.getOrNull(target) == null) return@IconButton
                                        scope.launch { pagerState.scrollToPage(target) }
                                    }
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_dice),
                                        contentDescription = stringResource(R.string.common_random_jump)
                                    )
                                }
                            }
                            Box {
                                IconButton(onClick = { menuExpanded = true }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.common_menu))
                                }
                                DropdownMenu(
                                    expanded = menuExpanded,
                                    onDismissRequest = { menuExpanded = false }
                                ) {
                                    // スライドショー (Issue #124)。画像が 2 枚以上で使える
                                    if (state.images.size > 1) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (slideshowActive) {
                                                        stringResource(R.string.common_stop_slideshow)
                                                    } else {
                                                        stringResource(R.string.common_slideshow)
                                                    }
                                                )
                                            },
                                            onClick = {
                                                menuExpanded = false
                                                if (slideshowActive) {
                                                    viewModel.stopSlideshow()
                                                } else {
                                                    viewModel.startSlideshow()
                                                }
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.common_share)) },
                                        onClick = {
                                            menuExpanded = false
                                            shareImage(context, currentImage)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.common_image_info)) },
                                        onClick = {
                                            menuExpanded = false
                                            showInfo = true
                                        }
                                    )
                                    // この画像をゴミ箱へ移す (Issue #202)。
                                    // 誤操作を避けるため、項目を他の操作と区切る
                                    if (trashSupported) {
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(R.string.viewer_trash_image),
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            },
                                            onClick = {
                                                menuExpanded = false
                                                viewModel.requestTrash(currentImage.id)
                                            }
                                        )
                                    }
                                    // 前後のフォルダへ移動 (Issue #57)。一覧の並び順・絞り込みを引き継ぐ
                                    if (adjacent.hasPrevious) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.common_previous_folder)) },
                                            onClick = {
                                                menuExpanded = false
                                                adjacent.previous?.let { target ->
                                                    onOpenAdjacentFolder(target, true)
                                                }
                                            }
                                        )
                                    }
                                    if (adjacent.hasNext) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.common_next_folder)) },
                                            onClick = {
                                                menuExpanded = false
                                                adjacent.next?.let { target ->
                                                    onOpenAdjacentFolder(target, false)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                )
            }
        }
    ) { padding ->
        if (state.images.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.common_no_images), textAlign = TextAlign.Center)
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                HorizontalPager(
                    state = pagerState,
                    // 前後のページを常に構成しておく。スワイプを始めてから初めて
                    // 画像リクエストが走る状態を避ける (Issue #101)
                    beyondViewportPageCount = 1,
                    // 画像が差し替わっても位置がずれないよう、安定した ID をキーにする
                    key = { page -> state.images.getOrNull(page)?.id ?: page },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) { page ->
                    val image = state.images.getOrNull(page) ?: return@HorizontalPager
                    ZoomableImage(
                        image = image,
                        widthPx = width,
                        heightPx = height,
                        onSingleTap = {
                            // スライドショー中は操作 UI の表示/非表示を切り替える。
                            // 通常表示では従来どおり没入表示を切り替える
                            if (slideshowActive) {
                                slideshowControlsVisible = !slideshowControlsVisible
                            } else {
                                immersive = !immersive
                            }
                        },
                        // 下へ引っ張ると閉じる (Issue #200)
                        onSwipeDown = closeViewer
                    )
                }
                if (!hideChrome && state.images.size > 1) {
                    val displayPage = if (isScrubbing) {
                        scrubValue.roundToInt().coerceIn(0, state.images.lastIndex)
                    } else {
                        currentIndex
                    }
                    ViewerScrubber(
                        page = displayPage,
                        pageCount = state.images.size,
                        displayName = state.images.getOrNull(displayPage)?.displayName.orEmpty(),
                        isScrubbing = isScrubbing,
                        scrubValue = if (isScrubbing) scrubValue else displayPage.toFloat(),
                        onScrub = { value ->
                            isScrubbing = true
                            scrubValue = value
                        },
                        onScrubFinished = {
                            val target = scrubValue.roundToInt()
                                .coerceIn(0, state.images.lastIndex)
                            isScrubbing = false
                            scope.launch { pagerState.scrollToPage(target) }
                        }
                    )
                }
                // スライドショー中は操作バーを出す。画面タップで表示/非表示を切り替える
                if (slideshowActive && slideshowControlsVisible) {
                    SlideshowControls(
                        state = slideshowState,
                        interval = slideshowInterval,
                        onTogglePlay = viewModel::toggleSlideshow,
                        onStop = viewModel::stopSlideshow,
                        onIntervalChange = viewModel::setSlideshowInterval,
                        onPrevious = {
                            val target = SlideshowPaging.previous(
                                pagerState.currentPage,
                                state.images.size
                            )
                            if (target != null) {
                                scope.launch { pagerState.animateScrollToPage(target) }
                            }
                        },
                        onNext = {
                            val target = SlideshowPaging.next(
                                pagerState.currentPage,
                                state.images.size
                            )
                            if (target != null) {
                                scope.launch { pagerState.animateScrollToPage(target) }
                            }
                        }
                    )
                }
            }
        }
    }
}

/** サムネイルを表示しない軽量なページスクラバー。ドラッグ中はラベルだけを更新する */
@Composable
private fun ViewerScrubber(
    page: Int,
    pageCount: Int,
    displayName: String,
    isScrubbing: Boolean,
    scrubValue: Float,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit
) {
    // semantics ラムダの中では stringResource を呼べないため、ここで読む (Issue #175)
    val scrubberDescription = stringResource(R.string.viewer_page_scrubber)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${page + 1} / $pageCount",
                style = MaterialTheme.typography.labelLarge
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Slider(
            value = scrubValue,
            onValueChange = onScrub,
            onValueChangeFinished = onScrubFinished,
            valueRange = 0f..(pageCount - 1).toFloat(),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = scrubberDescription }
        )
        Text(
            text = if (isScrubbing) stringResource(R.string.viewer_scrub_release) else stringResource(R.string.viewer_scrub_drag),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 画像情報シート。メタデータのみを使い、画像の再デコードは行わない */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImageInfoSheet(image: ImageItem, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
        ) {
            Text(stringResource(R.string.common_image_info), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            InfoRow(stringResource(R.string.viewer_filename), image.displayName)
            InfoRow(stringResource(R.string.viewer_folder), folderNameLabel(image.folderName))
            InfoRow(stringResource(R.string.viewer_path), "${image.volumeName}:${image.relativePath}")
            InfoRow(
                stringResource(R.string.viewer_modified),
                formatDate(LocalContext.current, image.dateModifiedSec)
            )
            InfoRow(
                stringResource(R.string.viewer_size),
                formatBytes(LocalContext.current, image.size)
            )
            InfoRow(
                stringResource(R.string.viewer_resolution),
                if (image.width != null && image.height != null) {
                    "${image.width} × ${image.height}"
                } else {
                    stringResource(R.string.common_unknown)
                }
            )
            InfoRow("MIME", image.mimeType.orEmpty().ifBlank { stringResource(R.string.common_unknown) })
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(80.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
    }
}

/** ピンチズーム・ダブルタップ・シングルタップに対応した画像 */
@Composable
private fun ZoomableImage(
    image: ImageItem,
    widthPx: Int,
    heightPx: Int,
    onSingleTap: () -> Unit,
    /** 等倍のまま下へ引っ張って離したときに呼ばれる。ビューアを閉じる (Issue #200) */
    onSwipeDown: () -> Unit
) {
    val context = LocalContext.current
    // 先読みと同じサイズ・精度で要求する。ここが揃っていないとメモリキャッシュが
    // 再利用されず、スワイプのたびに再デコードが走る (Issue #101)
    val request = remember(image.id, image.dateModifiedSec, image.size, widthPx, heightPx) {
        image.toViewerImageRequest(context, widthPx, heightPx)
    }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    // 下へ引っ張っている量。指を離すと判定に使い、その後 0 に戻す
    var dismissDragPx by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current.density

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
        scale = newScale
        offset = if (newScale > 1f) {
            ZoomMath.clampOffset(
                offset = offset + panChange,
                viewportWidth = viewportSize.width,
                viewportHeight = viewportSize.height,
                scale = newScale
            )
        } else {
            Offset.Zero
        }
    }

    // ズームが解除されたら位置も戻す
    LaunchedEffect(scale) {
        if (scale <= 1f && offset != Offset.Zero) {
            offset = Offset.Zero
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { viewportSize = it }
            // シングルタップで没入型表示を切り替える。
            // detectTapGestures はダブルタップ確定後に onTap を呼ぶため、意図しない切替を防げる。
            .pointerInput(image.uri) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = { tap ->
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2f
                            offset = ZoomMath.doubleTapOffset(
                                tap = tap,
                                viewportWidth = viewportSize.width,
                                viewportHeight = viewportSize.height,
                                targetScale = 2f
                            )
                        }
                    }
                )
            }
            // ピンチズーム。等倍時はパンを Pager に譲り、ズーム中だけパンを消費する
            .transformable(
                state = transformState,
                canPan = { scale > 1f }
            )
            // 等倍のまま下へ引っ張ると閉じる (Issue #200)。
            // ズーム中はパン操作を優先するため受け付けない。横スワイプは Pager に渡す
            .pointerInput(image.uri, scale) {
                if (scale > 1f) return@pointerInput
                detectVerticalDragGestures(
                    onDragEnd = {
                        val threshold = ViewerDismissGesture.thresholdPx(
                            viewportHeightPx = viewportSize.height,
                            density = density
                        )
                        if (ViewerDismissGesture.shouldClose(dismissDragPx, threshold)) {
                            onSwipeDown()
                        }
                        dismissDragPx = 0f
                    },
                    onDragCancel = { dismissDragPx = 0f },
                    onVerticalDrag = { change, dragAmount ->
                        // 下方向だけ追従させる
                        dismissDragPx = (dismissDragPx + dragAmount).coerceAtLeast(0f)
                        change.consume()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = request,
            contentDescription = image.displayName,
            contentScale = ContentScale.Fit,
            error = painterResource(R.drawable.ic_broken_image),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    // 下へ引っ張っている分だけ画像も下げ、少し暗くする (Issue #200)
                    translationY = offset.y + dismissDragPx
                    alpha = ViewerDismissGesture.imageAlpha(
                        dragDistancePx = dismissDragPx,
                        thresholdPx = ViewerDismissGesture.thresholdPx(
                            viewportHeightPx = viewportSize.height,
                            density = density
                        )
                    )
                }
        )
    }
}

/**
 * スワイプ応答の計測ヘルパー (Issue #101)。
 *
 * スナップアニメーションの完了ではなく「ページが切り替わった時点」を終点にする。
 * アニメーションを待つと数値がアニメーション時間に埋もれ、デコードや描画の
 * 引っかかりを評価できないため。
 *
 * 連続スワイプでは最初の開始時刻を保ち、途中のページ通過では記録しない。
 * 指を離して落ち着いた 1 回分だけを残す。
 */
private class SwipeTraceTracker {

    private var swiping = false
    private var pending = false

    fun onSwipeStart() {
        if (swiping) return
        swiping = true
        pending = true
        ViewerTrace.onSwipeStart()
    }

    /** ページが切り替わった。スワイプ中なら終点を記録して待機状態に戻す */
    fun onPageChanged() {
        if (!swiping || !pending) return
        pending = false
        swiping = false
        ViewerTrace.onPageDrawn()
    }
}

private fun shareImage(context: Context, image: ImageItem) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = image.mimeType.orEmpty().ifBlank { "image/*" }
        putExtra(Intent.EXTRA_STREAM, image.uri.toUri())
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(send, context.getString(R.string.viewer_share_image)).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(chooser) }
        .onFailure {
            Toast.makeText(
                context,
                context.getString(R.string.viewer_share_no_app),
                Toast.LENGTH_SHORT
            ).show()
        }
}

private fun formatDate(context: Context, epochSeconds: Long): String {
    if (epochSeconds <= 0) return context.getString(R.string.common_unknown)
    // 端末のロケールに合わせた表記にする (Issue #175)
    val formatter = java.text.DateFormat.getDateTimeInstance(
        java.text.DateFormat.MEDIUM,
        java.text.DateFormat.SHORT
    )
    return formatter.format(Date(epochSeconds * 1000))
}

private fun formatBytes(context: Context, bytes: Long): String {
    if (bytes <= 0) return context.getString(R.string.common_unknown)
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return if (mb >= 1.0) {
        String.format(Locale.getDefault(), "%.1f MB", mb)
    } else {
        String.format(Locale.getDefault(), "%.0f KB", kb)
    }
}

/** Compose の View から所属 Activity を取り出す */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

