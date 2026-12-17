package com.tonbiattack.fastestpictureviewer.core.media

import android.content.ContentResolver
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * 写真ファイルの削除要求 (Issue #195)。
 *
 * このアプリは書き込み権限を持たないため、ファイルを直接消すことはしない。
 * Android 11 以降は [MediaStore.createDeleteRequest] が OS の確認ダイアログを表示し、
 * 利用者が承認したときだけ削除される。アプリ側から承認を飛ばす経路は用意しない。
 *
 * Android 10 以前は同じ API が無く、書き込み権限も要求していないため削除は非対応。
 * 呼び出し側は [isSupported] を見て案内を出す。
 */
object ImageDeletion {

    /**
     * 1 回の確認ダイアログにまとめる件数。
     *
     * 全件を 1 回の要求に詰めると、Binder の転送上限 (約 1MB) を超えて
     * TransactionTooLargeException になることがあるため分割する。
     */
    const val MAX_URIS_PER_REQUEST = 500

    /** この端末で削除要求を作れるか */
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * OS の確認ダイアログ付きの削除要求を作る。
     *
     * 対象が空、件数が上限を超える、非対応 OS、対象が MediaStore の管理外、
     * 読み取り権限が無い、といった場合は null を返す (例外は投げない)。
     */
    fun createDeleteRequest(resolver: ContentResolver, uris: List<Uri>): IntentSender? {
        if (uris.isEmpty() || uris.size > MAX_URIS_PER_REQUEST) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            MediaStore.createDeleteRequest(resolver, uris).intentSender
        }.getOrNull()
    }
}

/**
 * 削除対象を 1 回の確認ダイアログ分ずつ取り出すキュー。
 *
 * フォルダ削除のように件数が多くなる場合、承認ダイアログを分けて出し、
 * 利用者が承認した分だけを消していく。純粋なロジックなので単体テストできる。
 */
class ImageDeletionQueue(
    private val uris: List<String>,
    private val batchSize: Int = ImageDeletion.MAX_URIS_PER_REQUEST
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
