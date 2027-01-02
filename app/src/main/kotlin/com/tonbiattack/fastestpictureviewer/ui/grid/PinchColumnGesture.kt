package com.tonbiattack.fastestpictureviewer.ui.grid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged

/**
 * 2 本指のピンチでグリッド列数を変えるジェスチャー (Issue #45 / Issue #163)。
 *
 * - ピンチインで列数を増やし、ピンチアウトで減らす
 * - 1 本指のスクロールやタップは消費しない
 * - ピンチ中は [onPreviewChange] に一時的な列数を渡して即座に見た目を変える
 * - 指を離したら [onPreviewChange] に null を渡し、[onCommit] に確定した列数を渡す
 *
 * @param baseColumns 保存済みの列数 (ピンチ開始時の基準)
 * @param onPreviewChange ピンチ中の一時列数。終了時は null
 * @param onCommit 指を離したときの確定列数と、ピンチ開始時の向き (横向きなら true)
 * @param isLandscapeAtStart ピンチ開始時点の向きを返す。画面回転直後の保存先ずれを防ぐ
 */
fun Modifier.pinchToColumns(
    baseColumns: Int,
    onPreviewChange: (Int?) -> Unit,
    onCommit: ((Int, Boolean) -> Unit)? = null,
    isLandscapeAtStart: () -> Boolean = { false }
): Modifier = pointerInput(baseColumns) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // 指を離すまでに画面が回転しても、開始時の向きへ保存できるよう先に控える
        val startedLandscape = isLandscapeAtStart()
        val session = ColumnPinchSession(baseColumns)
        var cumulativeScale = 1f
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressedCount = event.changes.count { it.pressed }
            if (pressedCount >= 2) {
                val zoom = event.calculateZoom()
                if (zoom.isFinite() && zoom > 0f && zoom != 1f) {
                    pinching = true
                    cumulativeScale *= zoom
                    if (!cumulativeScale.isFinite() || cumulativeScale <= 0f) {
                        cumulativeScale = 1f
                    }
                    onPreviewChange(session.onZoom(cumulativeScale))
                    // ピンチ中だけ消費し、1 本指のスクロールには影響させない
                    event.changes.forEach { change ->
                        if (change.positionChanged()) change.consume()
                    }
                }
            }
        } while (event.changes.any { it.pressed })

        if (pinching) {
            // 確定値を先に保存し、そのあとプレビューを解除する。
            // 逆順にすると一瞬だけ元の列数が見えてちらつく。
            onCommit?.invoke(session.columns, startedLandscape)
            onPreviewChange(null)
        }
    }
}
