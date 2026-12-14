package com.tonbiattack.fastestpictureviewer.core.image

import android.content.Context
import coil.annotation.ExperimentalCoilApi
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.tonbiattack.fastestpictureviewer.BuildConfig
import com.tonbiattack.fastestpictureviewer.data.ImageItem
import com.tonbiattack.fastestpictureviewer.perf.ImageLoadEventListener
import com.tonbiattack.fastestpictureviewer.perf.ImageLoadSurface

/**
 * 画像キャッシュのキー生成。
 *
 * content URI は同じファイルでも更新されると中身が変わるため、URI だけをキーにすると
 * 古いサムネイルが表示され続ける。更新日時とサイズをキーに含めて更新を検出する。
 */
object GalleryImageCacheKeys {

    fun forItem(item: ImageItem): String =
        "${item.uri}@${item.dateModifiedSec}@${item.size}"

    /**
     * フォルダ代表サムネイルのキー。代表画像の URI と更新日時・サイズで作るため、
     * 先頭画像が削除・リネームされて別の画像に変わると必ずキーも変わる (Issue #49)。
     */
    fun forFolder(uri: String, modifiedSec: Long, size: Long = 0L): String =
        "$uri@folder@$modifiedSec@$size"
}

/**
 * 一覧・ビューア用の画像リクエスト。サイズを指定すると先読みにも使える。
 *
 * 計測ビルド（[BuildConfig.PERF_TRACE] が true）のときだけ、読み込みの発生源と
 * 元画像のバイト数をリクエストに付ける (Issue #187)。リリースビルドでは
 * 定数畳み込みでこの分岐ごと消えるため、通常利用のオーバーヘッドは無い。
 * 付けるのは MediaStore の ID・サイズ・発生源だけで、ファイル名や URI は付けない。
 */
@OptIn(ExperimentalCoilApi::class)
fun galleryImageRequest(
    context: Context,
    uri: String,
    cacheKey: String,
    widthPx: Int? = null,
    heightPx: Int? = null,
    surface: ImageLoadSurface = ImageLoadSurface.GRID,
    mediaId: Long? = null,
    bytes: Long = 0L
): ImageRequest {
    val builder = ImageRequest.Builder(context)
        .data(uri)
        .memoryCacheKey(cacheKey)
        .diskCacheKey(cacheKey)

    if (BuildConfig.PERF_TRACE) {
        builder.setParameter(ImageLoadEventListener.PARAM_SURFACE, surface.wireName)
        builder.setParameter(ImageLoadEventListener.PARAM_CACHE_KEY, cacheKey)
        builder.setParameter(ImageLoadEventListener.PARAM_BYTES, bytes)
        if (mediaId != null) {
            builder.setParameter(ImageLoadEventListener.PARAM_MEDIA_ID, mediaId)
        }
    }

    if (widthPx != null && heightPx != null) {
        builder.size(widthPx, heightPx)
    }
    return builder.build()
}

/** フォルダ内画像 1 件分のリクエスト */
fun ImageItem.toImageRequest(
    context: Context,
    widthPx: Int? = null,
    heightPx: Int? = null,
    surface: ImageLoadSurface = ImageLoadSurface.GRID
): ImageRequest = galleryImageRequest(
    context = context,
    uri = uri,
    cacheKey = GalleryImageCacheKeys.forItem(this),
    widthPx = widthPx,
    heightPx = heightPx,
    surface = surface,
    mediaId = mediaId,
    bytes = size
)

/**
 * ビューアで表示する 1 枚分のリクエスト (Issue #101)。
 *
 * 先読みと表示で**同じ設定**を使うことが重要。サイズや精度が違うと、先読みで
 * メモリキャッシュに載っていてもサイズ不一致で再デコードになり、スワイプが引っかかる。
 *
 * - サイズを表示領域に固定し、その場でレイアウトから解決させない
 * - 精度は INEXACT。画面に合わせた縮小であり、原寸一致は要求しない
 * - クロスフェードは切る。スワイプ直後は無い画像から出すため、フェードの待ちが
 *   そのまま「もたつき」に見える
 *
 * @param surface 計測上の発生源。先読みから呼ぶときは
 *   [ImageLoadSurface.VIEWER_PREFETCH] を渡す (Issue #187)
 */
fun ImageItem.toViewerImageRequest(
    context: Context,
    widthPx: Int,
    heightPx: Int,
    surface: ImageLoadSurface = ImageLoadSurface.VIEWER
): ImageRequest {
    val cacheKey = GalleryImageCacheKeys.forItem(this)
    return ImageRequest.Builder(context)
        .data(uri)
        .memoryCacheKey(cacheKey)
        .diskCacheKey(cacheKey)
        .size(widthPx, heightPx)
        .scale(Scale.FIT)
        .precision(Precision.INEXACT)
        .crossfade(false)
        .apply {
            if (BuildConfig.PERF_TRACE) {
                setParameter(ImageLoadEventListener.PARAM_SURFACE, surface.wireName)
                setParameter(ImageLoadEventListener.PARAM_CACHE_KEY, cacheKey)
                setParameter(ImageLoadEventListener.PARAM_BYTES, size)
                setParameter(ImageLoadEventListener.PARAM_MEDIA_ID, mediaId)
            }
        }
        .build()
}

/** フォルダ代表サムネイルのリクエスト。代表画像の更新日時とサイズをキャッシュキーに含める */
fun folderThumbnailRequest(
    context: Context,
    uri: String,
    modifiedSec: Long,
    size: Long = 0L
): ImageRequest = galleryImageRequest(
    context = context,
    uri = uri,
    cacheKey = GalleryImageCacheKeys.forFolder(uri, modifiedSec, size),
    surface = ImageLoadSurface.FOLDER_LIST,
    bytes = size
)
