package com.tonbiattack.fastestpictureviewer.core.util

/**
 * MediaStore の RELATIVE_PATH からフォルダ表示名・フォルダ識別子を導出するユーティリティ。
 *
 * フォルダ識別子は「ボリューム名 + relative path」の複合キーとし、
 * 内部ストレージと SD カードで同名フォルダがあっても衝突しないようにする。
 */
object FolderKeys {

    /**
     * フォルダ識別子を生成する。
     * 例: volume="external_primary", relativePath="Pictures/DCIM/" → "external_primary:Pictures/DCIM/"
     */
    fun create(volumeName: String, relativePath: String): String =
        "$volumeName:$relativePath"

    /**
     * 除外判定用に相対パスを末尾スラッシュへ正規化する。
     * 空文字はボリューム直下を表すためそのまま返す。
     */
    fun normalizeRelativePath(relativePath: String): String = when {
        relativePath.isEmpty() -> ""
        relativePath.endsWith("/") -> relativePath
        else -> "$relativePath/"
    }
}

/**
 * RELATIVE_PATH の最終セグメントからフォルダ表示名を作る。
 * 例: "Pictures/vacation/" → "vacation"。
 *
 * ルート（セグメントが無い）の場合は空文字を返す (Issue #175)。
 * 表示名「(ルートフォルダ)」は言語ごとに変わるため、表示側で
 * `ui/common/folderNameLabel` を使って解決する。データ層は文言を持たない。
 */
object FolderNames {

    fun parse(relativePath: String): String {
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        return segments.lastOrNull() ?: ""
    }

    /** フォルダ識別子 ("volume:relativePath") からフォルダ名を取り出す */
    fun fromFolderKey(folderKey: String): String {
        val relativePath = folderKey.substringAfter(':', missingDelimiterValue = "")
        return parse(relativePath)
    }
}
