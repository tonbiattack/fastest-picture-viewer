package com.tonbiattack.fastestpictureviewer.repository

import com.tonbiattack.fastestpictureviewer.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * フォルダ単体の読み直しで、見つからない画像を外してよいかの判定テスト (Issue #196)。
 */
class FolderRefreshPolicyTest {

    @Test
    fun `完全アクセスでクエリに成功したら外してよい`() {
        assertEquals(
            FolderRefreshPolicy.Decision.Allowed,
            FolderRefreshPolicy.decide(querySucceeded = true, canDelete = true)
        )
    }

    @Test
    fun `部分アクセスでは外さない`() {
        assertEquals(
            FolderRefreshPolicy.Decision.Skipped(FolderRefreshPolicy.Reason.PARTIAL_ACCESS),
            FolderRefreshPolicy.decide(querySucceeded = true, canDelete = false)
        )
    }

    @Test
    fun `クエリに失敗したら外さない`() {
        // 完全アクセスでも、クエリが失敗して 0 件だっただけかもしれない
        assertEquals(
            FolderRefreshPolicy.Decision.Skipped(FolderRefreshPolicy.Reason.QUERY_FAILED),
            FolderRefreshPolicy.decide(querySucceeded = false, canDelete = true)
        )
        assertEquals(
            FolderRefreshPolicy.Decision.Skipped(FolderRefreshPolicy.Reason.QUERY_FAILED),
            FolderRefreshPolicy.decide(querySucceeded = false, canDelete = false)
        )
    }

    @Test
    fun `理由に応じた文言を返す`() {
        assertEquals(
            R.string.grid_refresh_failed,
            FolderRefreshPolicy.messageRes(FolderRefreshPolicy.Reason.QUERY_FAILED)
        )
        assertEquals(
            R.string.grid_refresh_partial,
            FolderRefreshPolicy.messageRes(FolderRefreshPolicy.Reason.PARTIAL_ACCESS)
        )
    }
}
