package com.tonbiattack.fastestpictureviewer.core.media

import android.content.ContentResolver
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * 写真ファイルのゴミ箱移動要求 (Issue #202)。
 *
 * このアプリは書き込み権限を持たないため、ファイルを直接消すことはしない。
 * Android 11 以降は [MediaStore.createTrashRequest] が OS の確認ダイアログを表示し、
 * 利用者が承認したときだけゴミ箱へ移される。アプリ側から承認を飛ばす経路は用意しない。
 *
 * ゴミ箱へ移した写真は、端末側の「ゴミ箱」から復元できることがある。
 * ただし保持期間は端末の設定に依存するため、このアプリからは保証できない。
 *
 * Android 10 以前は同じ API が無く、書き込み権限も要求していないため移動は非対応。
 * 呼び出し側は [isSupported] を見て案内を出す。
 * 移動に失敗したときに、完全削除へ切り替えることはしない。
 */
object ImageTrash {

    /**
     * 1 回の確認ダイアログにまとめる件数。
     *
     * 全件を 1 回の要求に詰めると、Binder の転送上限 (約 1MB) を超えて
     * TransactionTooLargeException になることがあるため分割する。
     */
    const val MAX_URIS_PER_REQUEST = 500

    /** この端末でゴミ箱移動の要求を作れるか */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * OS の確認ダイアログ付きのゴミ箱移動要求を作る。
     *
     * 対象が空、件数が上限を超える、非対応 OS、対象が MediaStore の管理外、
     * 読み取り権限が無い、といった場合は null を返す (例外は投げない)。
     * 完全削除の要求は作らない。
     */
    fun createRequest(resolver: ContentResolver, uris: List<Uri>): IntentSender? {
        if (uris.isEmpty() || uris.size > MAX_URIS_PER_REQUEST) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            MediaStore.createTrashRequest(resolver, uris, true).intentSender
        }.getOrNull()
    }
}

/**
 * ゴミ箱移動の対象を 1 回の確認ダイアログ分ずつ取り出すキュー。
 *
 * フォルダ一括移動のように件数が多くなる場合、承認ダイアログを分けて出し、
 * 利用者が承認した分だけを移していく。純粋なロジックなので単体テストできる。
 */
class ImageTrashQueue(
    private val uris: List<String>,
    private val batchSize: Int = ImageTrash.MAX_URIS_PER_REQUEST
) {
    init {
        require(batchSize > 0) { "batchSize must be positive" }
    }

    private var index = 0

    /** 依頼された総件数 */
    val totalCount: Int get() = uris.size

    /** まだ取り出していない対象があるか */
    val hasMore: Boolean get() = index < uris.size

    /** 取り出し済みの件数 */
    val takenCount: Int get() = index

    /**
     * 次の 1 回分を取り出す。残りが無ければ空リスト。
     * 取り出した分は再度返らない。
     */
    fun take(): List<String> {
        if (!hasMore) return emptyList()
        val end = minOf(index + batchSize, uris.size)
        val batch = uris.subList(index, end).toList()
        index = end
        return batch
    }
}
