package com.tonbiattack.fastestpictureviewer.ui.viewer

/**
 * ビューアを下方向へ引っ張って閉じる操作の判定 (Issue #200)。
 *
 * 多くの写真アプリで使われている「下へスワイプすると閉じる」操作を、
 * 画面サイズに依存せず同じ指の移動量で成立させるための純粋な計算をまとめる。
 * ジェスチャーそのもの (指の追跡) は [ImageViewerScreen] 側で行う。
 */
object ViewerDismissGesture {

    /** 閉じると判断するまでの距離。画面の高さに対する割合 */
    const val DISTANCE_RATIO = 0.18f

    /** 画面が小さくても指が届くよう、最低限必要とする距離 (dp) */
    const val MIN_DISTANCE_DP = 72f

    /** 引っ張っている間の画像の最大の暗さ (1f = 暗くしない) */
    const val MAX_DIM = 0.4f

    /**
     * 閉じると判断する距離 (px)。
     *
     * 画面の高さに比例した距離と最低距離の大きい方を採る。
     * ビューポートの高さがまだ分からない (0 以下) ときは最低距離を使う。
     */
    fun thresholdPx(viewportHeightPx: Int, density: Float): Float {
        val byHeight = viewportHeightPx.coerceAtLeast(0) * DISTANCE_RATIO
        val byDp = MIN_DISTANCE_DP * density.coerceAtLeast(0f)
        return maxOf(byHeight, byDp)
    }

    /** 指を離した時点の移動量で閉じてよいか */
    fun shouldClose(dragDistancePx: Float, thresholdPx: Float): Boolean =
        thresholdPx > 0f && dragDistancePx >= thresholdPx

    /**
     * 引っ張っている間の画像の透明度。
     *
     * 引っ張るほど暗くし、閉じる距離で [MAX_DIM] まで沈む。
     * 距離が 0 以下なら 1f (暗くしない)。
     */
    fun imageAlpha(dragDistancePx: Float, thresholdPx: Float): Float {
        if (thresholdPx <= 0f || dragDistancePx <= 0f) return 1f
        val progress = (dragDistancePx / thresholdPx).coerceIn(0f, 1f)
        return 1f - progress * MAX_DIM
    }
}
