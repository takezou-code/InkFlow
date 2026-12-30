package com.vic.inkflow.ui

import kotlin.math.hypot

/**
 * Variable-width ink for the iOS canvas (M3).
 *
 * Every sample gets a drawn width from the shared [com.vic.inkflow.util.InkWidthModel]:
 *  - pressure path when a stylus reports pressure (Apple Pencil → 0..1),
 *  - velocity path otherwise (finger / pressureless stylus), the same curve the
 *    tablet's fallback uses.
 *
 * The canvas renders the envelope the same way Android does — a polyline of
 * round-capped segments whose width follows the sample width.
 */
object IosInkController {

    /**
     * Builds a stroke from raw pointer samples (page fractions), applying the
     * width model sample by sample.
     *
     * @param pressures normalised 0..1 pressure per sample (same length as
     *   [points]); null entries mean "no pressure" and fall back to velocity.
     * @param dtMs time deltas per sample (same length as [points]).
     */
    fun buildStroke(
        colorArgb: Int,
        baseWidth: Float,
        points: List<Pair<Float, Float>>,
        widthPx: Float,
        heightPx: Float,
        dtMs: List<Long>? = null,
        pressures: List<Float?>? = null,
        isHighlighter: Boolean = false
    ): IosStroke {
        val out = ArrayList<IosSample>(points.size)
        var previous: IosSample? = null
        for (i in points.indices) {
            val (fx, fy) = points[i]
            val xPx = fx * widthPx
            val yPx = fy * heightPx
            val prev = previous
            val pressure = pressures?.getOrNull(i)
            val w = when {
                prev == null -> if (pressure != null) {
                    com.vic.inkflow.util.InkWidthModel.widthForPressure(
                        previousWidth = baseWidth,
                        baseWidth = baseWidth,
                        pressure = pressure,
                        isHighlighter = isHighlighter
                    )
                } else baseWidth
                pressure != null -> com.vic.inkflow.util.InkWidthModel.widthForPressure(
                    previousWidth = prev.w,
                    baseWidth = baseWidth,
                    pressure = pressure,
                    isHighlighter = isHighlighter
                )
                else -> {
                    val distPx = hypot(xPx - prev.x * widthPx, yPx - prev.y * heightPx)
                    val dt = dtMs?.getOrNull(i) ?: 16L
                    com.vic.inkflow.util.InkWidthModel.widthFor(
                        distPx = distPx,
                        dtMs = dt,
                        previousWidth = prev.w,
                        baseWidth = baseWidth,
                        isHighlighter = isHighlighter
                    )
                }
            }
            val sample = IosSample(fx, fy, w)
            out.add(sample)
            previous = sample
        }
        return IosStroke(colorArgb, baseWidth, out, isHighlighter)
    }

    /** Draws one stroke's variable-width envelope via [drawSegment]. */
    inline fun render(stroke: IosStroke, drawSegment: (x0: Float, y0: Float, x1: Float, y1: Float, width: Float) -> Unit) {
        val pts = stroke.points
        if (pts.size < 2) return
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            // width is in the same unit as the stroke's base width: keep the wider end.
            drawSegment(a.x, a.y, b.x, b.y, maxOf(a.w, b.w))
        }
    }
}
