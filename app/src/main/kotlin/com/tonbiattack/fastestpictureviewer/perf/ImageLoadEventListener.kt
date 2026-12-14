package com.tonbiattack.fastestpictureviewer.perf

import android.os.SystemClock
import coil.EventListener
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.Options
import coil.request.SuccessResult
import java.util.concurrent.ConcurrentHashMap

/**
 * Coil の読み込みイベントから、キャッシュの当たり方を判定する (Issue #187)。
 *
 * Coil 2.7 はメモリ/ディスクキャッシュのヒットを直接通知しないため、次の
 * 呼び出しの組み合わせから判定する（docs/benchmark.md に根拠を記載）。
 *
 * | 判定 | 条件 |
 * | --- | --- |
 * | メモリヒット | デコードも取得も走っていない |
 * | ディスクヒット | デコードは走ったが取得（Fetcher）は走っていない |
 * | 元データ取得 | 取得（Fetcher）が走った |
 *
 * この判定は Coil の内部実装（EngineInterceptor がメモリ→ディスクの順に見る）
 * に依存する。Coil を更新したら判定が変わっていないか確認すること。
 */
class ImageLoadEventListener : EventListener {

    /** 1 リクエスト分の途中経過 */
    private class State(
        val surface: ImageLoadSurface,
        val bytes: Long,
        val mediaId: Long?,
        val key: String?,
        val startedAt: Long
    ) {
        /** 最初にデコードか取得が始まった時刻。0 ならまだ */
        var firstWorkAt = 0L

        /** デコード開始時刻。0 ならデコード中でない */
        var decodeStartedAt = 0L

        /** このリクエストで使ったデコード時間の合計 */
        var decodeMs = 0L

        /** デコードが走ったか */
        var decoded = false

        /** 取得（Fetcher）が走ったか */
        var fetched = false
    }

    private val states = ConcurrentHashMap<ImageRequest, State>()

    override fun onStart(request: ImageRequest) {
        if (!ImageLoadTrace.enabled) return
        val parameters = request.parameters
        states[request] = State(
            surface = ImageLoadSurface.fromWire(parameters.value<String>(PARAM_SURFACE)),
            bytes = parameters.value<Long>(PARAM_BYTES) ?: 0L,
            mediaId = parameters.value<Long>(PARAM_MEDIA_ID),
            key = parameters.value<String>(PARAM_CACHE_KEY),
            startedAt = SystemClock.elapsedRealtime()
        )
    }

    override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) {
        val state = states[request] ?: return
        val now = SystemClock.elapsedRealtime()
        state.decoded = true
        if (state.firstWorkAt == 0L) state.firstWorkAt = now
        state.decodeStartedAt = now
    }

    override fun decodeEnd(
        request: ImageRequest,
        decoder: Decoder,
        options: Options,
        result: DecodeResult?
    ) {
        val state = states[request] ?: return
        if (state.decodeStartedAt > 0L) {
            state.decodeMs += SystemClock.elapsedRealtime() - state.decodeStartedAt
            state.decodeStartedAt = 0L
        }
    }

    override fun fetchStart(request: ImageRequest, fetcher: Fetcher, options: Options) {
        val state = states[request] ?: return
        val now = SystemClock.elapsedRealtime()
        state.fetched = true
        if (state.firstWorkAt == 0L) state.firstWorkAt = now
    }

    override fun onSuccess(request: ImageRequest, result: SuccessResult) {
        val state = states.remove(request) ?: return
        val resultKind = when {
            !state.decoded && !state.fetched -> ImageLoadResult.MEMORY
            !state.fetched -> ImageLoadResult.DISK
            else -> ImageLoadResult.SOURCE
        }
        finish(request, state, resultKind)
    }

    override fun onCancel(request: ImageRequest) {
        val state = states.remove(request) ?: return
        finish(request, state, ImageLoadResult.CANCELLED)
    }

    override fun onError(request: ImageRequest, result: ErrorResult) {
        val state = states.remove(request) ?: return
        finish(request, state, ImageLoadResult.ERROR)
    }

    private fun finish(request: ImageRequest, state: State, result: ImageLoadResult) {
        val now = SystemClock.elapsedRealtime()
        val total = now - state.startedAt
        val wait = if (state.firstWorkAt > 0L) state.firstWorkAt - state.startedAt else total
        // キャンセルされたリクエストのデコード時間も、その時点までの値として記録する
        val decode = if (state.decodeStartedAt > 0L) {
            state.decodeMs + (now - state.decodeStartedAt)
        } else {
            state.decodeMs
        }
        ImageLoadTrace.onRecord(
            ImageLoadRecord(
                surface = state.surface,
                result = result,
                totalMs = total,
                waitMs = wait,
                decodeMs = decode,
                bytes = state.bytes,
                key = state.key,
                mediaId = state.mediaId
            )
        )
    }

    /** リクエストに付けるパラメータ名。個人情報（URI・ファイル名）は付けない */
    companion object {
        const val PARAM_SURFACE = "fpv_surface"
        const val PARAM_BYTES = "fpv_bytes"
        const val PARAM_MEDIA_ID = "fpv_media_id"
        const val PARAM_CACHE_KEY = "fpv_cache_key"
    }
}



