package com.tonbiattack.fastestpictureviewer.perf

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import coil.annotation.ExperimentalCoilApi
import com.tonbiattack.fastestpictureviewer.FastestPictureViewerApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 計測の制御用レシーバ (Issue #187)。**debug ビルドにだけ入る**。
 *
 * adb から次のように操作する（scripts/perf/scenarios.ps1 が使う）:
 *
 * ```
 * adb shell am broadcast -a com.tonbiattack.fastestpictureviewer.perf.CONTROL \
 *     --es command begin --es scenario grid_scroll
 * adb shell am broadcast ... --es command end
 * adb shell am broadcast ... --es command clear_cache
 * ```
 *
 * 画像・ファイル名は扱わない。キャッシュのクリアは Coil のメモリ/ディスクだけで、
 * Room のメタ情報や利用者のお気に入り・タグには触らない (Issue #111)。
 */
class PerfControlReceiver : BroadcastReceiver() {

    @OptIn(ExperimentalCoilApi::class)
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CONTROL) return
        val application = context.applicationContext as? FastestPictureViewerApplication
        val command = intent.getStringExtra(EXTRA_COMMAND).orEmpty()
        val scenario = intent.getStringExtra(EXTRA_SCENARIO).orEmpty()

        if (command == COMMAND_CLEAR_CACHE) {
            // ディスク I/O を伴うため、結果を待つ
            val pending = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val container = application?.container
                    if (container == null) {
                        log("control cmd=clear_cache ok=false reason=no_container")
                    } else {
                        container.clearImageCaches()
                        log("control cmd=clear_cache ok=true")
                    }
                } finally {
                    pending.finish()
                }
            }
            return
        }

        when (command) {
            COMMAND_BEGIN -> {
                ImageLoadTrace.begin(scenario.ifBlank { "unnamed" })
                log("control cmd=begin scenario=${ImageLoadTrace.scenario} ok=true")
            }
            COMMAND_END -> {
                ImageLoadTrace.end()
                log("control cmd=end ok=true")
            }
            COMMAND_DUMP -> {
                dumpCacheSizes(application)
                ImageLoadTrace.dump()
                log("control cmd=dump ok=true")
            }
            COMMAND_RESET -> {
                ImageLoadTrace.reset()
                log("control cmd=reset ok=true")
            }
            else -> log("control cmd=${command.ifBlank { "-" }} ok=false reason=unknown_command")
        }
    }

    /** キャッシュの使用量と上限を記録する。削除回数は Coil 2 では取得できない */
    @OptIn(ExperimentalCoilApi::class)
    private fun dumpCacheSizes(application: FastestPictureViewerApplication?) {
        val loader = application?.imageLoader ?: return
        val memory = loader.memoryCache
        val disk = loader.diskCache
        ImageLoadTrace.onCacheSizes(
            memorySize = memory?.size ?: 0,
            memoryMax = memory?.maxSize ?: 0,
            diskSize = disk?.size ?: 0L,
            diskMax = disk?.maxSize ?: 0L
        )
    }

    private fun log(message: String) {
        runCatching { Log.i(ImageLoadTrace.TAG, message) }
    }

    companion object {
        /** レシーバの action。scripts と合わせること */
        const val ACTION_CONTROL = "com.tonbiattack.fastestpictureviewer.perf.CONTROL"

        const val EXTRA_COMMAND = "command"
        const val EXTRA_SCENARIO = "scenario"

        const val COMMAND_BEGIN = "begin"
        const val COMMAND_END = "end"
        const val COMMAND_DUMP = "dump"
        const val COMMAND_RESET = "reset"
        const val COMMAND_CLEAR_CACHE = "clear_cache"
    }
}
