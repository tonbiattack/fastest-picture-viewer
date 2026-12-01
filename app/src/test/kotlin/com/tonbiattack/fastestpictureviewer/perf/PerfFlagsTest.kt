package com.tonbiattack.fastestpictureviewer.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 性能切り分け用の機能フラグのテスト (Issue #112)。
 *
 * 無効化リストの解析を間違えると「機能を止めたつもりが止まっていない」状態で
 * 計測してしまい、原因の判断を誤る。そのため解析の境界を固定する。
 */
class PerfFlagsTest {

    @Test
    fun `未指定なら無効化は無い`() {
        assertTrue(PerfFlags.parseDisabled(null).isEmpty())
        assertTrue(PerfFlags.parseDisabled("").isEmpty())
        assertTrue(PerfFlags.parseDisabled("   ").isEmpty())
    }

    @Test
    fun `カンマ区切りで複数の機能を無効化できる`() {
        val parsed = PerfFlags.parseDisabled("validation,mediaObserver")
        assertEquals(setOf("validation", "mediaObserver"), parsed)
    }

    @Test
    fun `前後の空白と空要素は無視する`() {
        val parsed = PerfFlags.parseDisabled(" validation , ,foregroundSync, ")
        assertEquals(setOf("validation", "foregroundSync"), parsed)
    }

    @Test
    fun `同じ名前を複数書いても1つにまとまる`() {
        assertEquals(setOf("tags"), PerfFlags.parseDisabled("tags,tags,tags"))
    }

    @Test
    fun `既定のビルドではどの機能も無効化されていない`() {
        // 単体テストは -Pfpv.disable を渡さずに実行する。配布用ビルドでも空であること
        assertTrue(PerfFlags.parseDisabled(com.tonbiattack.fastestpictureviewer.BuildConfig.DISABLED_FEATURES).isEmpty())
        assertFalse(PerfFlags.isDisabled(PerfFlags.VALIDATION))
        assertFalse(PerfFlags.isDisabled(PerfFlags.MEDIA_OBSERVER))
        assertFalse(PerfFlags.isDisabled(PerfFlags.FOREGROUND_SYNC))
        assertFalse(PerfFlags.isDisabled(PerfFlags.TAGS))
        assertFalse(PerfFlags.isDisabled(PerfFlags.STALE_COUNT))
    }
}
