package com.tonbiattack.fastestpictureviewer.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log

/**
 * 画像の実体を開けるかどうかを判定する (Issue #77)。
 *
 * OPPO/ColorOS ではフォルダごと削除しても MediaStore の行が残ることがある。
 * その行は URI としては存在するが、開くと `FileNotFoundException` になる。
 * ファイルパスの stat は Scoped Storage で許可されないため、URI を開いて判定する。
 *
 * テストでは差し替えられるよう interface にしている。
 */
fun interface ImageReadableProbe {

    /** [uri] を読み取り用に開けるなら true。開けなければ false */
    suspend fun isReadable(uri: String): Boolean
}

/**
 * [ContentResolver] で実際に開いて判定する本番実装。
 *
 * 画像の全体は読まず、ファイルディスクリプタを開いて先頭ヘッダーだけ復号する。
 * 1 件あたり数 ms で済む。例外は握りつぶして false を返す
 * (呼び出し側は「表示しない」だけで動作を続ける)。
 */
class ContentResolverReadableProbe(private val context: Context) : ImageReadableProbe {

    override suspend fun isReadable(uri: String): Boolean {
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return false
        return try {
            // fd を開けるだけでなく、画像として先頭ヘッダーを復号できるかまで確認する (Issue #178)。
            // 0 バイトや壊れたファイルは「開けるが表示できない」ため、fd を開けただけでは
            // 一覧から除外できず、壊れ画像のサムネイルと件数のずれが残っていた
            context.contentResolver.openFileDescriptor(parsed, "r")?.use { pfd ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, options)
                BitmapHeader.isUsable(options.outWidth, options.outHeight)
            } ?: false
        } catch (e: SecurityException) {
            // 権限がないだけの場合は「壊れている」と断定しない (キャッシュを守る)
            Log.w(TAG, "permission denied while probing $uri", e)
            true
        } catch (e: Exception) {
            // FileNotFoundException (ENOENT)・IsDirectory などは実体なしとみなす
            false
        }
    }

    private companion object {
        const val TAG = "FPV-Perf"
    }
}

/**
 * 復号できた画像の大きさが有効かどうかの判定 (Issue #178)。
 *
 * 純粋関数として切り出し、壊れた画像を除外する条件を単体テストで固定する。
 */
internal object BitmapHeader {
    /** 幅・高さがどちらも正なら、画像として復号できたとみなす */
    fun isUsable(width: Int, height: Int): Boolean = width > 0 && height > 0
}

/** [ContentResolver] を直接使う小さなヘルパー (Application からの組み立て用) */
fun ContentResolver.asReadableProbe(context: Context): ImageReadableProbe =
    ContentResolverReadableProbe(context)
