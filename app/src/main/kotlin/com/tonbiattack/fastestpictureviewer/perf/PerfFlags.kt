package com.tonbiattack.fastestpictureviewer.perf

import com.tonbiattack.fastestpictureviewer.BuildConfig

/**
 * 性能切り分け用の機能フラグ (Issue #112)。
 *
 * 「どの機能が重さに効いているか」を切り分けるため、ビルド時に機能単位で
 * 無効化できるようにする。既定ではすべて有効（無効化リストは空）。
 *
 * 使い方:
 * ```
 * .\gradlew.bat :app:assembleDebug -Pfpv.disable=validation,mediaObserver
 * ```
 *
 * 注意:
 * - 切り分けが済んだら、このフラグと無効化コードは削除する（恒久的に残さない）。
 * - Release ビルドでも使えるようにしてあるが、配布用ビルドでは必ず空にする。
 */
object PerfFlags {

    /** 起動後の実体検証 (`validateAllFolders`) を無効化する */
    const val VALIDATION = "validation"

    /** MediaStore の変更監視 (ContentObserver) を無効化する */
    const val MEDIA_OBSERVER = "mediaObserver"

    /** 復帰時の自動同期を無効化する */
    const val FOREGROUND_SYNC = "foregroundSync"

    /** タグの読み込みを無効化する */
    const val TAGS = "tags"

    /** 「見つからない画像」件数の読み込みを無効化する */
    const val STALE_COUNT = "staleCount"

    /** 無効化されている機能名の集合。カンマ区切りの文字列から作る */
    private val disabled: Set<String> by lazy { parseDisabled(BuildConfig.DISABLED_FEATURES) }

    /** [name] の機能が無効化されているか */
    fun isDisabled(name: String): Boolean = name in disabled

    /**
     * `-Pfpv.disable` の値を解析する。
     *
     * 空文字・空白・前後のカンマ・重複は無視する。純粋関数にして単体テストできるようにしている。
     */
    fun parseDisabled(value: String?): Set<String> {
        if (value.isNullOrBlank()) return emptySet()
        return value.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }
}
