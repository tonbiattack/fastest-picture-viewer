package com.tonbiattack.fastestpictureviewer.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * MediaStore の画像 ID からボリューム名と _id を取り出す処理のテスト (Issue #206)。
 */
class MediaItemIdsTest {

    @Test
    fun `通常の MediaStore URI からボリューム名と _id を取り出す`() {
        val parsed = MediaItemIds.parse(
            "content://media/external_primary/images/media/828680"
        )

        assertEquals("external_primary", parsed?.volumeName)
        assertEquals(828680L, parsed?.mediaId)
    }

    @Test
    fun `短い形式の URI も取り出す`() {
        val parsed = MediaItemIds.parse("content://media/external/images/12")

        assertEquals("external", parsed?.volumeName)
        assertEquals(12L, parsed?.mediaId)
    }

    @Test
    fun `画像以外の URI や数値でない ID は null を返す`() {
        assertNull(MediaItemIds.parse("content://media/external/video/media/1"))
        assertNull(MediaItemIds.parse("content://media/external/images/media/abc"))
        assertNull(MediaItemIds.parse("https://example.com/images/1"))
    }
}
