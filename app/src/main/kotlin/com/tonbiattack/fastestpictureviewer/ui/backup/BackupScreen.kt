package com.tonbiattack.fastestpictureviewer.ui.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tonbiattack.fastestpictureviewer.data.BackupData
import androidx.compose.ui.res.stringResource
import com.tonbiattack.fastestpictureviewer.R
import com.tonbiattack.fastestpictureviewer.core.ui.text

/**
 * 復元前の確認ダイアログ (Issue #111)。
 *
 * 取り込み前に「何が追加され、何が上書きされるか」を利用者が確認できるようにする。
 * 表示設定はバックアップの値で上書きされるため、上書き後の実値を出す。
 * 画面から切り離してあるのは、表示内容を Compose テストで固定するため。
 */
@Composable
internal fun RestoreConfirmDialog(
    data: BackupData,
    exportedAtLabel: String?,
    settingsLabel: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val summary = data.summary
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.backup_import_confirm_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(
                        R.string.backup_exported_at,
                        exportedAtLabel ?: stringResource(R.string.common_unknown)
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.backup_import_merge_note),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.backup_import_overwrite_note),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    settingsLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.backup_import_scope_note),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.backup_summary_tags, summary.tags), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.backup_summary_folder_tags, summary.folderTags), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.backup_summary_folder_favorites, summary.favoriteFolders), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.backup_summary_image_favorites, summary.favoriteImages), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.backup_summary_excluded, summary.excludedFolders), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.backup_import_action)) }
        },
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

/**
 * バックアップの書き出し・取り込み画面 (Issue #74)。
 *
 * 保存先・読み込み元は Storage Access Framework でユーザーが選ぶ。
 * 取り込みは内容を確認してから実行し、既存データは消さずにマージする。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    viewModel: BackupViewModel,
    onBack: () -> Unit,
    /** OS の自動バックアップ用の控えの状態表示に使う (Issue #151) */
    autoBackupStore: com.tonbiattack.fastestpictureviewer.data.AutoBackupStore? = null,
    modifier: Modifier = Modifier
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    val context = LocalContext.current
    val resolver = context.contentResolver

    // 書き出し先を選ぶ
    val createLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { resolver.openOutputStream(uri) }
            .getOrNull()
            ?.let { viewModel.export(it) }
    }

    // 読み込み元を選ぶ
    val openLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        // ファイル選択のキャンセル。何も起きないのが正しい
        if (uri == null) return@rememberLauncherForActivityResult
        // 開けなかった理由を黙って捨てると、利用者は何が起きたか分からない
        val stream = runCatching { resolver.openInputStream(uri) }.getOrNull()
        if (stream == null) {
            viewModel.onOpenFailed()
        } else {
            viewModel.prepareImport(stream)
        }
    }

    if (state.pendingImport != null) {
        val data = state.pendingImport
        RestoreConfirmDialog(
            data = data,
            exportedAtLabel = viewModel.exportedAtLabel(data),
            settingsLabel = viewModel.settingsLabel(data.settings).text(),
            onConfirm = viewModel::confirmImport,
            onCancel = viewModel::cancelImport
        )
    }

    state.error?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::clearMessage,
            title = { Text(state.errorTitle.text()) },
            text = { Text(message.text()) },
            confirmButton = {
                TextButton(onClick = viewModel::clearMessage) { Text(stringResource(R.string.common_close)) }
            }
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.backup_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                Text(
                    stringResource(R.string.backup_description),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.backup_tip) +
                        stringResource(R.string.backup_scope_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 最終書き出し日時 (Issue #108)。書き出し忘れに気づけるようにする
                viewModel.lastExportedLabel()?.let { label ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = label.text(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // OS の自動バックアップ用の控えの状態 (Issue #151)。
                // 実行時刻は OS が決めるため、控えの更新日時だけを示す
                viewModel.autoBackupLabel(autoBackupStore)?.let { label ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = label.text(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.height(20.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))

                Text(stringResource(R.string.backup_export_heading), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.backup_export_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { createLauncher.launch(viewModel.suggestedFileName()) },
                    enabled = !state.isExporting && !state.isImporting && state.pendingImport == null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.isExporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.height(0.dp))
                    } else {
                        Text(stringResource(R.string.backup_export_action))
                    }
                }

                Spacer(Modifier.height(20.dp))
                HorizontalDivider()
                Spacer(Modifier.height(16.dp))

                Text(stringResource(R.string.backup_restore_heading), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.backup_restore_description) +
                        stringResource(R.string.backup_restore_keep_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { openLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    enabled = !state.isExporting && !state.isImporting && state.pendingImport == null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (state.isImporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(stringResource(R.string.backup_restore_action))
                    }
                }

                state.message?.let { message ->
                    Spacer(Modifier.height(20.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                message.text(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.height(4.dp))
                            TextButton(
                                onClick = viewModel::clearMessage,
                                modifier = Modifier.align(Alignment.End)
                            ) { Text(stringResource(R.string.common_close)) }
                        }
                    }
                }

                Spacer(Modifier.height(24.dp))
                Text(
                    stringResource(R.string.backup_restore_warning_folder) +
                        stringResource(R.string.backup_restore_warning_uri),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Start
                )
            }
        }
    }
}
