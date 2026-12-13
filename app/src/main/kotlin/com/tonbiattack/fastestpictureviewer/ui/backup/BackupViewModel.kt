package com.tonbiattack.fastestpictureviewer.ui.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.ui.UserMessage
import com.tonbiattack.fastestpictureviewer.core.util.FolderSortMode
import com.tonbiattack.fastestpictureviewer.data.AutoExportCoordinator
import com.tonbiattack.fastestpictureviewer.data.AutoExportState
import com.tonbiattack.fastestpictureviewer.data.AutoExportStore
import com.tonbiattack.fastestpictureviewer.data.BackupData
import com.tonbiattack.fastestpictureviewer.data.BackupError
import com.tonbiattack.fastestpictureviewer.data.BackupJson
import com.tonbiattack.fastestpictureviewer.data.BackupRepository
import com.tonbiattack.fastestpictureviewer.data.BackupSettings
import com.tonbiattack.fastestpictureviewer.data.BackupStatusStore
import com.tonbiattack.fastestpictureviewer.data.BackupSummary
import com.tonbiattack.fastestpictureviewer.data.RestoreResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.DateFormat
import java.util.Locale

/** バックアップ画面の状態 */
data class BackupUiState(
    /** 書き出し中 */
    val isExporting: Boolean = false,
    /** 読み込み中 */
    val isImporting: Boolean = false,
    /** 取り込み前の確認待ち */
    val pendingImport: BackupData? = null,
    /** 完了メッセージ */
    val message: UserMessage? = null,
    /** 取り込み結果 */
    val lastResult: RestoreResult? = null,
    /** エラー */
    val error: UserMessage? = null,
    /**
     * エラーダイアログの見出し。
     *
     * 読み込みの失敗と、取り込み途中の失敗では意味が違うため分ける。
     * 取り込み途中の失敗を「読み込めませんでした」と出すと、
     * 「何も反映されていない」と誤解させる。
     */
    val errorTitle: UserMessage = UserMessage.Text(R.string.backup_error_title)
)

/**
 * バックアップの書き出し・取り込み (Issue #74)。
 *
 * ファイル操作は Storage Access Framework の URI を使い、
 * アプリが保存先を勝手に決めない。
 *
 * 取り込みは「読む → 確認 → 反映」の 3 段階に分ける。
 * 読み込みに失敗した時点では DB も設定も変えない（確認前に書き換えない）。
 */
class BackupViewModel(
    private val backupRepository: BackupRepository,
    private val appVersionName: String,
    /** 取り込むファイルの上限。既定は [MAX_IMPORT_BYTES]（テストで小さくできる） */
    private val maxImportBytes: Long = MAX_IMPORT_BYTES,
    /** ファイル入出力のディスパッチャ（テスト差し替え用） */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** JSON 変換のディスパッチャ（テスト差し替え用） */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /**
     * 書き出し状況の記録先 (Issue #108)。null なら記録しない（テストの後方互換）。
     *
     * 書き出しに成功した時点で「最終書き出し日時」を更新し、変更フラグを下ろす。
     */
    private val backupStatusStore: BackupStatusStore? = null,
    /** 現在時刻 (テスト差し替え用) */
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    /**
     * 自動書き出しの設定 (Issue #191)。null なら自動書き出しの節を表示しない。
     */
    private val autoExportStore: AutoExportStore? = null,
    /**
     * 自動書き出しの実行 (Issue #191)。
     *
     * 設定を変えた直後に一度だけ実行を試みるために使う。
     * 実際の書き込みは IO 側で行うため、画面は待たされない。
     */
    private val autoExportCoordinator: AutoExportCoordinator? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(BackupUiState())
    val uiState: StateFlow<BackupUiState> = _uiState.asStateFlow()

    /** 書き出し用の既定ファイル名 */
    fun suggestedFileName(): String = backupRepository.defaultFileName()

    /**
     * 自動バックアップ（OS 経由）の控えの状態 (Issue #151)。
     *
     * 実クラウドの実行時刻は OS が決めるため、アプリが保証できるのは
     * 「控えがいつ作られたか」まで。null なら表示しない。
     */
    fun autoBackupLabel(
        autoBackupStore: com.tonbiattack.fastestpictureviewer.data.AutoBackupStore?
    ): UserMessage? {
        val store = autoBackupStore ?: return null
        if (!store.exists()) return UserMessage.Text(R.string.backup_auto_missing)
        val sizeKb = (store.sizeBytes() / 1024).toInt()
        val savedAt = runCatching {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(java.util.Date(store.file.lastModified()))
        }.getOrNull()
        // 更新日時が取れないときは、その旨を別の文言で伝える (Issue #175)
        return if (savedAt == null) {
            UserMessage.Text(R.string.backup_auto_status_unknown, sizeKb)
        } else {
            UserMessage.Text(R.string.backup_auto_status, sizeKb, savedAt)
        }
    }

    /**
     * 最終書き出し日時の表示 (Issue #108)。
     *
     * 一度も書き出していない場合は「まだ書き出していません」と明示する。
     * 書き出し状況を記録していない場合 (null) は null を返し、画面は何も出さない。
     */
    fun lastExportedLabel(): UserMessage? {
        val status = backupStatusStore?.status?.value ?: return null
        if (!status.hasExported) return UserMessage.Text(R.string.backup_never_exported)
        return runCatching {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(java.util.Date(status.lastExportedAtSec * 1000))
        }.getOrNull()?.let { UserMessage.Text(R.string.backup_last_export, it) }
    }

    /**
     * 自動書き出しの状態 (Issue #191)。null なら画面に節を出さない。
     */
    val autoExportState: StateFlow<AutoExportState>? get() = autoExportStore?.state

    /**
     * 保存先フォルダを設定する (Issue #191)。
     *
     * 選んだ時点で自動書き出しを有効にし、条件を満たせばすぐ 1 回書き出す。
     * 保存先が使えない場合は Coordinator が一度だけ知らせて自動書き出しを止める。
     */
    fun setAutoExportDestination(uri: String, name: String?) {
        val store = autoExportStore ?: return
        store.setDestination(uri, name)
        store.setEnabled(true)
        autoExportCoordinator?.scheduleCheck(viewModelScope)
    }

    /** 自動書き出しの有効/無効を切り替える (Issue #191) */
    fun setAutoExportEnabled(enabled: Boolean) {
        autoExportStore?.setEnabled(enabled)
        if (enabled) autoExportCoordinator?.scheduleCheck(viewModelScope)
    }

    /** 保存先フォルダの設定を解除する (Issue #191) */
    fun clearAutoExportDestination() {
        autoExportStore?.clearDestination()
    }

    /** 現在のデータを JSON にして [output] へ書く */
    fun export(output: OutputStream) {        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, error = null, message = null) }
            try {
                val data = withContext(ioDispatcher) {
                    backupRepository.collect(appVersionName)
                }
                val json = withContext(computeDispatcher) { BackupJson.encode(data) }
                withContext(ioDispatcher) {
                    output.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                val summary = data.summary
                // 書き出しに成功した時点で記録する (Issue #108)。
                // 失敗時は更新しないため、リマインドは出続ける
                backupStatusStore?.markExported(nowSeconds())
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        message = UserMessage.Text(
                            R.string.backup_export_done,
                            summary.tags,
                            summary.folderTags,
                            summary.favoriteFolders + summary.favoriteImages,
                            summary.excludedFolders
                        )
                    )
                }
            } catch (e: CancellationException) {
                // キャンセルは握りつぶさずに伝播させる
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        error = UserMessage.Text(R.string.backup_import_io_failure)
                    )
                }
            }
        }
    }

    /**
     * 選ばれたファイルを読み、確認待ちにする（まだ書き換えない）。
     *
     * - 上限 [maxImportBytes] を超えるファイルは読み切らずに拒否する
     * - 壊れた JSON・読み取り失敗でも DB と設定には触れない
     * - [input] は成功・失敗・キャンセルのいずれでも必ず閉じる
     */
    fun prepareImport(input: InputStream) {
        // launch の前に同期的に更新し、連打で二重に走らないようにする
        _uiState.update {
            it.copy(
                isImporting = true,
                error = null,
                errorTitle = UserMessage.Text(R.string.backup_error_title),
                message = null
            )
        }
        val job = viewModelScope.launch {
            try {
                val text = withContext(ioDispatcher) { readTextLimited(input, maxImportBytes) }
                val data = withContext(computeDispatcher) { BackupJson.decode(text) }
                _uiState.update { it.copy(isImporting = false, pendingImport = data) }
            } catch (e: CancellationException) {
                // キャンセルは握りつぶさずに伝播させる
                throw e
            } catch (e: ImportTooLarge) {
                _uiState.update { it.copy(isImporting = false, error = tooLargeMessage(e.limitBytes)) }
            } catch (e: BackupError) {
                _uiState.update { it.copy(isImporting = false, error = messageOf(e)) }
            } catch (e: IOException) {
                // 例外の詳細には URI やパスが入りうるため、画面には出さない
                _uiState.update {
                    it.copy(isImporting = false, error = UserMessage.Text(R.string.backup_import_io_failure))
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(isImporting = false, error = UserMessage.Text(R.string.backup_import_invalid))
                }
            } finally {
                runCatching { input.close() }
            }
        }
        // コルーチンが開始前にキャンセルされると上の finally は走らない。
        // ジョブの完了（キャンセル含む）で必ず閉じる。二重 close は無害。
        job.invokeOnCompletion { runCatching { input.close() } }
    }

    /**
     * 選ばれたファイルを開けなかったことを伝える。
     *
     * URI が null（ファイル選択のキャンセル）は呼び出し側で無視し、ここには来ない。
     * 何も起きないと利用者が状況を判断できないため、必ず理由を出す。
     */
    fun onOpenFailed() {
        _uiState.update {
            it.copy(
                isImporting = false,
                errorTitle = UserMessage.Text(R.string.backup_error_title),
                error = UserMessage.Text(R.string.backup_open_failed)
            )
        }
    }

    /** 確認後に取り込む */
    fun confirmImport() {
        val data = _uiState.value.pendingImport ?: return
        // launch の前に同期的に消す。連打しても 2 回目は上の return で止まる
        _uiState.update {
            it.copy(
                isImporting = true,
                pendingImport = null,
                error = null,
                errorTitle = UserMessage.Text(R.string.backup_error_title)
            )
        }
        viewModelScope.launch {
            try {
                val result = withContext(ioDispatcher) { backupRepository.restore(data) }
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        lastResult = result,
                        message = buildResultMessage(result)
                    )
                }
            } catch (e: CancellationException) {
                // キャンセルは握りつぶさずに伝播させる
                throw e
            } catch (e: Exception) {
                // restore は DB と SharedPreferences をまたぐ単一トランザクションではない。
                // 途中で失敗すると一部だけ反映されている可能性があるため、必ずそう伝える。
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        error = UserMessage.Text(R.string.backup_import_partial_failure),
                        errorTitle = UserMessage.Text(R.string.backup_partial_title)
                    )
                }
            }
        }
    }

    /** 取り込みを中止する */
    fun cancelImport() {
        _uiState.update { it.copy(pendingImport = null) }
    }

    /** メッセージを閉じる */
    fun clearMessage() {
        _uiState.update {
            it.copy(
                message = null,
                error = null,
                errorTitle = UserMessage.Text(R.string.backup_error_title)
            )
        }
    }

    private fun buildResultMessage(result: RestoreResult): UserMessage {
        val lines = mutableListOf<UserMessage>()
        lines += UserMessage.Text(R.string.backup_result_tags, result.tagsCreated, result.tagsReused)
        if (result.folderTagsAdded > 0) {
            lines += UserMessage.Text(R.string.backup_result_folder_tags, result.folderTagsAdded)
        }
        if (result.favoriteFoldersAdded > 0) {
            lines += UserMessage.Text(R.string.backup_result_favorite_folders, result.favoriteFoldersAdded)
        }
        if (result.favoriteImagesAdded > 0) {
            lines += UserMessage.Text(R.string.backup_result_favorite_images, result.favoriteImagesAdded)
        }
        if (result.excludedFoldersAdded > 0) {
            lines += UserMessage.Text(R.string.backup_result_excluded, result.excludedFoldersAdded)
        }
        if (result.skippedFolderTags > 0) {
            lines += UserMessage.Text(R.string.backup_result_skipped, result.skippedFolderTags)
        }
        if (lines.size == 1 && !result.hasChanges) {
            lines += UserMessage.Text(R.string.backup_result_no_change)
        }
        // 1 行 1 項目として改行で並べる
        return UserMessage.Group(lines, "\n")
    }

    /** 取り込み時の例外を、利用者向けの文言に変換する (Issue #175) */
    private fun messageOf(error: BackupError): UserMessage = when (error) {
        is BackupError.NewerVersion -> UserMessage.Text(R.string.backup_error_newer_version, error.found)
        is BackupError.UnsupportedFormat,
        is BackupError.InvalidJson,
        is BackupError.MissingField -> UserMessage.Text(R.string.backup_import_invalid)
        is BackupError.IoFailure -> UserMessage.Text(R.string.backup_import_io_failure)
    }

    /** 確認ダイアログ表示用の集計 */
    fun summaryOf(data: BackupData): BackupSummary = data.summary

    /**
     * 確認ダイアログ表示用のバックアップ日時。
     *
     * **JSON に書かれている文字列をそのまま出す。** 日時として解釈し直さない。
     * 理由:
     * - 書き出し側はローカル時刻に `Z` を付けている（UTC 表記ではない）。パースすると
     *   端末のタイムゾーン次第で数時間ずれ、実際より新しい/古いバックアップに見える
     * - `SimpleDateFormat` は既定で lenient のため、不正な文字列を別の日時として
     *   解釈してしまうことがある
     *
     * 空の場合は「不明」と明示する（version だけの JSON でも復元できてしまうため、
     * いつのバックアップか分からないことを隠さない）。長すぎる値は切り詰める。
     */
    fun exportedAtLabel(data: BackupData): String? {
        val raw = data.exportedAt.trim()
        // 空なら「いつか分からない」を意味する null を返し、画面側で不明と表示する
        if (raw.isEmpty()) return null
        if (raw.length <= MAX_EXPORTED_AT_CHARS) return raw
        return raw.take(MAX_EXPORTED_AT_CHARS) + "…"
    }

    /**
     * 確認ダイアログ表示用の表示設定の説明。
     *
     * 取り込みで**上書きされる**値そのものを出す。利用者が結果を確認できるようにする。
     */
    fun settingsLabel(settings: BackupSettings): UserMessage {
        val folderLine = when (settings.sortMode) {
            FolderSortMode.RECENT.name ->
                UserMessage.Text(R.string.backup_settings_folder_recent, settings.folderColumns)
            else -> UserMessage.Text(R.string.backup_settings_folder_latest, settings.folderColumns)
        }
        val resumeLine = if (settings.showResumeCard) {
            UserMessage.Text(R.string.backup_settings_resume_shown)
        } else {
            UserMessage.Text(R.string.backup_settings_resume_hidden)
        }
        return UserMessage.Group(
            listOf(
                folderLine,
                UserMessage.Text(
                    R.string.backup_settings_images,
                    settings.imageColumnsPortrait,
                    settings.imageColumnsLandscape
                ),
                resumeLine
            ),
            "\n"
        )
    }

    /**
     * [input] を最大 [maxBytes] まで読み、UTF-8 の文字列にする。
     *
     * 上限を超えた時点で [ImportTooLarge] を投げ、残りは読まない。
     * ストリームの close は呼び出し側の責務にする（全経路で閉じるため）。
     */
    private fun readTextLimited(input: InputStream, maxBytes: Long): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw ImportTooLarge(maxBytes)
            out.write(buffer, 0, read)
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    /** 上限超過を利用者に分かる文言にする */
    private fun tooLargeMessage(limitBytes: Long): UserMessage {
        val mib = limitBytes.toDouble() / (1024.0 * 1024.0)
        return if (mib >= 1.0) {
            // MiB 表記は言語に依らない単位なので、数値だけを差し込む
            UserMessage.Text(R.string.backup_too_large_mib, String.format(Locale.US, "%.0fMiB", mib))
        } else {
            UserMessage.Text(R.string.backup_too_large_bytes, limitBytes)
        }
    }

    companion object {
        /** 取り込みを許可するファイルサイズの上限 (16MiB) */
        const val MAX_IMPORT_BYTES: Long = 16L * 1024 * 1024

        /** 読み込み時のバッファサイズ */
        private const val READ_BUFFER_BYTES = 8 * 1024

        /** 画面に出す日時の最大文字数（異常に長い値をそのまま出さない） */
        private const val MAX_EXPORTED_AT_CHARS = 40

        /**
         * 取り込み途中で失敗したときの文言。
         *
         * [BackupRepository.restore] は DB と SharedPreferences をまたぐ単一トランザクションでは
         * ないため、失敗しても完全には巻き戻せない。一部だけ反映された可能性を必ず伝える。
         */
        // 開発者向けのログ用文言。利用者には文字列リソースで案内する (Issue #175)
        private const val IMPORT_PARTIAL_FAILURE_MESSAGE =
            "Import failed partway through. Some tags, favorites, excluded folders, or " +
                "display settings may have been applied."
    }
}

/** 取り込みファイルが上限を超えたことを表す内部例外 */
private class ImportTooLarge(val limitBytes: Long) : Exception()
