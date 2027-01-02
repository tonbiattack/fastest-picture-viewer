package com.tonbiattack.fastestpictureviewer

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import com.tonbiattack.fastestpictureviewer.data.AndroidAutoExportNotifier
import com.tonbiattack.fastestpictureviewer.data.AppDatabase
import com.tonbiattack.fastestpictureviewer.data.AutoBackupStore
import com.tonbiattack.fastestpictureviewer.data.AutoBackupInstallState
import com.tonbiattack.fastestpictureviewer.data.AutoBackupCoordinator
import com.tonbiattack.fastestpictureviewer.data.AutoExportCoordinator
import com.tonbiattack.fastestpictureviewer.data.AutoExportStore
import com.tonbiattack.fastestpictureviewer.data.BackupRepository
import com.tonbiattack.fastestpictureviewer.data.BackupStatusStore
import com.tonbiattack.fastestpictureviewer.data.ContentResolverReadableProbe
import com.tonbiattack.fastestpictureviewer.data.DatabaseReset
import com.tonbiattack.fastestpictureviewer.data.InitialBackupPromptStore
import com.tonbiattack.fastestpictureviewer.data.LastViewedStore
import com.tonbiattack.fastestpictureviewer.data.MediaStoreScanner
import com.tonbiattack.fastestpictureviewer.data.SafAutoExportDirectory
import com.tonbiattack.fastestpictureviewer.data.SharedPreferencesAutoExportStore
import com.tonbiattack.fastestpictureviewer.data.SharedPreferencesLastViewedStore
import com.tonbiattack.fastestpictureviewer.data.SharedPreferencesBackupStatusStore
import com.tonbiattack.fastestpictureviewer.data.ViewSettingsBackupAccess
import com.tonbiattack.fastestpictureviewer.perf.ImageLoadEventListener
import com.tonbiattack.fastestpictureviewer.perf.StartupTrace
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepository
import com.tonbiattack.fastestpictureviewer.repository.GalleryRepositoryImpl
import com.tonbiattack.fastestpictureviewer.ui.favorites.FavoriteImagesViewModel
import com.tonbiattack.fastestpictureviewer.ui.backup.BackupViewModel
import com.tonbiattack.fastestpictureviewer.ui.folder.ExcludedFoldersViewModel
import com.tonbiattack.fastestpictureviewer.ui.folder.FolderListViewModel
import com.tonbiattack.fastestpictureviewer.ui.folder.FolderViewSettings
import com.tonbiattack.fastestpictureviewer.ui.folder.SharedPreferencesFolderViewSettings
import com.tonbiattack.fastestpictureviewer.ui.grid.ImageGridViewSettings
import com.tonbiattack.fastestpictureviewer.ui.grid.ImageGridViewModel
import com.tonbiattack.fastestpictureviewer.ui.grid.SharedPreferencesImageGridViewSettings
import com.tonbiattack.fastestpictureviewer.ui.navigation.FolderSequenceStore
import com.tonbiattack.fastestpictureviewer.ui.navigation.SharedPreferencesFolderSequencePersistence
import com.tonbiattack.fastestpictureviewer.ui.viewer.ImageViewerViewModel
import com.tonbiattack.fastestpictureviewer.ui.viewer.SharedPreferencesSlideshowSettings
import com.tonbiattack.fastestpictureviewer.ui.viewer.SlideshowSettings
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 手動の簡易 DI コンテナ。ViewModel 生成もここで担う。
 * SavedStateHandle は CreationExtras から復元する (Issue #4 のプロセス再生成対応)。
 */
class AppContainer(
    context: Context,
    private val imageLoader: ImageLoader,
    /**
     * アプリ全体のコルーチンスコープ (Issue #151)。
     * Auto Backup の控えは画面に依存しないため、ここで動かす。
     */
    private val appScope: kotlinx.coroutines.CoroutineScope
) {

    /** DB の有無は作成前に記録し、新規復元と既存端末の更新を区別する。 */
    private val databaseExistedBeforeOpen = context.getDatabasePath(AppDatabase.DATABASE_NAME).exists()

    /** DB を開く前に既存インストールを判定する。 */
    val initialBackupPromptStore = InitialBackupPromptStore(context).also {
        it.initializeForInstall(databaseExistsBeforeOpen = databaseExistedBeforeOpen)
    }

    val database: AppDatabase = AppDatabase.build(context).also {
        // 起動区間の計測 (Issue #99)。DB を開き終えた時点
        StartupTrace.mark("db_open")
    }

    /**
     * バックアップの書き出し状況 (Issue #108)。
     * 最終書き出し日時と、書き出し後の変更有無だけを持つ。
     * repository より先に作る（変更通知の記録先として渡すため）。
     */
    val backupStatusStore: BackupStatusStore = SharedPreferencesBackupStatusStore(context)

    /**
     * 自動書き出しの設定 (Issue #191)。
     * 保存先フォルダ・有効/無効・最終実行日時・最後の失敗だけを持つ。
     */
    val autoExportStore: AutoExportStore = SharedPreferencesAutoExportStore(context)

    /** フォルダ一覧の列数など、画面設定の永続化 */
    val folderViewSettings: FolderViewSettings = SharedPreferencesFolderViewSettings(context)

    /** フォルダ内画像グリッドの列数設定 */
    val imageGridViewSettings: ImageGridViewSettings = SharedPreferencesImageGridViewSettings(context)

    /** スライドショーの表示間隔 (Issue #124) */
    val slideshowSettings: SlideshowSettings = SharedPreferencesSlideshowSettings(context)

    /** 起動時の「前回の続き」用の最後の閲覧位置 */
    val lastViewedStore: LastViewedStore = SharedPreferencesLastViewedStore(context)

    /** タグ・お気に入り・設定のバックアップ (Issue #74) */
    val backupRepository: BackupRepository = BackupRepository(
        db = database,
        settingsAccess = ViewSettingsBackupAccess(
            folderViewSettings,
            imageGridViewSettings,
            slideshowSettings
        )
    )

    /**
     * Auto Backup 用の控えの保存先 (Issue #151)。
     *
     * タグ・お気に入り・除外・表示設定は Room にあるが、DB は 295MB で
     * Auto Backup の上限を超えるため除外している (#63)。再生成できない
     * データだけを小さな JSON に書き出し、Auto Backup の対象に置く。
     */
    val autoBackup: AutoBackupStore = AutoBackupStore(context.filesDir)

    /**
     * Auto Backup の控えを維持する (Issue #151)。
     *
     * `repository` より先に作る。`repository` の変更通知から参照するため、
     * 生成順が逆だと未初期化の参照になる。
     */
    val autoBackupCoordinator: AutoBackupCoordinator = AutoBackupCoordinator(
        store = autoBackup,
        backupRepository = backupRepository,
        appVersionName = { BuildConfig.VERSION_NAME },
        installState = AutoBackupInstallState(context.noBackupFilesDir.resolve("auto_backup_initialized")),
        databaseExistedBeforeOpen = databaseExistedBeforeOpen,
        onSaved = { result ->
            if (result !is AutoBackupStore.WriteResult.Saved) {
                android.util.Log.e("AutoBackup", "failed to update the automatic backup copy")
            }
        }
    )

    /**
     * 保存先フォルダへの自動書き出し (Issue #191)。
     *
     * アプリ起動時に 1 日 1 回だけ、変更があれば新しい世代を書き出す。
     * 起動経路を塞がないよう、必ず appScope の IO から呼ぶ。
     */
    val autoExportCoordinator: AutoExportCoordinator = AutoExportCoordinator(
        store = autoExportStore,
        source = backupRepository,
        directoryFactory = { uri ->
            runCatching {
                SafAutoExportDirectory(context.contentResolver, android.net.Uri.parse(uri))
            }.getOrNull()
        },
        appVersionName = { BuildConfig.VERSION_NAME },
        backupStatusStore = backupStatusStore,
        notifier = AndroidAutoExportNotifier(context)
    )

    val repository: GalleryRepository =
        GalleryRepositoryImpl(
            db = database,
            scanner = MediaStoreScanner(context),
            readableProbe = ContentResolverReadableProbe(context),
            // タグ・お気に入り・除外の変更を記録し、バックアップのリマインドに使う (Issue #108)
            // 併せて Auto Backup 用の控えも更新する (Issue #151)
            onUserDataChanged = {
                backupStatusStore.markChanged()
                autoBackupCoordinator.scheduleSave(appScope)
            }
        ).also {
        StartupTrace.mark("repository_ready")
    }

    /**
     * フォルダ一覧に表示中の並び。ビューアから前後フォルダへ移動するときに使う (Issue #57)。
     * プロセス終了後も復元できるよう、直近の並びを SharedPreferences に保存する。
     */
    val folderSequenceStore: FolderSequenceStore = FolderSequenceStore(
        SharedPreferencesFolderSequencePersistence(context)
    )

    /**
     * サムネイルのメモリ・ディスクキャッシュを削除する。
     * Room のメタ情報は消さないため、次回表示時に再生成されるだけ。
     */
    @OptIn(ExperimentalCoilApi::class)
    suspend fun clearImageCaches() = withContext(Dispatchers.IO) {
        imageLoader.memoryCache?.clear()
        imageLoader.diskCache?.clear()
    }

    /** 全 ViewModel 共通のファクトリ */
    val viewModelFactory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            val savedStateHandle = with(extras) { createSavedStateHandle() }
            return when {
                modelClass.isAssignableFrom(FolderListViewModel::class.java) ->
                    FolderListViewModel(
                        repository,
                        folderViewSettings,
                        lastViewedStore,
                        backupStatusStore
                    )
                modelClass.isAssignableFrom(ExcludedFoldersViewModel::class.java) ->
                    ExcludedFoldersViewModel(repository)
                modelClass.isAssignableFrom(FavoriteImagesViewModel::class.java) ->
                    FavoriteImagesViewModel(repository, imageGridViewSettings)
                modelClass.isAssignableFrom(ImageGridViewModel::class.java) ->
                    ImageGridViewModel(repository, savedStateHandle, imageGridViewSettings)
                modelClass.isAssignableFrom(ImageViewerViewModel::class.java) ->
                    ImageViewerViewModel(
                        repository,
                        savedStateHandle,
                        folderSequenceStore,
                        slideshowSettings,
                        // グリッドと同じ並び順で読む (Issue #137)
                        imageGridViewSettings
                    )
                modelClass.isAssignableFrom(AppViewModel::class.java) ->
                    AppViewModel(repository)
                modelClass.isAssignableFrom(BackupViewModel::class.java) ->
                    BackupViewModel(
                        backupRepository = backupRepository,
                        appVersionName = BuildConfig.VERSION_NAME,
                        backupStatusStore = backupStatusStore,
                        // 自動書き出しの設定と実行 (Issue #191)
                        autoExportStore = autoExportStore,
                        autoExportCoordinator = autoExportCoordinator
                    )
                else -> throw IllegalArgumentException("Unknown ViewModel: $modelClass")
            } as T
        }
    }

    /**
     * Auto Backup からの復元を試みる (Issue #151)。
     *
     * 起動直後に 1 回だけ呼ぶ。DB が空のときだけ取り込むため、
     * 通常の起動では何もしない。結果はログに残す。
     */
    fun restoreFromAutoBackupIfNeeded(scope: kotlinx.coroutines.CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            val restored = autoBackupCoordinator.initialize()
            if (restored) android.util.Log.i("FPV-Perf", "auto backup restored")
        }
    }

    /**
     * 保存先フォルダへの自動書き出しを、条件を満たすときだけ実行する (Issue #191)。
     *
     * 起動直後に呼ぶ。保存先が未設定、前回から 1 日未満、変更なしのいずれかなら
     * すぐ戻る。設定が無効な既定状態では SAF にも触らない。
     */
    fun scheduleAutoExport(scope: kotlinx.coroutines.CoroutineScope) {
        autoExportCoordinator.scheduleCheck(scope)
    }

    /** 手動復元を含む DB 変更と各設定変更を、控えの更新につなぐ。 */
    fun observeAutoBackupChanges(scope: kotlinx.coroutines.CoroutineScope) {        database.invalidationTracker.addObserver(object : androidx.room.InvalidationTracker.Observer(
            "tags", "folder_tags", "favorite_folders", "favorite_images", "excluded_folders"
        ) {
            override fun onInvalidated(tables: Set<String>) {
                autoBackupCoordinator.scheduleSave(scope)
            }
        })
        listOf(
            folderViewSettings.columnCount, folderViewSettings.sortMode,
            folderViewSettings.showResumeCard, folderViewSettings.showStaleMediaNotice,
            imageGridViewSettings.portraitColumnCount, imageGridViewSettings.landscapeColumnCount,
            imageGridViewSettings.sortMode, imageGridViewSettings.folderSortOverrides,
            imageGridViewSettings.restoreScrollPosition, slideshowSettings.interval
        ).forEach { flow ->
            scope.launch(Dispatchers.IO) {
                flow.collect { autoBackupCoordinator.scheduleSave(scope) }
            }
        }
    }
}

/** アプリケーション。グローバルな依存を 1 回だけ生成する */
class FastestPictureViewerApplication : Application(), ImageLoaderFactory {

    /**
     * 依存の生成に失敗したときに保持するエラー (Issue #88)。
     *
     * DB を開けなかった場合などに、起動を諦めず案内画面を出すために使う。
     */
    @Volatile
    var startupError: Throwable? = null
        private set

    /**
     * アプリ全体で使うコルーチンスコープ (Issue #151)。
     * Auto Backup の控えの書き出し・復元に使う。画面を閉じても中断しない。
     */
    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
    )

    /** 依存一式。生成に失敗した場合は null */
    var container: AppContainer? = null
        private set

    /** Coil の ImageLoader。ディスク/メモリキャッシュをアプリ全体で共有する */
    lateinit var imageLoader: ImageLoader
        private set

    override fun onCreate() {
        super.onCreate()
        StartupTrace.mark("app_oncreate_start")
        // どの機能を切って計測したビルドかをログに残す (Issue #112)。
        // 計測スクリプトはこの行を読んで条件を記録する
        StartupTrace.event("perf_disabled=${BuildConfig.DISABLED_FEATURES}")
        // 画像キャッシュは DB に依存しないため、先に必ず作る
        imageLoader = buildImageLoader()
        StartupTrace.mark("image_loader_ready")
        initializeContainer()
        StartupTrace.mark("app_oncreate_end")
        StartupTrace.span("app_oncreate_start", "app_oncreate_end")
        StartupTrace.span("app_oncreate_start", "image_loader_ready")
    }

    /**
     * 依存一式を作る。失敗してもプロセスを落とさず、理由を保持する。
     * 利用者が初期化を選んだときに再度呼ぶ。
     */
    fun initializeContainer() {
        container = try {
            AppContainer(this, imageLoader, appScope)
        } catch (t: Exception) {
            startupError = t
            android.util.Log.e("FPV-Perf", "AppContainer initialization failed", t)
            null
        }
        // Auto Backup の初期化は、コンテナ生成に成功した時点で必ず開始する (Issue #151)。
        // 画面や ViewModel の生成に依存させない。
        val created = container ?: return
        appScope.launch(Dispatchers.IO) {
            created.restoreFromAutoBackupIfNeeded(appScope)
            created.observeAutoBackupChanges(appScope)
            // 起動が落ち着いてから、条件を満たすときだけ自動書き出しする (Issue #191)
            created.scheduleAutoExport(appScope)
        }
    }

    /**
     * 破損した DB を退避してから、依存を作り直す (Issue #88)。
     *
     * 自動では行わない。利用者が画面で明示的に選んだときだけ呼ぶ。
     * 写真そのものには触れない。
     *
     * @return 作り直せたか
     */
    fun resetDatabaseAndRetry(): Boolean {
        DatabaseReset.reset(this)
        startupError = null
        initializeContainer()
        return container != null
    }

    override fun newImageLoader(): ImageLoader = imageLoader

    /**
     * メモリ逼迫時はデコード済み画像のキャッシュだけを解放する。
     * ディスクキャッシュと Room は残すため、再表示時に全件再生成は発生しない。
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            imageLoader.memoryCache?.clear()
        }
    }

    /**
     * サムネイル中心のため、メモリは画面表示分、ディスクはアプリキャッシュの一部に制限する。
     * 元画像の複製は保存せず、Coil が縮小デコードした結果のみキャッシュする。
     *
     * 計測ビルド（[BuildConfig.PERF_TRACE]）だけ、読み込みの当たり方を記録する
     * リスナーを付ける (Issue #187)。リリースビルドではこの分岐ごと消える。
     */
    private fun buildImageLoader(): ImageLoader {
        val builder = ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.15)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizePercent(0.03)
                    .build()
            }
            .crossfade(true)
        if (BuildConfig.PERF_TRACE) {
            builder.eventListener(ImageLoadEventListener())
        }
        return builder.build()
    }
}

