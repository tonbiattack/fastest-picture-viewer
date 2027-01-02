package com.tonbiattack.fastestpictureviewer.ui.navigation

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/** ビューアから見た前後のフォルダ (Issue #57) */
data class AdjacentFolders(
    val previous: String?,
    val next: String?
) {
    val hasPrevious: Boolean get() = previous != null
    val hasNext: Boolean get() = next != null
    val hasAny: Boolean get() = hasPrevious || hasNext

    companion object {
        val NONE = AdjacentFolders(previous = null, next = null)
    }
}

/**
 * フォルダ一覧に現在表示されているフォルダの並びを共有する (Issue #57)。
 *
 * ビューアから前後のフォルダへ移動するとき、一覧で適用中の並び順・検索・
 * お気に入り・タグ絞り込みの結果をそのまま引き継ぐために使う。
 * 一覧を離れても直近の並びを保持し、保存先を渡した場合はプロセス終了後も復元する。
 */
class FolderSequenceStore(
    private val persistence: FolderSequencePersistence? = null
) {

    private val _folderKeys = MutableStateFlow(persistence?.load() ?: emptyList())

    /** 現在表示中のフォルダキー (一覧と同じ順序) */
    val folderKeys: StateFlow<List<String>> = _folderKeys.asStateFlow()

    /** 一覧の表示結果を記録する。同じ内容なら再発行しない */
    fun update(keys: List<String>) {
        if (_folderKeys.value == keys) return
        _folderKeys.value = keys
        // 起動直後の空一覧で、前回保存した並びを消さない
        if (keys.isNotEmpty()) {
            persistence?.save(keys)
        }
    }

    /**
     * [folderKey] の前後のフォルダを返す。
     * 対象が見つからない場合 (絞り込みで消えた・削除された等) は両方 null。
     */
    fun neighborsOf(folderKey: String): AdjacentFolders {
        val keys = _folderKeys.value
        val index = keys.indexOf(folderKey)
        if (index < 0) return AdjacentFolders.NONE
        return AdjacentFolders(
            previous = keys.getOrNull(index - 1),
            next = keys.getOrNull(index + 1)
        )
    }
}

/** フォルダ並びの保存先。テストで差し替えられるよう抽象化する */
interface FolderSequencePersistence {
    fun load(): List<String>
    fun save(keys: List<String>)
}

/** SharedPreferences にフォルダ並びを JSON で保存する */
class SharedPreferencesFolderSequencePersistence(context: Context) : FolderSequencePersistence {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): List<String> {
        val raw = prefs.getString(KEY_FOLDERS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { index -> array.getString(index) }
        }.getOrDefault(emptyList())
    }

    override fun save(keys: List<String>) {
        prefs.edit { putString(KEY_FOLDERS, JSONArray(keys).toString()) }
    }

    private companion object {
        const val PREFS_NAME = "folder_sequence"
        const val KEY_FOLDERS = "folder_keys"
    }
}
