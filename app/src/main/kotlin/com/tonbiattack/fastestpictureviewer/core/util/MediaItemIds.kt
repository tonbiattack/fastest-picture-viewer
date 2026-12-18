package com.tonbiattack.fastestpictureviewer.core.util

/**
 * MediaStore の画像 ID (content URI 文字列) から、ボリューム名と `_id` を取り出す (Issue #206)。
 *
 * 例: `content://media/external_primary/images/media/123` →
 * volumeName="external_primary", mediaId=123。
 * 記録済みの画像が同期で先に消えていても、ゴミ箱移動の対象を追跡できるようにするために使う。
 */
object MediaItemIds {

    /** 取り出したボリューム名と MediaStore の _id */
    data class Parsed(val volumeName: String, val mediaId: Long)

    fun parse(itemId: String): Parsed? {
        val prefix = "content://media/"
        if (!itemId.startsWith(prefix)) return null
        val path = itemId.substring(prefix.length).substringBefore('?')
        val segments = path.split('/').filter { it.isNotEmpty() }
        // {volume}/images/{_id} または {volume}/images/media/{_id}
        if (segments.size < 3 || segments[1] != "images") return null
        val volumeName = segments[0]
        val mediaId = segments.last().toLongOrNull() ?: return null
        return Parsed(volumeName = volumeName, mediaId = mediaId)
    }
}
