package com.tonbiattack.fastestpictureviewer.core.util

import androidx.annotation.StringRes
import com.tonbiattack.fastestpictureviewer.R

/**
 * フォルダ内画像一覧の並び順。
 *
 * 永続化キーにも使うため、名前を変えると保存済みの設定が読めなくなる。
 * 読めなかった場合は既定値へ戻す（[com.tonbiattack.fastestpictureviewer.ui.grid.SharedPreferencesImageGridViewSettings]）。
 */
enum class ImageSortMode {
    /** ファイル名の自然順（既定）。連番の写真を撮影順に並べられる */
    NAME,

    /** 更新日時の新しい順。最近追加・編集した写真を先に見る */
    DATE_NEWEST,

    /** 更新日時の古い順。古い写真から順にたどる */
    DATE_OLDEST;

    /**
     * 表示用ラベルの文字列リソース (Issue #175)。
     * 英語・日本語の出し分けは Android のリソース機構に任せる。
     */
    @get:StringRes
    val labelRes: Int
        get() = when (this) {
            NAME -> R.string.grid_sort_name
            DATE_NEWEST -> R.string.grid_sort_date_newest
            DATE_OLDEST -> R.string.grid_sort_date_oldest
        }

    companion object {
        /** 既定は名前順。既存ユーザーの見た目を変えない */
        val DEFAULT = NAME

        /** 選べるすべての並び順。UI の選択肢に使う */
        val ALL: List<ImageSortMode> = entries.toList()

        /**
         * 保存されていた名前から復元する。
         * 想定外の値（旧バージョンの値、壊れた値）は既定値へ戻す。
         */
        fun fromName(name: String?): ImageSortMode =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
