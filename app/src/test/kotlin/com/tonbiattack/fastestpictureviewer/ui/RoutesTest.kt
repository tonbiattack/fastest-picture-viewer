package com.tonbiattack.fastestpictureviewer.ui

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 画像ビューア経路の組み立てテスト。
 *
 * 絞り込み中もタップした画像を開けるよう、画像 ID を経路に載せる (Issue #157)。
 * 画像 ID は `content://` を含むため、エンコードが崩れると別の画像が開く。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutesTest {

    @Test
    fun `画像IDと絞り込み状態が経路に載る`() {
        val route = Routes.imageViewer(
            folderKey = "v:Pictures/",
            index = 3,
            favoritesOnly = true,
            itemId = "content://media/external/images/media/42"
        )

        assertTrue("favoritesOnly が経路に無い: $route", route.contains("favoritesOnly=true"))
        // 値をそのまま載せると "/" で経路が切れるため、エンコードされていること
        assertFalse("画像 ID がエンコードされていない: $route", route.contains("content://"))
        assertTrue(route.contains("itemId=content%3A%2F%2Fmedia%2Fexternal%2Fimages%2Fmedia%2F42"))
        // 経路から復元したときに元の ID へ戻ること
        val encoded = route.substringAfter("itemId=")
        assertEquals(
            "content://media/external/images/media/42",
            Uri.decode(encoded)
        )
    }

    @Test
    fun `画像IDが無ければ経路に載せない`() {
        val route = Routes.imageViewer(folderKey = "v:Pictures/", index = 0)

        assertFalse("itemId が空のまま載っている: $route", route.contains("itemId="))
        assertTrue(route.startsWith("viewer/"))
        // 既存の引数は従来どおり含まれる
        assertTrue(route.contains("favoritesOnly=false"))
        assertTrue(route.contains("fromEnd=false"))
    }

    @Test
    fun `フォルダ識別子はエンコードされる`() {
        val route = Routes.imageGrid("v:Pictures/")

        assertFalse("フォルダ識別子がエンコードされていない: $route", route.contains("v:Pictures/"))
        assertEquals("images/v%3APictures%2F", route)
    }
}
