package com.tonbiattack.fastestpictureviewer.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ビューアを下へ引っ張って閉じる判定 (Issue #200) */
class ViewerDismissGestureTest {

    @Test
    fun `閉じる距離は画面の高さに比例する`() {
        // 高さ 2000px・density 3 では 360px (0.18 倍) が最低距離 216px より大きい
        assertEquals(360f, ViewerDismissGesture.thresholdPx(2000, 3f), 0.01f)
    }

    @Test
    fun `小さい画面では最低距離を使う`() {
        // 高さ 200px の 0.18 倍 = 36px より、72dp * 3 = 216px を採る
        assertEquals(216f, ViewerDismissGesture.thresholdPx(200, 3f), 0.01f)
    }

    @Test
    fun `高さが分からないときも最低距離で判定できる`() {
        assertEquals(216f, ViewerDismissGesture.thresholdPx(0, 3f), 0.01f)
    }

    @Test
    fun `距離が閾値以上なら閉じる`() {
        assertTrue(ViewerDismissGesture.shouldClose(360f, 360f))
        assertTrue(ViewerDismissGesture.shouldClose(400f, 360f))
        assertFalse(ViewerDismissGesture.shouldClose(359f, 360f))
    }

    @Test
    fun `閾値が無いときは閉じない`() {
        assertFalse(ViewerDismissGesture.shouldClose(1000f, 0f))
    }

    @Test
    fun `引っ張るほど画像が暗くなる`() {
        val threshold = 360f
        assertEquals(1f, ViewerDismissGesture.imageAlpha(0f, threshold), 0.001f)
        assertEquals(1f, ViewerDismissGesture.imageAlpha(-50f, threshold), 0.001f)
        // 半分まで引っ張ると最大の暗さの半分
        assertEquals(
            1f - ViewerDismissGesture.MAX_DIM / 2f,
            ViewerDismissGesture.imageAlpha(180f, threshold),
            0.001f
        )
        // 閾値を超えても最大の暗さで止まる
        assertEquals(
            1f - ViewerDismissGesture.MAX_DIM,
            ViewerDismissGesture.imageAlpha(1000f, threshold),
            0.001f
        )
    }
}
