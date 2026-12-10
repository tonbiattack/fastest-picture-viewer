package com.tonbiattack.fastestpictureviewer.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.tonbiattack.fastestpictureviewer.R

/**
 * フォルダ名を画面に出す形に整える (Issue #175)。
 *
 * データ層はルートのフォルダ名を空文字で持つ（言語に依存しない）。
 * 表示するときにだけ、言語ごとの「(ルートフォルダ)」を補う。
 */
@Composable
fun folderNameLabel(folderName: String): String =
    if (folderName.isBlank()) stringResource(R.string.root_folder) else folderName
