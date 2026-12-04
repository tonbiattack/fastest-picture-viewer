package com.tonbiattack.fastestpictureviewer.ui.grid

import kotlin.math.roundToInt

/**
 * ピンチ操作で変化させるグリッド列数の計算 (Issue #45 / Issue #163)。
 *
 * ピンチイン (2本指を近づける = scale < 1) で列数を増やし、
 * ピンチアウト (scale > 1) で列数を減らす。
 *
 * Issue #163 で「指を離したら保存する」挙動に変えたため、
 * 連続した変化で列数が暴れないよう [ColumnPinchSession] が閾値とヒステリシスを持つ。
 */
object PinchColumnMath {

    /** 列数の下限。1 列まで縮められる (Issue #163) */
    const val MIN_COLUMN_COUNT = 1

    /** 列数の上限。8 列まで増やせる (Issue #163) */
    const val MAX_COLUMN_COUNT = 8

    /**
     * 1 段階列数が変わるのに必要な拡大率の変化。
     * 小さすぎると僅かな指の動きで列数が暴れ、大きすぎると操作しにくい。
     */
    const val STEP_RATIO = 0.18f

    /**
     * 段階の境界を越えてから確定するまでの余裕 (ヒステリシス)。
     *
     * 境界のすぐ上で指が細かく震えても列数が往復しないよう、
     * 1 段階 + この値だけ動かさないと次の段階へ進まない。
     */
    const val HYSTERESIS_STEPS = 0.35f

    /**
     * ピンチ中の累積拡大率から一時的な列数を求める。
     *
     * 閾値のみでヒステリシスを持たない簡易版。指を離すまでに段階を確定させる
     * ジェスチャーでは [ColumnPinchSession] を使う。
     *
     * @param baseColumns 保存済みの列数 (操作前の基準)
     * @param cumulativeScale ピンチ開始からの累積拡大率 (1.0 = 変化なし)
     */
    fun targetColumns(baseColumns: Int, cumulativeScale: Float): Int {
        val base = baseColumns.coerceIn(MIN_COLUMN_COUNT, MAX_COLUMN_COUNT)
        if (!cumulativeScale.isFinite() || cumulativeScale <= 0f) return base
        // ピンチインで 1/scale が大きくなり、列数が増える方向へ段階的に動く
        val steps = ((1f / cumulativeScale) - 1f) / STEP_RATIO
        return (base + steps.roundToInt()).coerceIn(MIN_COLUMN_COUNT, MAX_COLUMN_COUNT)
    }
}

/**
 * 1 回のピンチ操作 (指を置いてから離すまで) の列数を段階的に決める (Issue #163)。
 *
 * - 累積拡大率が 1 段階分 (+ヒステリシス) を超えるたびに列数を 1 つ変える
 * - 上下限に達したら、そこから逆方向へ戻すときに余分な操作を要求しない
 * - ジェスチャーごとに作り直す前提。状態は保持しない
 *
 * @param baseColumns ピンチ開始時点の保存済み列数
 */
class ColumnPinchSession(
    baseColumns: Int,
    private val minColumns: Int = PinchColumnMath.MIN_COLUMN_COUNT,
    private val maxColumns: Int = PinchColumnMath.MAX_COLUMN_COUNT
) {

    private val base = baseColumns.coerceIn(minColumns, maxColumns)

    /** 基準から何段階動いたか。負なら列数が減る方向 */
    private var appliedSteps = 0

    /** 現在の列数。ピンチ中はこれをプレビューとして使う */
    var columns: Int = base
        private set

    /**
     * 累積拡大率を渡し、確定した列数を返す。
     *
     * @param cumulativeScale ピンチ開始からの累積拡大率 (1.0 = 変化なし)
     */
    fun onZoom(cumulativeScale: Float): Int {
        if (!cumulativeScale.isFinite() || cumulativeScale <= 0f) return columns
        val rawSteps = ((1f / cumulativeScale) - 1f) / PinchColumnMath.STEP_RATIO
        val next = when {
            rawSteps >= appliedSteps + 1 + PinchColumnMath.HYSTERESIS_STEPS -> appliedSteps + 1
            rawSteps <= appliedSteps - 1 - PinchColumnMath.HYSTERESIS_STEPS -> appliedSteps - 1
            else -> appliedSteps
        }
        if (next == appliedSteps) return columns
        appliedSteps = next
        columns = (base + appliedSteps).coerceIn(minColumns, maxColumns)
        // 上下限で頭打ちになった分は段階数に反映し、
        // 逆方向へ戻すときに余分な操作を要求しないようにする
        appliedSteps = columns - base
        return columns
    }

    /** ジェスチャーを取り消して基準の列数へ戻す */
    fun reset() {
        appliedSteps = 0
        columns = base
    }
}
