package com.tonbiattack.fastestpictureviewer.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 自動書き出しの設定と結果 (Issue #191)。
 *
 * 保存するのは「保存先フォルダ・有効/無効・最終実行日時・最終エラー日時」だけ。
 * 起動時に読むのは SharedPreferences の数値と文字列だけで、DB も MediaStore も触らない。
 * 本アプリの最優先方針（起動・復帰・スクロールを待たせない）を守るための最小構成。
 */
data class AutoExportState(
    /** SAF で選んだ保存先フォルダの URI 文字列。null なら未設定 */
    val destinationUri: String? = null,
    /** 保存先フォルダの表示名（画面に出す用）。取れなかった場合は null */
    val destinationName: String? = null,
    /** 自動書き出しが有効か */
    val enabled: Boolean = false,
    /** 最後に自動書き出しへ成功した日時 (エポック秒)。0 は一度も成功していない */
    val lastExportedAtSec: Long = 0L,
    /**
     * 最後に自動書き出しへ失敗した日時 (エポック秒)。0 は失敗していない。
     *
     * 失敗した時点で自動書き出しは停止する（[AutoExportStore.markError]）。
     * 画面はこの値を使って「なぜ止まったか」を伝える。
     */
    val lastErrorAtSec: Long = 0L
) {
    /** 保存先が設定されているか */
    val hasDestination: Boolean get() = !destinationUri.isNullOrBlank()

    /** 一度でも自動書き出しに成功したか */
    val hasExported: Boolean get() = lastExportedAtSec > 0L

    /** 失敗して停止した状態か */
    val hasError: Boolean get() = lastErrorAtSec > 0L
}

/** 自動書き出しの設定の保存先 */
interface AutoExportStore {

    /** 現在の設定。画面と起動時の判定で購読する */
    val state: StateFlow<AutoExportState>

    /**
     * 保存先フォルダを設定する。
     *
     * @param uri SAF で得たツリー URI の文字列
     * @param name 画面に出すフォルダ名（取れなければ null）
     */
    fun setDestination(uri: String, name: String?)

    /** 保存先を解除する。自動書き出しも同時に無効化する */
    fun clearDestination()

    /**
     * 有効/無効を切り替える。
     *
     * 有効にしたときは過去の失敗記録を消す。利用者が「もう一度試す」意思を示したため、
     * 次に失敗したら改めて一度だけ知らせる。
     */
    fun setEnabled(enabled: Boolean)

    /** 自動書き出しに成功したことを記録する。失敗記録も消す */
    fun markExported(atSec: Long)

    /**
     * 自動書き出しに失敗したことを記録し、自動書き出しを止める。
     *
     * @return この失敗を「初めて」記録した場合 true（通知を一度だけ出すための判定）
     */
    fun markError(atSec: Long): Boolean
}

/**
 * SharedPreferences による実装。
 *
 * 書き込みは設定変更と自動書き出しの実行時だけ。閲覧操作のたびには呼ばない。
 */
class SharedPreferencesAutoExportStore(context: Context) : AutoExportStore {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadFromPrefs())
    override val state: StateFlow<AutoExportState> = _state.asStateFlow()

    override fun setDestination(uri: String, name: String?) {
        val next = _state.value.copy(
            destinationUri = uri.ifBlank { null },
            destinationName = name?.takeIf { it.isNotBlank() }
        )
        prefs.edit {
            putString(KEY_DESTINATION_URI, next.destinationUri)
            putString(KEY_DESTINATION_NAME, next.destinationName)
        }
        _state.value = next
    }

    override fun clearDestination() {
        val next = _state.value.copy(
            destinationUri = null,
            destinationName = null,
            enabled = false
        )
        prefs.edit {
            putString(KEY_DESTINATION_URI, null)
            putString(KEY_DESTINATION_NAME, null)
            putBoolean(KEY_ENABLED, false)
        }
        _state.value = next
    }

    override fun setEnabled(enabled: Boolean) {
        // 保存先が無いのに有効化しても何もできないため、要求をそのままは受け付けない
        val normalized = enabled && _state.value.hasDestination
        val next = _state.value.copy(
            enabled = normalized,
            // 有効化は「もう一度試す」意思。失敗記録を消して、次回失敗時にまた知らせる
            lastErrorAtSec = if (normalized) 0L else _state.value.lastErrorAtSec
        )
        prefs.edit {
            putBoolean(KEY_ENABLED, next.enabled)
            if (normalized) putLong(KEY_LAST_ERROR, 0L)
        }
        _state.value = next
    }

    override fun markExported(atSec: Long) {
        val next = _state.value.copy(
            lastExportedAtSec = atSec.coerceAtLeast(0L),
            lastErrorAtSec = 0L
        )
        prefs.edit {
            putLong(KEY_LAST_EXPORTED, next.lastExportedAtSec)
            putLong(KEY_LAST_ERROR, 0L)
        }
        _state.value = next
    }

    override fun markError(atSec: Long): Boolean {
        val first = !_state.value.hasError
        val next = _state.value.copy(
            lastErrorAtSec = atSec.coerceAtLeast(1L),
            // 保存先が使えないまま再試行を繰り返さない。利用者が有効化し直すまで止める
            enabled = false
        )
        prefs.edit {
            putLong(KEY_LAST_ERROR, next.lastErrorAtSec)
            putBoolean(KEY_ENABLED, false)
        }
        _state.value = next
        return first
    }

    private fun loadFromPrefs(): AutoExportState = AutoExportState(
        destinationUri = prefs.getString(KEY_DESTINATION_URI, null)?.takeIf { it.isNotBlank() },
        destinationName = prefs.getString(KEY_DESTINATION_NAME, null)?.takeIf { it.isNotBlank() },
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        lastExportedAtSec = prefs.getLong(KEY_LAST_EXPORTED, 0L).coerceAtLeast(0L),
        lastErrorAtSec = prefs.getLong(KEY_LAST_ERROR, 0L).coerceAtLeast(0L)
    )

    private companion object {
        const val PREFS_NAME = "auto_export"
        const val KEY_DESTINATION_URI = "destinationUri"
        const val KEY_DESTINATION_NAME = "destinationName"
        const val KEY_ENABLED = "enabled"
        const val KEY_LAST_EXPORTED = "lastExportedAtSec"
        const val KEY_LAST_ERROR = "lastErrorAtSec"
    }
}
