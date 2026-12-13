package com.tonbiattack.fastestpictureviewer.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 自動書き出しを見送った理由 (Issue #191) */
enum class AutoExportSkipReason {
    /** 自動書き出しが無効 */
    DISABLED,

    /** 保存先フォルダが未設定 */
    NO_DESTINATION,

    /** 前回の書き出しから変更が無い */
    NOTHING_TO_EXPORT,

    /** 前回の書き出しから一定時間が経っていない */
    TOO_SOON
}

/** 自動書き出しに失敗した理由 */
enum class AutoExportFailure {
    /** 保存先が使えない（SD 取り外し・権限失効・フォルダ削除） */
    DESTINATION_UNAVAILABLE,

    /** 保存先は見えるが書き込めない・データを作れない */
    WRITE_FAILED
}

/** 自動書き出しの実行結果 */
sealed interface AutoExportOutcome {
    /** 書き出した */
    data class Exported(val fileName: String, val deletedCount: Int) : AutoExportOutcome

    /** 条件を満たさず見送った */
    data class Skipped(val reason: AutoExportSkipReason) : AutoExportOutcome

    /** 失敗して停止した */
    data class Failed(val reason: AutoExportFailure) : AutoExportOutcome
}

/**
 * 自動書き出しを行うかどうかの判断 (Issue #191)。
 *
 * 判断だけを純粋な関数に切り出し、実機が無くても条件を固定してテストできるようにする。
 */
object AutoExportPolicy {

    /**
     * 見送る理由を返す。null なら実行してよい。
     *
     * 順序には意味がある:
     * 1. 無効なら何もしない
     * 2. 保存先が無ければ何もしない
     * 3. 前回から間もないなら見送る（書き込み回数を抑える）
     * 4. 変更が無ければ見送る（同じ内容を書き続けない）
     */
    fun skipReason(
        state: AutoExportState,
        hasChanges: Boolean,
        nowSec: Long,
        intervalSec: Long
    ): AutoExportSkipReason? {
        if (!state.enabled) return AutoExportSkipReason.DISABLED
        if (!state.hasDestination) return AutoExportSkipReason.NO_DESTINATION
        if (state.hasExported) {
            val elapsed = nowSec - state.lastExportedAtSec
            // 時計が巻き戻った場合も「間もない」とみなし、書き込みを繰り返さない
            if (elapsed < intervalSec) return AutoExportSkipReason.TOO_SOON
            if (!hasChanges) return AutoExportSkipReason.NOTHING_TO_EXPORT
        }
        return null
    }
}

/** 自動書き出しのファイル名 (Issue #191) */
object AutoExportNaming {

    /** 例: pictobi-backup-20261214-012345.json（秒まで入れて同名を作らない） */
    fun fileName(epochSec: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(epochSec * 1000))
        return "${SafAutoExportDirectory.FILE_PREFIX}$stamp.json"
    }
}

/**
 * 世代管理の判断 (Issue #191)。
 *
 * ファイル名に日時が入っているため、名前の降順が新しい順になる。
 * 更新日時に頼らないのは、SAF の実装によっては更新日時が 0 で返るため。
 */
object AutoExportRetention {

    /** 残す件数を超えたファイル名を返す（新しい順に [retention] 件を残す） */
    fun namesToDelete(files: List<AutoExportFile>, retention: Int): List<String> {
        val keep = retention.coerceAtLeast(1)
        // 保存先は利用者が選んだフォルダなので、本アプリの控え以外は絶対に消さない
        return files
            .filter { SafAutoExportDirectory.isBackupFileName(it.name) }
            .sortedByDescending { it.name }
            .drop(keep)
            .map { it.name }
    }
}

/**
 * 自動書き出しの実行 (Issue #191)。
 *
 * 設計方針:
 * - **画面をブロックしない。** 呼び出し側は [scheduleCheck] で投げっぱなしにし、
 *   実際の DB 読み出し・JSON 化・SAF 書き込みは IO ディスパッチャで行う
 * - **既存のバックアップを壊さない。** 新しいファイルを作ってから古いものを整理する。
 *   途中で失敗したら、書いた途中のファイルだけを消す
 * - **失敗したら一度だけ知らせて止める。** 保存先が使えないまま再試行を繰り返さない
 */
class AutoExportCoordinator(
    private val store: AutoExportStore,
    private val source: BackupDataSource,
    private val directoryFactory: (String) -> AutoExportDirectory?,
    private val appVersionName: () -> String,
    /** 書き出し成功時に「最終書き出し」を共有する (Issue #108) */
    private val backupStatusStore: BackupStatusStore? = null,
    /** 失敗を一度だけ知らせる。実機以外では差し替える */
    private val notifier: AutoExportNotifier = AutoExportNotifier.None,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    /** 書き出しの最短間隔。既定は 1 日 */
    private val intervalSec: Long = DEFAULT_INTERVAL_SEC,
    /** 残す世代数 */
    private val retentionCount: Int = DEFAULT_RETENTION,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    /**
     * 条件を満たしていれば自動書き出しを行う。呼び出し側を待たせない。
     *
     * 起動時・設定変更時に呼ぶ。条件を満たさないときは何もせずに戻る。
     */
    fun scheduleCheck(scope: CoroutineScope) {
        scope.launch { runIfDue() }
    }

    /** 条件を判断して、必要なら自動書き出しを行う。例外は投げない */
    suspend fun runIfDue(): AutoExportOutcome = withContext(ioDispatcher) {
        val state = store.state.value
        val hasChanges = backupStatusStore?.status?.value?.hasChangesSinceExport ?: true
        val now = nowSeconds()

        AutoExportPolicy.skipReason(state, hasChanges, now, intervalSec)?.let {
            return@withContext AutoExportOutcome.Skipped(it)
        }

        val directory = state.destinationUri
            ?.let { uri -> runCatching { directoryFactory(uri) }.getOrNull() }
        if (directory == null || !runCatching { directory.isWritable() }.getOrDefault(false)) {
            return@withContext fail(atSec = now, reason = AutoExportFailure.DESTINATION_UNAVAILABLE)
        }

        try {
            val json = BackupJson.encode(source.collect(appVersionName()))
            val fileName = AutoExportNaming.fileName(now)
            directory.writeBackup(fileName, json)

            // 書き出しに成功してから世代を整理する。失敗時は何も消さない
            val deleted = prune(directory)
            store.markExported(now)
            backupStatusStore?.markExported(now)
            android.util.Log.i(
                "AutoExport",
                "exported $fileName (deleted=$deleted)"
            )
            AutoExportOutcome.Exported(fileName, deleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 例外の詳細（URI・パス）はログにも画面にも出さない
            android.util.Log.e("AutoExport", "export failed: ${e.javaClass.simpleName}")
            fail(atSec = now, reason = AutoExportFailure.WRITE_FAILED)
        }
    }

    /** 直近 [retentionCount] 件より古いファイルを消す。消した件数を返す */
    private fun prune(directory: AutoExportDirectory): Int {
        val existing = runCatching { directory.listBackups() }.getOrDefault(emptyList())
        val targets = AutoExportRetention.namesToDelete(existing, retentionCount)
        targets.forEach { directory.delete(it) }
        return targets.size
    }

    /** 失敗を記録し、初回だけ知らせる */
    private fun fail(atSec: Long, reason: AutoExportFailure): AutoExportOutcome {
        val first = store.markError(atSec)
        if (first) {
            runCatching { notifier.notifyFailure() }
                .onFailure { android.util.Log.w("AutoExport", "notification failed") }
        }
        return AutoExportOutcome.Failed(reason)
    }

    companion object {
        /** 1 日 1 回まで */
        const val DEFAULT_INTERVAL_SEC: Long = 24L * 60 * 60

        /** 残す世代数 */
        const val DEFAULT_RETENTION: Int = 5
    }
}
