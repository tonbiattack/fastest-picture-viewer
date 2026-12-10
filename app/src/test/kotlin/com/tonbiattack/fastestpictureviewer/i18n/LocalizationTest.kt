package com.tonbiattack.fastestpictureviewer.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.regex.Pattern

/**
 * 多言語対応の規約を機械的に検証する (Issue #175)。
 *
 * 3 つを確認する。
 * 1. Kotlin のソースに日本語の表示文言が残っていないこと（文字列リソースへ移行済みか）
 * 2. 英語（values）と日本語（values-ja）で文字列リソースのキーがそろっていること
 * 3. 書式指定子（%1$s など）の種類と個数が両言語で一致すること
 *
 * コンパイル後のリソースではなく XML を直接読む。キーの欠落は
 * 実行時に既定言語へフォールバックしてしまい、気づきにくいため。
 */
class LocalizationTest {

    private val root: File = findProjectRoot()

    private fun findProjectRoot(): File {
        // 単体テストの作業ディレクトリはモジュール（app）配下になる
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src/main/res").isDirectory) return dir
            dir = dir.parentFile
        }
        throw IllegalStateException("プロジェクトのルートが見つからない")
    }

    private val japanese = Pattern.compile("[\\u3040-\\u30ff\\u4e00-\\u9fff]")

    private val stringLiteral = Pattern.compile("\"([^\"\\\\\\n]*(?:\\\\.[^\"\\\\\\n]*)*)\"")

    @Test
    fun `ソースコードに日本語の表示文言が残っていない`() {
        val offenders = mutableListOf<String>()

        File(root, "app/src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { index, raw ->
                    val line = raw.trim()
                    // コメント行は日本語でよい
                    if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) return@forEachIndexed
                    // 行末コメントを落としてから文字列リテラルを見る
                    val code = line.substringBefore("//")
                    val match = stringLiteral.matcher(code)
                    while (match.find()) {
                        if (japanese.matcher(match.group(1) ?: "").find()) {
                            val rel = file.relativeTo(root).path
                            offenders += "$rel:${index + 1}: ${line.take(80)}"
                        }
                    }
                }
            }

        assertTrue(
            "文字列リソース化されていない日本語文言がある:\n" + offenders.joinToString("\n"),
            offenders.isEmpty()
        )
    }

    private fun resourceDir(qualifier: String): File =
        File(root, "app/src/main/res/$qualifier")

    /** strings_*.xml から string / plurals のキーを集める */
    private fun keysByFile(qualifier: String): Map<String, Set<String>> =
        resourceDir(qualifier).listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.startsWith("strings") && it.extension == "xml" }
            .associate { file ->
                val text = file.readText()
                val keys = Regex("<(?:string|plurals)\\s+name=\"([^\"]+)\"").findAll(text)
                    .map { it.groupValues[1] }
                    .toSet()
                file.name to keys
            }

    @Test
    fun `英語と日本語でキーがそろっている`() {
        val english = keysByFile("values")
        val japanese = keysByFile("values-ja")

        assertTrue("英語の文字列リソースが無い", english.isNotEmpty())
        assertEquals("ファイル構成が違う", english.keys.sorted(), japanese.keys.sorted())

        english.keys.sorted().forEach { file ->
            val englishKeys = english.getValue(file)
            val japaneseKeys = japanese.getValue(file)
            val missingInJapanese = (englishKeys - japaneseKeys).sorted()
            val missingInEnglish = (japaneseKeys - englishKeys).sorted()

            assertTrue("$file: 日本語に無いキー $missingInJapanese", missingInJapanese.isEmpty())
            assertTrue("$file: 英語に無いキー $missingInEnglish", missingInEnglish.isEmpty())
        }
    }

    private fun formatSpecifiers(text: String): List<String> =
        // plurals は単数・複数の両方を 1 つの文字列として扱うため、重複は除いて比較する
        Regex("%(\\d+)\\$([sd])").findAll(text)
            .map { it.groupValues[1] + it.groupValues[2] }
            .toSortedSet()
            .toList()

    private fun entries(qualifier: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        resourceDir(qualifier).listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.startsWith("strings") && it.extension == "xml" }
            .forEach { file ->
                val text = file.readText()
                Regex("<string\\s+name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
                    .findAll(text)
                    .forEach { result[it.groupValues[1]] = it.groupValues[2] }
                Regex("<plurals\\s+name=\"([^\"]+)\"[^>]*>(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL)
                    .findAll(text)
                    .forEach { result[it.groupValues[1]] = it.groupValues[2] }
            }
        return result
    }

    @Test
    fun `書式指定子が両言語で一致する`() {
        val english = entries("values")
        val japanese = entries("values-ja")
        val problems = mutableListOf<String>()

        english.forEach { (key, englishText) ->
            val japaneseText = japanese[key]
            if (japaneseText == null) {
                problems += "$key: 日本語が無い"
                return@forEach
            }
            val englishArgs = formatSpecifiers(englishText)
            val japaneseArgs = formatSpecifiers(japaneseText)
            if (englishArgs != japaneseArgs) {
                problems += "$key: 英語=$englishArgs 日本語=$japaneseArgs"
            }
        }

        assertTrue("書式指定子が一致しない:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
