package com.tonbiattack.fastestpictureviewer.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 保存先フォルダへの自動書き出し (Issue #191)。
 *
 * 判断（[AutoExportPolicy]）・ファイル名（[AutoExportNaming]）・世代整理（[AutoExportRetention]）は
 * 純粋な関数として固定し、実行（[AutoExportCoordinator]）は差し替えで実機無しに検証する。
 * org.json は Android 実装に依存するため Robolectric 上で実行する。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AutoExportTest {

    // ---- 差し替え用の実装 ----

    /** メモリ上の設定 */
    private class FakeStore(initial: AutoExportState = AutoExportState()) : AutoExportStore {
        private val _state = MutableStateFlow(initial)
        override val state: StateFlow<AutoExportState> = _state

        override fun setDestination(uri: String, name: String?) {
            _state.value = _state.value.copy(destinationUri = uri, destinationName = name)
        }

        override fun clearDestination() {
            _state.value = _state.value.copy(destinationUri = null, destinationName = null, enabled = false)
        }

        override fun setEnabled(enabled: Boolean) {
            _state.value = _state.value.copy(
                enabled = enabled && _state.value.hasDestination,
                lastErrorAtSec = if (enabled) 0L else _state.value.lastErrorAtSec
            )
        }

        override fun markExported(atSec: Long) {
            _state.value = _state.value.copy(lastExportedAtSec = atSec, lastErrorAtSec = 0L)
        }

        override fun markError(atSec: Long): Boolean {
            val first = !_state.value.hasError
            _state.value = _state.value.copy(lastErrorAtSec = atSec, enabled = false)
            return first
        }
    }

    /** メモリ上のフォルダ */
    private class FakeDirectory(
        var writable: Boolean = true,
        /** 書き込み時に例外を投げる */
        var failWrite: Boolean = false
    ) : AutoExportDirectory {
        val files = linkedMapOf<String, String>()
        val deleted = mutableListOf<String>()
        var writeCount = 0

        override fun isWritable(): Boolean = writable

        override fun listBackups(): List<AutoExportFile> =
            files.keys.map { AutoExportFile(it) }

        override fun writeBackup(fileName: String, json: String) {
            writeCount++
            if (failWrite) throw IllegalStateException("disk full")
            files[fileName] = json
        }

        override fun delete(fileName: String) {
            deleted += fileName
            files.remove(fileName)
        }
    }

    /** バックアップの内容を固定したデータソース */
    private class FakeSource(var data: BackupData = emptyBackup()) : BackupDataSource {
        override suspend fun collect(appVersionName: String): BackupData =
            data.copy(appVersionName = appVersionName)

        override suspend fun restore(data: BackupData): RestoreResult =
            error("restore は自動書き出しでは使わない")
    }

    /** 書き出し状況の記録先 */
    private class FakeStatusStore : BackupStatusStore {
        private val _status = MutableStateFlow(BackupStatus(hasChangesSinceExport = true))
        override val status: StateFlow<BackupStatus> = _status

        var exportedAt: Long = 0L
        override fun markExported(atSec: Long) {
            exportedAt = atSec
            _status.value = _status.value.copy(lastExportedAtSec = atSec, hasChangesSinceExport = false)
        }

        override fun markChanged() {
            _status.value = _status.value.copy(hasChangesSinceExport = true)
        }

        override fun snooze(untilSec: Long) {
            _status.value = _status.value.copy(snoozedUntilSec = untilSec)
        }
    }

    /** 通知の呼び出し回数を数える */
    private class RecordingNotifier : AutoExportNotifier {
        var count = 0
        override fun notifyFailure() {
            count++
        }
    }

    private fun enabledState(lastExportedSec: Long = 0L) = AutoExportState(
        destinationUri = "content://test/tree/backup",
        destinationName = "バックアップ",
        enabled = true,
        lastExportedAtSec = lastExportedSec
    )

    // ---- 判断 (AutoExportPolicy) ----

    @Test
    fun `無効なら何もしない`() {
        val reason = AutoExportPolicy.skipReason(
            state = AutoExportState(destinationUri = "content://x", enabled = false),
            hasChanges = true,
            nowSec = 100_000,
            intervalSec = 86_400
        )
        assertEquals(AutoExportSkipReason.DISABLED, reason)
    }

    @Test
    fun `保存先が無ければ何もしない`() {
        val reason = AutoExportPolicy.skipReason(
            state = AutoExportState(destinationUri = null, enabled = true),
            hasChanges = true,
            nowSec = 100_000,
            intervalSec = 86_400
        )
        assertEquals(AutoExportSkipReason.NO_DESTINATION, reason)
    }

    @Test
    fun `前回から間もなければ見送る`() {
        val reason = AutoExportPolicy.skipReason(
            state = enabledState(lastExportedSec = 100_000),
            hasChanges = true,
            nowSec = 100_000 + 60,
            intervalSec = 86_400
        )
        assertEquals(AutoExportSkipReason.TOO_SOON, reason)
    }

    @Test
    fun `時計が巻き戻っても見送る`() {
        val reason = AutoExportPolicy.skipReason(
            state = enabledState(lastExportedSec = 200_000),
            hasChanges = true,
            nowSec = 100_000,
            intervalSec = 86_400
        )
        assertEquals(AutoExportSkipReason.TOO_SOON, reason)
    }

    @Test
    fun `間隔が経っていても変更が無ければ見送る`() {
        val reason = AutoExportPolicy.skipReason(
            state = enabledState(lastExportedSec = 100_000),
            hasChanges = false,
            nowSec = 100_000 + 86_400,
            intervalSec = 86_400
        )
        assertEquals(AutoExportSkipReason.NOTHING_TO_EXPORT, reason)
    }

    @Test
    fun `初回は変更が無くても書き出す`() {
        val reason = AutoExportPolicy.skipReason(
            state = enabledState(lastExportedSec = 0L),
            hasChanges = false,
            nowSec = 100_000,
            intervalSec = 86_400
        )
        assertNull(reason)
    }

    // ---- ファイル名 (AutoExportNaming) ----

    @Test
    fun `ファイル名は秒まで含み新しいほど後に並ぶ`() {
        val name = AutoExportNaming.fileName(1_797_206_400L)
        assertTrue(name, name.startsWith(SafAutoExportDirectory.FILE_PREFIX))
        assertTrue(name, name.endsWith(".json"))
        assertTrue(
            AutoExportNaming.fileName(1_797_206_400L) < AutoExportNaming.fileName(1_797_206_401L)
        )
    }

    // ---- 世代整理 (AutoExportRetention) ----

    @Test
    fun `残す件数を超えた古い世代だけを消す`() {
        val files = (1..7).map {
            AutoExportFile("pictobi-backup-2026120${it}-000000.json")
        }
        val targets = AutoExportRetention.namesToDelete(files, retention = 5)
        assertEquals(2, targets.size)
        assertTrue(targets.contains("pictobi-backup-20261201-000000.json"))
        assertTrue(targets.contains("pictobi-backup-20261202-000000.json"))
    }

    @Test
    fun `本アプリの控え以外は消さない`() {
        val files = listOf(
            AutoExportFile("pictobi-backup-20261201-000000.json"),
            AutoExportFile("pictobi-backup-20261202-000000.json"),
            AutoExportFile("思い出.jpg"),
            AutoExportFile("memo.txt")
        )
        // 控えは 2 件だけなので、3 件残す設定なら何も消さない
        val targets = AutoExportRetention.namesToDelete(files, retention = 3)
        assertTrue(targets.isEmpty())
    }

    @Test
    fun `保持件数が 0 でも 1 件は残す`() {
        val files = listOf(
            AutoExportFile("pictobi-backup-20261201-000000.json"),
            AutoExportFile("pictobi-backup-20261202-000000.json")
        )
        val targets = AutoExportRetention.namesToDelete(files, retention = 0)
        assertEquals(listOf("pictobi-backup-20261201-000000.json"), targets)
    }

    // ---- 実行 (AutoExportCoordinator) ----

    private fun coordinator(
        store: AutoExportStore,
        source: BackupDataSource = FakeSource(),
        directory: AutoExportDirectory?,
        notifier: AutoExportNotifier = AutoExportNotifier.None,
        statusStore: BackupStatusStore? = null,
        now: Long = 1_797_206_400L,
        retention: Int = 5
    ) = AutoExportCoordinator(
        store = store,
        source = source,
        directoryFactory = { directory },
        appVersionName = { "0.10.0" },
        backupStatusStore = statusStore,
        notifier = notifier,
        nowSeconds = { now },
        retentionCount = retention,
        ioDispatcher = UnconfinedTestDispatcher()
    )

    @Test
    fun `条件を満たせば書き出して最終日時を記録する`() = runTest {
        val store = FakeStore(enabledState())
        val directory = FakeDirectory()
        val notifier = RecordingNotifier()

        val outcome = coordinator(store, directory = directory, notifier = notifier).runIfDue()

        val exported = outcome as AutoExportOutcome.Exported
        assertTrue(exported.fileName, directory.files.containsKey(exported.fileName))
        assertEquals(1, directory.writeCount)
        assertTrue(store.state.value.hasExported)
        assertEquals(0, notifier.count)
    }

    @Test
    fun `共有する書き出し状況にも日時を記録する`() = runTest {
        val store = FakeStore(enabledState())
        val statusStore = FakeStatusStore()

        coordinator(store, directory = FakeDirectory(), statusStore = statusStore).runIfDue()

        assertEquals(1_797_206_400L, statusStore.exportedAt)
        assertFalse(statusStore.status.value.hasChangesSinceExport)
    }

    @Test
    fun `書き出し後に古い世代を整理する`() = runTest {
        val store = FakeStore(enabledState())
        val directory = FakeDirectory()
        repeat(6) { directory.files["pictobi-backup-2026110${it + 1}-000000.json"] = "{}" }

        val outcome = coordinator(store, directory = directory, retention = 5).runIfDue()

        val exported = outcome as AutoExportOutcome.Exported
        assertEquals(2, exported.deletedCount)
        assertEquals(2, directory.deleted.size)
        assertEquals(5, directory.files.size)
        assertTrue(directory.files.containsKey(exported.fileName))
    }

    @Test
    fun `保存先が使えなければ一度だけ知らせて止める`() = runTest {
        val store = FakeStore(enabledState())
        val notifier = RecordingNotifier()
        val directory = FakeDirectory().also { it.writable = false }

        val first = coordinator(store, directory = directory, notifier = notifier).runIfDue()
        assertEquals(AutoExportOutcome.Failed(AutoExportFailure.DESTINATION_UNAVAILABLE), first)
        assertEquals(1, notifier.count)
        assertFalse("失敗したら自動書き出しを止める", store.state.value.enabled)
        assertTrue(store.state.value.hasError)

        // 止まった後の起動では再試行しない（通知も増えない）
        val second = coordinator(store, directory = directory, notifier = notifier).runIfDue()
        assertEquals(AutoExportOutcome.Skipped(AutoExportSkipReason.DISABLED), second)
        assertEquals(1, notifier.count)
    }

    @Test
    fun `書き込みに失敗しても既存の世代は消さない`() = runTest {
        val store = FakeStore(enabledState())
        val directory = FakeDirectory().also {
            it.files["pictobi-backup-20261101-000000.json"] = "{}"
            it.failWrite = true
        }
        val notifier = RecordingNotifier()

        val outcome = coordinator(store, directory = directory, notifier = notifier).runIfDue()

        assertEquals(AutoExportOutcome.Failed(AutoExportFailure.WRITE_FAILED), outcome)
        // 既存の控えは残し、途中ファイルも残さない
        assertEquals(setOf("pictobi-backup-20261101-000000.json"), directory.files.keys)
        assertEquals(1, notifier.count)
    }

    @Test
    fun `保存先の生成に失敗しても落ちない`() = runTest {
        val store = FakeStore(enabledState())
        val notifier = RecordingNotifier()

        val outcome = coordinator(store, directory = null, notifier = notifier).runIfDue()

        assertEquals(AutoExportOutcome.Failed(AutoExportFailure.DESTINATION_UNAVAILABLE), outcome)
        assertEquals(1, notifier.count)
    }

    @Test
    fun `保存先を設定すると有効になる`() {
        val store = FakeStore()
        store.setDestination("content://test/tree/backup", "バックアップ")

        assertTrue(store.state.value.hasDestination)
        assertFalse("設定しただけでは有効にしない", store.state.value.enabled)
    }

    @Test
    fun `保存先が無いまま有効化しても有効にならない`() {
        val store = FakeStore()
        store.setEnabled(true)
        assertFalse(store.state.value.enabled)
    }

    // ---- 設定の保存 (SharedPreferencesAutoExportStore) ----

    @Test
    fun `設定は作り直しても残る`() {
        val context =
            androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val first = SharedPreferencesAutoExportStore(context)
        first.setDestination("content://test/tree/backup", "バックアップ")
        first.setEnabled(true)
        first.markExported(1_797_206_400L)

        // アプリを起動し直した状況
        val second = SharedPreferencesAutoExportStore(context)
        assertEquals("content://test/tree/backup", second.state.value.destinationUri)
        assertEquals("バックアップ", second.state.value.destinationName)
        assertTrue(second.state.value.enabled)
        assertEquals(1_797_206_400L, second.state.value.lastExportedAtSec)
    }

    @Test
    fun `失敗を記録すると止まり有効化し直すと消える`() {
        val context =
            androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SharedPreferencesAutoExportStore(context)
        store.setDestination("content://test/tree/backup", "バックアップ")
        store.setEnabled(true)

        assertTrue("最初の失敗は通知対象", store.markError(1_765_700_000L))
        assertFalse(store.state.value.enabled)
        assertFalse("2 回目以降は通知しない", store.markError(1_765_800_000L))

        store.setEnabled(true)
        assertTrue(store.state.value.enabled)
        assertFalse(store.state.value.hasError)
    }

    @Test
    fun `保存先を解除すると無効になる`() {
        val context =
            androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SharedPreferencesAutoExportStore(context)
        store.setDestination("content://test/tree/backup", "バックアップ")
        store.setEnabled(true)

        store.clearDestination()

        assertFalse(store.state.value.hasDestination)
        assertFalse(store.state.value.enabled)
    }

    private companion object {
        fun emptyBackup(): BackupData = BackupData(
            version = BackupData.CURRENT_VERSION,
            exportedAt = "2026-12-14T00:00:00Z",
            appVersionName = "0.10.0",
            tags = emptyList(),
            folderTags = emptyList(),
            favoriteFolders = emptyList(),
            favoriteImages = emptyList(),
            excludedFolders = emptyList(),
            settings = BackupSettings(
                folderColumns = 2,
                sortMode = "LATEST",
                imageColumnsPortrait = 3,
                imageColumnsLandscape = 3,
                showResumeCard = true
            )
        )
    }
}
