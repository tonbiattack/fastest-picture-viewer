package com.tonbiattack.fastestpictureviewer.core.ui

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * 画面に表示する文言の参照。
 *
 * ViewModel やリポジトリは Context を持たないため、文言そのものではなく
 * 文字列リソース ID と引数を保持し、表示する側 (Compose / Activity) で
 * 現在のロケールに応じて解決する (Issue #175)。
 */
sealed interface UiText {

    /** 単数形の文字列リソース [resId] を [args] で書式化した文言。 */
    data class Simple(
        @param:StringRes val resId: Int,
        val args: List<Any> = emptyList()
    ) : UiText

    /** 数量に応じて単数形・複数形を切り替える [resId] を [count] で解決する文言。 */
    data class Plural(
        @param:PluralsRes val resId: Int,
        val count: Int,
        val args: List<Any> = emptyList()
    ) : UiText

    companion object {
        /** Context の無い場所から固定文言を作る。 */
        fun of(@StringRes resId: Int): UiText = Simple(resId)

        /** Context の無い場所から引数付きの文言を作る。 */
        fun of(@StringRes resId: Int, vararg args: Any): UiText = Simple(resId, args.toList())

        /** 数量で単数形・複数形が変わる文言を作る。 */
        fun plurals(@PluralsRes resId: Int, count: Int, vararg args: Any): UiText =
            Plural(resId, count, args.toList())
    }
}

/** Compose から現在のロケールで解決する。 */
@Composable
fun UiText.asString(): String = when (this) {
    is UiText.Simple -> stringResource(resId, *args.toTypedArray())
    is UiText.Plural -> pluralStringResource(resId, count, *args.toTypedArray())
}

/** Activity など Compose 以外の画面から現在のロケールで解決する。 */
fun UiText.resolve(context: Context): String = when (this) {
    is UiText.Simple -> context.getString(resId, *args.toTypedArray())
    is UiText.Plural -> context.resources.getQuantityString(resId, count, *args.toTypedArray())
}
