package com.tonbiattack.fastestpictureviewer.core.image

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.size.Precision
import coil.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 一覧サムネイルのリクエスト設定のテスト (Issue #183)。
 *
 * 一覧は 8 列で百数十セルが同時に見えるため、1 セルあたりの設定がスクロールの重さに直結する。
 * 「原寸一致を要求しない」「必要なときだけサイズを固定する」を固定しておく。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class GalleryImageRequestTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val uri = "content://media/external/images/media/1"

    @Test
    fun `精度は原寸一致を要求しない`() {
        // EXACT にすると、画面に合わせて縮小した結果が毎回サイズ不一致で捨てられ、
        // スクロール中にデコードが増える
        val request = galleryImageRequest(context, uri, "thumb-1", 100, 100)
        assertEquals(Precision.INEXACT, request.precision)
    }

    @Test
    fun `キャッシュキーは呼び出し側の値をそのまま使う`() {
        // 一覧と先読みで同じキーを使わないとメモリキャッシュが効かない
        val request = galleryImageRequest(context, uri, "thumb-1", 100, 100)
        assertEquals("thumb-1", request.memoryCacheKey?.key)
        assertEquals("thumb-1", request.diskCacheKey)
    }

    @Test
    fun `サイズ指定時はそのサイズで解決する`() {
        val request = galleryImageRequest(context, uri, "thumb-1", 320, 320)
        // Size はそのまま SizeResolver として使われる（画面サイズから決め直さない）
        // 画面サイズではなく指定した 320x320 で解決する
        assertEquals(Size(320, 320), runBlocking { request.defined.sizeResolver?.size() })
    }

    @Test
    fun `サイズ未指定なら画面から解決させる`() {
        // 呼び出し元がセルサイズを決めていない場合は、Coil にレイアウトから解決させる
        val request = galleryImageRequest(context, uri, "thumb-1")
        assertNull(request.defined.sizeResolver)
    }

    @Test
    fun `同じ引数からは同じ設定のリクエストになる`() {
        // 再コンポーズのたびに設定が揺れるとキャッシュが再利用されない
        val first = galleryImageRequest(context, uri, "thumb-1", 320, 320)
        val second = galleryImageRequest(context, uri, "thumb-1", 320, 320)
        assertEquals(
            runBlocking { first.defined.sizeResolver?.size() },
            runBlocking { second.defined.sizeResolver?.size() }
        )
        assertEquals(first.precision, second.precision)
        assertEquals(first.memoryCacheKey?.key, second.memoryCacheKey?.key)
        assertEquals(first.diskCacheKey, second.diskCacheKey)
    }
}
