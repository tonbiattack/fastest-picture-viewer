package com.tonbiattack.fastestpictureviewer.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 前後フォルダ移動のためのフォルダ並び共有のテスト (Issue #57) */
class FolderSequenceStoreTest {

    private val keys = listOf("v:A/", "v:B/", "v:C/", "v:D/")

    /** プロセス終了後の復元を確かめるためのメモリ保存先 */
    private class FakePersistence(initial: List<String> = emptyList()) : FolderSequencePersistence {
        var saved: List<String>? = initial
        override fun load(): List<String> = saved ?: emptyList()
        override fun save(keys: List<String>) {
            saved = keys
        }
    }

    @Test
    fun `中間のフォルダは前後を返す`() {
        val store = FolderSequenceStore()
        store.update(keys)

        val adjacent = store.neighborsOf("v:B/")
        assertEquals("v:A/", adjacent.previous)
        assertEquals("v:C/", adjacent.next)
        assertTrue(adjacent.hasPrevious)
        assertTrue(adjacent.hasNext)
    }

    @Test
    fun `先頭は前が無く次だけ`() {
        val store = FolderSequenceStore()
        store.update(keys)

        val adjacent = store.neighborsOf("v:A/")
        assertNull(adjacent.previous)
        assertEquals("v:B/", adjacent.next)
        assertFalse(adjacent.hasPrevious)
    }

    @Test
    fun `末尾は次が無く前だけ`() {
        val store = FolderSequenceStore()
        store.update(keys)

        val adjacent = store.neighborsOf("v:D/")
        assertEquals("v:C/", adjacent.previous)
        assertNull(adjacent.next)
        assertFalse(adjacent.hasNext)
    }

    @Test
    fun `一覧に無いフォルダは前後ともnull`() {
        val store = FolderSequenceStore()
        store.update(keys)

        val adjacent = store.neighborsOf("v:Deleted/")
        assertNull(adjacent.previous)
        assertNull(adjacent.next)
        assertFalse(adjacent.hasAny)
    }

    @Test
    fun `1件だけなら前後ともnull`() {
        val store = FolderSequenceStore()
        store.update(listOf("v:Only/"))

        assertFalse(store.neighborsOf("v:Only/").hasAny)
    }

    @Test
    fun `空の一覧でも落ちない`() {
        val store = FolderSequenceStore()
        assertFalse(store.neighborsOf("v:A/").hasAny)
        assertTrue(store.folderKeys.value.isEmpty())
    }

    @Test
    fun `絞り込み後の並びを渡すとその順序で前後を返す`() {
        val store = FolderSequenceStore()
        // 検索結果が C, A の順だった場合
        store.update(listOf("v:C/", "v:A/"))

        assertEquals("v:A/", store.neighborsOf("v:C/").next)
        assertEquals("v:C/", store.neighborsOf("v:A/").previous)
        // 絞り込みで除外された B へは移動しない
        assertFalse(store.neighborsOf("v:C/").hasPrevious)
    }

    @Test
    fun `同じ内容の更新では再発行しない`() {
        val store = FolderSequenceStore()
        store.update(keys)
        val first = store.folderKeys.value
        store.update(keys.toList())
        // 値が等価なら同じインスタンスのまま (StateFlow の重複発行を避ける)
        assertTrue(first === store.folderKeys.value)
    }

    @Test
    fun `保存した並びは新しいインスタンスでも復元される`() {
        val persistence = FakePersistence()
        FolderSequenceStore(persistence).update(keys)

        // プロセス終了後に作り直した想定
        val restored = FolderSequenceStore(persistence)
        assertEquals(keys, restored.folderKeys.value)
        assertEquals("v:A/", restored.neighborsOf("v:B/").previous)
        assertEquals("v:C/", restored.neighborsOf("v:B/").next)
    }

    @Test
    fun `起動直後の空一覧では保存済みの並びを消さない`() {
        val persistence = FakePersistence(initial = keys)
        val store = FolderSequenceStore(persistence)

        // 一覧の読み込み前は空で通知される。ここで保存値を消してはいけない
        store.update(emptyList())

        assertEquals(keys, persistence.saved)
        assertEquals(keys, FolderSequenceStore(persistence).folderKeys.value)
    }
}
