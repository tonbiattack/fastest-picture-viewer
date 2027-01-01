package com.tonbiattack.fastestpictureviewer.ui.favorites

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * お気に入り画面の各一覧を識別するキー。
 *
 * フォルダのスクロール位置表 (`folder_scroll_positions`) を共有するため、
 * 通常のフォルダキー (`v:Pictures/...` など) と衝突しない予約領域を使う。
 */
object FavoriteScrollKeys {

    /** 予約キーの接頭辞 */
    private const val PREFIX = "@favorites/"

    /** フォルダ別のお気に入り一覧 */
    const val FOLDERS = "${PREFIX}folders"

    /** 全件表示のお気に入り一覧 */
    const val ALL = "${PREFIX}all"

    /** フォルダを選んだときのお気に入り一覧 */
    fun folder(folderKey: String): String = "${PREFIX}folder/$folderKey"

    /** 予約キーかどうか */
    fun isReserved(key: String): Boolean = key.startsWith(PREFIX)
}

/**
 * 一覧ごとの復元情報。
 *
 * [loaded] が true になってから一度だけ位置を適用する。DB を読む前の
 * 空の状態で先頭へスクロールしてしまわないようにするためのフラグ。
 */
data class FavoriteScrollRestore(
    val loaded: Boolean = false,
    val anchorKey: String? = null,
    val fallbackIndex: Int = 0,
    val offsetPx: Int = 0
)

/** 保存待ちのスクロール位置 */
private data class ScrollSnapshot(
    val anchorKey: String?,
    val index: Int,
    val offsetPx: Int
)

/**
 * お気に入り画面のスクロール位置を読み書きする。
 *
 * 保存はスクロールが落ち着いてから (既定 500ms) 行い、画面を離れるときは
 * [flushAll] で即座に書き出す。復元設定が無効なときは読み書きしない。
 */
class FavoriteScrollCoordinator(
    private val scope: CoroutineScope,
    private val load: suspend (listKey: String) -> FavoriteScrollRestore?,
    private val save: suspend (listKey: String, anchorKey: String?, index: Int, offsetPx: Int) -> Unit,
    private val isEnabled: () -> Boolean,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS
) {

    private val _restores = MutableStateFlow<Map<String, FavoriteScrollRestore>>(emptyMap())

    /** 一覧キーごとの復元情報 */
    val restores: StateFlow<Map<String, FavoriteScrollRestore>> = _restores.asStateFlow()

    private val pending = mutableMapOf<String, ScrollSnapshot>()
    private val jobs = mutableMapOf<String, Job>()

    /** 一覧の保存位置を読み込む。読み込み済みなら何もしない */
    fun restore(listKey: String) {
        if (_restores.value[listKey]?.loaded == true) return
        scope.launch {
            val saved = if (isEnabled()) runCatching { load(listKey) }.getOrNull() else null
            _restores.update { current ->
                if (current[listKey]?.loaded == true) {
                    current
                } else {
                    current + (listKey to (saved ?: FavoriteScrollRestore(loaded = true)))
                }
            }
        }
    }

    /** スクロール位置を受け取り、落ち着いてから保存する */
    fun onScroll(listKey: String, anchorKey: String?, index: Int, offsetPx: Int) {
        if (!isEnabled()) return
        pending[listKey] = ScrollSnapshot(anchorKey, index, offsetPx)
        jobs.remove(listKey)?.cancel()
        jobs[listKey] = scope.launch {
            delay(debounceMs)
            flush(listKey)
        }
    }

    /** 画面を離れるときに待ち中の位置をすべて書き出す */
    fun flushAll() {
        scope.launch { flushAllNow() }
    }

    /** [flushAll] の実体。テストから待ち合わせできるよう suspend で公開する */
    suspend fun flushAllNow() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        pending.keys.toList().forEach { flush(it) }
    }

    /**
     * 復元を無効にしたときに呼ぶ。保存待ちを捨て、読み込み済みの復元情報も
     * 破棄して、次に開いたときに古い位置へ飛ばないようにする。
     */
    fun reset() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        pending.clear()
        _restores.value = _restores.value.mapValues { FavoriteScrollRestore(loaded = true) }
    }

    private suspend fun flush(listKey: String) {
        val snapshot = pending.remove(listKey) ?: return
        jobs.remove(listKey)
        if (!isEnabled()) return
        // 画面へ戻った直後にも最新の位置を使えるよう、保存を待たずに
        // 復元情報を更新する。保存に失敗しても、この起動中は現在の位置を
        // 正とする（次回起動時は DB の値に戻る）。
        _restores.update { current ->
            current + (
                listKey to FavoriteScrollRestore(
                    loaded = true,
                    anchorKey = snapshot.anchorKey,
                    fallbackIndex = snapshot.index,
                    offsetPx = snapshot.offsetPx
                )
            )
        }
        runCatching { save(listKey, snapshot.anchorKey, snapshot.index, snapshot.offsetPx) }
    }

    companion object {
        /** スクロールが止まってから保存するまでの待ち時間 */
        const val DEFAULT_DEBOUNCE_MS = 500L
    }
}
