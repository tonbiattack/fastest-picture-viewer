package com.tonbiattack.fastestpictureviewer.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException

/**
 * 自動書き出しの保存先ファイル 1 件分の情報 (Issue #191)。
 *
 * 世代管理では「どのファイルを残し、どれを消すか」だけを決められればよいため、
 * 名前・更新日時・サイズだけを持つ。
 */
data class AutoExportFile(
    val name: String,
    /** 最終更新日時 (エポック秒)。取れない場合は 0 */
    val lastModifiedSec: Long = 0L,
    val sizeBytes: Long = 0L
)

/**
 * 自動書き出しの保存先（SAF のフォルダ）を操作する口 (Issue #191)。
 *
 * 実装を差し替えられるようにして、Coordinator の判断と世代管理を
 * 実機や SAF 無しでテストできるようにする。
 */
interface AutoExportDirectory {

    /**
     * 書き込みできる状態か。
     *
     * SD カードの取り外し・権限の失効・フォルダの削除をここで検出する。
     * 例外は投げない（呼び出し側は「使えない」として扱う）。
     */
    fun isWritable(): Boolean

    /** 既存の自動書き出しファイル。順序は保証しない */
    fun listBackups(): List<AutoExportFile>

    /**
     * 新しいファイルを作って書き出す。
     *
     * 同名ファイルが既にあれば消してから作り直す。
     * 書き込みの途中で失敗した場合は、途中まで書いたファイルを消してから例外を投げる
     * （壊れたファイルを世代として残さない）。
     */
    fun writeBackup(fileName: String, json: String)

    /** 名前を指定して消す。失敗しても例外にしない */
    fun delete(fileName: String)
}

/**
 * Storage Access Framework のフォルダを [AutoExportDirectory] として扱う実装 (Issue #191)。
 *
 * `androidx.documentfile` は使わず、フレームワークの [DocumentsContract] だけを使う。
 * 依存を増やさずに、他の写真アプリと同じ「フォルダを選ぶ」操作で保存先を決められる。
 */
class SafAutoExportDirectory(
    private val resolver: ContentResolver,
    private val treeUri: Uri
) : AutoExportDirectory {

    /** ツリー URI から、フォルダ自身を指すドキュメント URI を作る */
    private fun treeDocumentUri(): Uri = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri)
    )

    /**
     * 選択時の「書き込み可能」な権限が残っているか。
     *
     * 再起動後も使えるのは `takePersistableUriPermission` で保持した権限だけ。
     * 権限が失効していれば、フォルダを開かずに「使えない」と判断できる。
     */
    private fun hasPersistedWritePermission(): Boolean = runCatching {
        resolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }
    }.getOrDefault(false)

    override fun isWritable(): Boolean {
        if (!hasPersistedWritePermission()) return false
        // 権限が残っていても、フォルダ自体が消えている・SD が抜けていることがある。
        // 実際にフォルダの行が引けるかまで確認する
        return runCatching {
            resolver.query(
                treeDocumentUri(),
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null
            )?.use { it.moveToFirst() } == true
        }.getOrDefault(false)
    }

    override fun listBackups(): List<AutoExportFile> {
        val files = mutableListOf<AutoExportFile>()
        runCatching {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri)
            )
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_SIZE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0) ?: continue
                    if (!isBackupFileName(name)) continue
                    files += AutoExportFile(
                        name = name,
                        lastModifiedSec = if (cursor.isNull(1)) 0L else cursor.getLong(1) / 1000L,
                        sizeBytes = if (cursor.isNull(2)) 0L else cursor.getLong(2)
                    )
                }
            }
        }
        return files
    }

    override fun writeBackup(fileName: String, json: String) {
        // 同じ名前が既にあれば消す（毎秒単位の名前なので通常は起きないが、時計の巻き戻し等に備える）
        findDocumentUri(fileName)?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }

        val created = DocumentsContract.createDocument(
            resolver,
            treeDocumentUri(),
            BACKUP_MIME_TYPE,
            fileName
        ) ?: throw IOException("cannot create the backup file")

        try {
            val stream = resolver.openOutputStream(created, "wt")
                ?: throw IOException("cannot open the backup file")
            stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            // 途中まで書いたファイルは世代として残さない。
            // 既存の正常なバックアップには触れていないため、失敗しても失われない
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
    }

    override fun delete(fileName: String) {
        val uri = findDocumentUri(fileName) ?: return
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }

    /** フォルダ直下から、名前が一致するドキュメントの URI を探す */
    private fun findDocumentUri(fileName: String): Uri? = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            ),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                if (name == fileName) {
                    val id = cursor.getString(0) ?: return@use null
                    return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                }
            }
            null
        }
    }.getOrNull()

    companion object {
        /** 自動書き出しファイル名の接頭辞。世代管理はこの名前だけを対象にする */
        const val FILE_PREFIX = "pictobi-backup-"

        private const val BACKUP_MIME_TYPE = "application/json"

        /** 自動書き出しが作るファイルか（利用者が置いた別の JSON を消さないため） */
        fun isBackupFileName(name: String): Boolean =
            name.startsWith(FILE_PREFIX) && name.endsWith(".json")
    }
}
