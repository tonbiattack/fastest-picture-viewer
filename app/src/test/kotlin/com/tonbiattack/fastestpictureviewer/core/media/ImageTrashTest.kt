package com.tonbiattack.fastestpictureviewer.core.media

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * ゴミ箱移動の要求づくり (Issue #202)。
 *
 * 端末のゴミ箱へ移すのは `MediaStore.createTrashRequest` だけを使う。
 * 完全削除の要求は作らず、非対応の端末では何も作らないことを確かめる。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ImageTrashTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun uriOf(id: Long): Uri = Uri.parse("content://media/external/images/media/$id")

    @Test
    fun `Android 11 以降は対応している`() {
        assertTrue(ImageTrash.isSupported())
    }

    @Test
    fun `要求作りに失敗しても例外にせず null を返す`() {
        // 端末側の実装（MediaProvider）が無い単体テスト環境では要求を作れない。
        // ここで確かめたいのは「失敗しても例外にせず、完全削除に切り替えない」こと。
        val sender = ImageTrash.createRequest(context.contentResolver, listOf(uriOf(1)))

        assertNull(sender)
    }

    @Test
    fun `対象が空なら要求を作らない`() {
        assertNull(ImageTrash.createRequest(context.contentResolver, emptyList()))
    }

    @Test
    fun `上限を超える指定では要求を作らない`() {
        val uris = (0..ImageTrash.MAX_URIS_PER_REQUEST).map { uriOf(it.toLong()) }

        assertNull(ImageTrash.createRequest(context.contentResolver, uris))
    }
}

/**
 * Android 10 以前ではゴミ箱移動に対応しない (Issue #202)。
 *
 * ここで確かめたいのは「対応していないから削除で代用する」ことをしない点。
 * 要求は作らず、呼び出し側はメニューを出さない。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [29])
class ImageTrashUnsupportedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `Android 10 以前は対応していない`() {
        assertFalse(ImageTrash.isSupported())
    }

    @Test
    fun `Android 10 以前は要求を作らない`() {
        val uri = Uri.parse("content://media/external/images/media/1")

        assertNull(ImageTrash.createRequest(context.contentResolver, listOf(uri)))
    }
}
