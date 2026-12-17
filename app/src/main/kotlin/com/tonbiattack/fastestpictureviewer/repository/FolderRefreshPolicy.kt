package com.tonbiattack.fastestpictureviewer.repository

import androidx.annotation.StringRes
import com.tonbiattack.fastestpictureviewer.R

/**
 * フォルダ単体の読み直しで、MediaStore に見つからなくなった行を一覧から外してよいかを判定する (Issue #196)。
 *
 * 全件同期の [DeletionGuard] とは目的が違う。こちらは「利用者がそのフォルダを開いたまま
 * 引っ張って、明示的に読み直した」操作が前提なので、フォルダが空になった場合も反映したい。
 * 一方で、次の 2 つは「写真が消えた」と判断できないため外さない。
 *
 * - MediaStore のクエリが実行できなかった (カーソルが null)。0 件と区別が付かない
 * - 部分アクセス。選択された写真しか返らないため、返らない写真が消えたとは限らない
 *
 * 判定だけを純粋関数として切り出し、単体テストで固定する。
 */
object FolderRefreshPolicy {

    /** 見つからなくなった行を外さなかった理由 */
    enum class Reason {
        /** MediaStore のクエリが実行できなかった */
        QUERY_FAILED,

        /** 写真へのアクセスが一部だけ許可されている */
        PARTIAL_ACCESS
    }

    sealed interface Decision {
        data object Allowed : Decision
        data class Skipped(val reason: Reason) : Decision
    }

    /**
     * 見つからなくなった行を削除してよいか判定する。
     *
     * @param querySucceeded MediaStore のクエリを実行できたか
     * @param canDelete 完全アクセスか (部分アクセスでは false)
     */
    fun decide(querySucceeded: Boolean, canDelete: Boolean): Decision = when {
        !querySucceeded -> Decision.Skipped(Reason.QUERY_FAILED)
        !canDelete -> Decision.Skipped(Reason.PARTIAL_ACCESS)
        else -> Decision.Allowed
    }

    /**
     * 外さなかった理由を利用者向けの文言リソースで返す (Issue #175)。
     * フォルダ名・ファイル名は含めない。
     */
    @StringRes
    fun messageRes(reason: Reason): Int = when (reason) {
        Reason.QUERY_FAILED -> R.string.grid_refresh_failed
        Reason.PARTIAL_ACCESS -> R.string.grid_refresh_partial
    }
}
