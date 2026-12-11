package com.tonbiattack.fastestpictureviewer.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 読み取り可否プローブの判定条件のテスト (Issue #178)。
 *
 * 0 バイトや壊れたファイルは「開けるが表示できない」ため、
 * ファイルディスクリプタを開けても復号できなければ画像として扱わない。
 */
class BitmapHeaderTest {

    @Test
    fun `幅と高さが両方あれば使用可能`() {
        assertTrue(BitmapHeader.isUsable(1920, 1080))
        assertTrue(BitmapHeader.isUsable(1, 1))
    }

    @Test
    fun `復号できなかった場合は使用不可`() {
        // BitmapFactory は復号に失敗すると 0 を返す
        assertFalse(BitmapHeader.isUsable(0, 0))
        assertFalse(BitmapHeader.isUsable(0, 1080))
        assertFalse(BitmapHeader.isUsable(1920, 0))
    }

    @Test
    fun `負の値は使用不可`() {
        assertFalse(BitmapHeader.isUsable(-1, 100))
        assertFalse(BitmapHeader.isUsable(100, -1))
    }
}
