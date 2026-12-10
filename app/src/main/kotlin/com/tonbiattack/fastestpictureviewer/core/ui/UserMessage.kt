package com.tonbiattack.fastestpictureviewer.core.ui

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * 画面に出す文言を、**表示する時点の言語**で組み立てるための入れ物 (Issue #175)。
 *
 * リポジトリやドメイン層は Context を持たない（テストしやすさのため）。
 * そのため文言そのものではなくリソース ID を持ち回り、Composable 側で解決する。
 * こうすることで、アプリの言語を切り替えたときに文言も追従する。
 */
sealed interface UserMessage {

    /** 通常の文字列。`args` は書式引数（%1$s 等） */
    class Text(
        @param:StringRes val resId: Int,
        vararg val args: Any
    ) : UserMessage

    /** 件数に応じて単数・複数を切り替える文字列。件数は `count` で渡す */
    data class Plural(
        @param:PluralsRes val resId: Int,
        val count: Int
    ) : UserMessage

    /** 複数の文言を連結した 1 つのメッセージ。[separator] で区切る */
    data class Group(val messages: List<UserMessage>, val separator: String = " ") : UserMessage
}

/** Context から文言を解決する。通知やテストなど Composable 以外で使う */
fun UserMessage.resolve(context: Context): String = when (this) {
    is UserMessage.Text ->
        if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
    is UserMessage.Plural -> context.resources.getQuantityString(resId, count, count)
    is UserMessage.Group -> messages.joinToString(separator) { it.resolve(context) }
}

/** Composable 内で文言を解決する */
@Composable
fun UserMessage.text(): String = when (this) {
    is UserMessage.Text ->
        if (args.isEmpty()) stringResource(resId) else stringResource(resId, *args)
    is UserMessage.Plural -> pluralStringResource(resId, count, count)
    is UserMessage.Group -> buildString {
        messages.forEachIndexed { index, message ->
            if (index > 0) append(separator)
            append(message.text())
        }
    }
}
