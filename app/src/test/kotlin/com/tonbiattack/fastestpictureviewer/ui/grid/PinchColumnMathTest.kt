package com.tonbiattack.fastestpictureviewer.ui.grid

import org.junit.Assert.assertEquals
import org.junit.Test

/** ピンチ操作による列数計算のテスト (Issue #45 / Issue #163) */
class PinchColumnMathTest {

    @Test
    fun `変化なしなら基準の列数`() {
        assertEquals(3, PinchColumnMath.targetColumns(3, 1f))
    }

    @Test
    fun `ピンチインで列数が増える`() {
        // 1/0.8 = 1.25 → 段階 1.25-1=0.25 / 0.18 ≒ 1.4 → +1
        assertEquals(4, PinchColumnMath.targetColumns(3, 0.8f))
        // 大きくピンチインすると上限まで増える
        assertEquals(PinchColumnMath.MAX_COLUMN_COUNT, PinchColumnMath.targetColumns(3, 0.4f))
    }

    @Test
    fun `ピンチアウトで列数が減る`() {
        assertEquals(1, PinchColumnMath.targetColumns(3, 1.5f))
        assertEquals(1, PinchColumnMath.targetColumns(2, 2f))
    }

    @Test
    fun `上限と下限を超えない`() {
        assertEquals(PinchColumnMath.MAX_COLUMN_COUNT, PinchColumnMath.targetColumns(8, 0.1f))
        assertEquals(PinchColumnMath.MIN_COLUMN_COUNT, PinchColumnMath.targetColumns(1, 5f))
    }

    @Test
    fun `不正な拡大率は基準値にフォールバックする`() {
        assertEquals(4, PinchColumnMath.targetColumns(4, 0f))
        assertEquals(4, PinchColumnMath.targetColumns(4, Float.NaN))
        assertEquals(4, PinchColumnMath.targetColumns(4, Float.POSITIVE_INFINITY))
    }

    @Test
    fun `基準列数が範囲外なら丸める`() {
        assertEquals(PinchColumnMath.MIN_COLUMN_COUNT, PinchColumnMath.targetColumns(0, 1f))
        assertEquals(PinchColumnMath.MAX_COLUMN_COUNT, PinchColumnMath.targetColumns(10, 1f))
    }
}

/** 1 回のピンチ操作で列数を確定させる計算のテスト (Issue #163) */
class ColumnPinchSessionTest {

    @Test
    fun `変化が無ければ基準の列数のまま`() {
        val session = ColumnPinchSession(3)
        assertEquals(3, session.onZoom(1f))
    }

    @Test
    fun `1段階分を超えると列数が1つ増える`() {
        val session = ColumnPinchSession(3)
        // 1/0.8 = 1.25 → 段階 1.39 は 1+ヒステリシス(0.35) を超える
        assertEquals(4, session.onZoom(0.8f))
    }

    @Test
    fun `境界付近ではヒステリシスにより変わらない`() {
        val session = ColumnPinchSession(3)
        // 段階 0.98 は 1+0.35 に届かない
        assertEquals(3, session.onZoom(0.85f))
    }

    @Test
    fun `戻りが小さければ同じ列数のまま`() {
        val session = ColumnPinchSession(3)
        assertEquals(4, session.onZoom(0.8f))
        // 少し戻しただけでは 4 列のまま
        assertEquals(4, session.onZoom(0.82f))
    }

    @Test
    fun `逆方向へ十分に動かすと1段階戻る`() {
        val session = ColumnPinchSession(3)
        assertEquals(4, session.onZoom(0.8f))
        assertEquals(3, session.onZoom(1.5f))
    }

    @Test
    fun `上限を超えない`() {
        val session = ColumnPinchSession(8)
        assertEquals(PinchColumnMath.MAX_COLUMN_COUNT, session.onZoom(0.2f))
    }

    @Test
    fun `下限を超えない`() {
        val session = ColumnPinchSession(1)
        assertEquals(PinchColumnMath.MIN_COLUMN_COUNT, session.onZoom(3f))
    }

    @Test
    fun `上限で頭打ちになった後は逆方向へすぐ戻せる`() {
        val session = ColumnPinchSession(8)
        assertEquals(8, session.onZoom(0.2f))
        // 段階数を丸めたので、1 段階分戻せば 7 列になる
        assertEquals(7, session.onZoom(1.5f))
    }

    @Test
    fun `resetで基準の列数へ戻る`() {
        val session = ColumnPinchSession(4)
        assertEquals(5, session.onZoom(0.8f))
        session.reset()
        assertEquals(4, session.columns)
        assertEquals(4, session.onZoom(1f))
    }

    @Test
    fun `不正な拡大率は無視する`() {
        val session = ColumnPinchSession(4)
        assertEquals(4, session.onZoom(Float.NaN))
        assertEquals(4, session.onZoom(0f))
        assertEquals(4, session.onZoom(-1f))
    }
}
