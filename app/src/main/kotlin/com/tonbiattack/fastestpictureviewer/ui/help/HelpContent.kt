package com.tonbiattack.fastestpictureviewer.ui.help

import androidx.annotation.StringRes
import com.tonbiattack.fastestpictureviewer.R

/**
 * アプリ内ヘルプの内容 (Issue #127)。
 *
 * 画面に出す文章をここに集約する。UI と分けることで、
 * 文言だけをテストで確認でき、実装済み機能との食い違いに気づける。
 *
 * 文言は文字列リソース ID で持つ (Issue #175)。実際の文章は
 * `res/values/strings_help.xml`（英語）と `res/values-ja/strings_help.xml`（日本語）にある。
 *
 * **記述は実装済みの機能に限る。** 未実装の機能を書かない。
 */
object HelpContent {

    /** 1 つの見出しと本文 */
    data class Section(
        @param:StringRes val titleRes: Int,
        @param:StringRes val bodyRes: Int,
        /** 折りたたみの初期状態。よく使う項目は開いておく */
        val initiallyExpanded: Boolean = false
    )

    /** 画面冒頭の説明 */
    @StringRes
    val INTRO: Int = R.string.help_intro

    /** 操作ガイドの各節 */
    val SECTIONS: List<Section> = listOf(
        Section(
            titleRes = R.string.help_section_folders_title,
            bodyRes = R.string.help_section_folders_body,
            initiallyExpanded = true
        ),
        Section(
            titleRes = R.string.help_section_grid_title,
            bodyRes = R.string.help_section_grid_body,
            initiallyExpanded = true
        ),
        Section(
            titleRes = R.string.help_section_viewer_title,
            bodyRes = R.string.help_section_viewer_body,
            initiallyExpanded = true
        ),
        Section(
            titleRes = R.string.help_section_slideshow_title,
            bodyRes = R.string.help_section_slideshow_body
        ),
        Section(
            titleRes = R.string.help_section_tags_title,
            bodyRes = R.string.help_section_tags_body
        ),
        Section(
            titleRes = R.string.help_section_favorites_title,
            bodyRes = R.string.help_section_favorites_body
        ),
        Section(
            titleRes = R.string.help_section_delete_title,
            bodyRes = R.string.help_section_delete_body
        ),
        Section(
            titleRes = R.string.help_section_display_title,
            bodyRes = R.string.help_section_display_body
        ),
        Section(
            titleRes = R.string.help_section_backup_title,
            bodyRes = R.string.help_section_backup_body
        )
    )

    /** よくある質問 */
    val FAQ: List<Section> = listOf(
        Section(
            titleRes = R.string.help_faq_missing_images_title,
            bodyRes = R.string.help_faq_missing_images_body
        ),
        Section(
            titleRes = R.string.help_faq_permission_title,
            bodyRes = R.string.help_faq_permission_body
        ),
        Section(
            titleRes = R.string.help_faq_not_shown_title,
            bodyRes = R.string.help_faq_not_shown_body
        ),
        Section(
            titleRes = R.string.help_faq_sd_card_title,
            bodyRes = R.string.help_faq_sd_card_body
        ),
        Section(
            titleRes = R.string.help_faq_backup_caution_title,
            bodyRes = R.string.help_faq_backup_caution_body
        ),
        Section(
            titleRes = R.string.help_faq_about_title,
            bodyRes = R.string.help_faq_about_body
        )
    )

    /** 折りたたみの初期状態を問わず、全節を返す */
    val allSections: List<Section> get() = SECTIONS + FAQ
}
