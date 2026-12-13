package com.tonbiattack.fastestpictureviewer.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.tonbiattack.fastestpictureviewer.MainActivity
import com.tonbiattack.fastestpictureviewer.R

/**
 * 自動書き出しの失敗を利用者へ知らせる口 (Issue #191)。
 *
 * 保存先が使えないまま黙って止まると、利用者は「書き出せている」と思い込む。
 * 一度だけ知らせて自動書き出しを止める、という仕様の「知らせる」側を担う。
 * テストでは差し替えられるようインターフェースにする。
 */
fun interface AutoExportNotifier {

    /** 失敗を知らせる。失敗しても例外にしない */
    fun notifyFailure()

    companion object {
        /** 何もしない実装（テスト・通知が使えない場合） */
        val None = AutoExportNotifier { }
    }
}

/**
 * Android の通知で知らせる実装 (Issue #191)。
 *
 * Android 13 以降は POST_NOTIFICATIONS の許可が必要。許可が無い場合は
 * 通知を出さずに戻る（画面側のエラー表示で状況は伝わる）。
 */
class AndroidAutoExportNotifier(context: Context) : AutoExportNotifier {

    private val appContext = context.applicationContext

    override fun notifyFailure() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // 許可が無ければ通知は出せない。例外にはしない
            return
        }
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)

        val contentIntent = PendingIntent.getActivity(
            appContext,
            0,
            Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(appContext.getString(R.string.auto_export_failed_title))
            .setContentText(appContext.getString(R.string.auto_export_failed_body))
            .setStyle(
                Notification.BigTextStyle()
                    .bigText(appContext.getString(R.string.auto_export_failed_body))
            )
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun ensureChannel(manager: NotificationManager) {
        // 同じ ID で作り直しても設定は変わらないため、毎回呼んでよい
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                appContext.getString(R.string.auto_export_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = appContext.getString(R.string.auto_export_channel_description)
            }
        )
    }

    private companion object {
        const val CHANNEL_ID = "auto_export"
        const val NOTIFICATION_ID = 191
    }
}
