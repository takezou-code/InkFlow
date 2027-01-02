package com.vic.inkflow.ui

import androidx.compose.ui.graphics.Path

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

/**
 * Smooth path through the samples for the pen (a cubic per segment, Catmull-Rom
 * style control points). Used by the canvas to draw anti-aliased pen strokes
 * with a single width; per-sample pressure widths still go through [render].
 */
fun buildSmoothPath(stroke: IosStroke, w: Float, h: Float): Path {
    val pts = stroke.points
    val path = Path()
    if (pts.size < 2) return path
    val n = pts.size
    val x = FloatArray(n) { pts[it].x * w }
    val y = FloatArray(n) { pts[it].y * h }
    path.moveTo(x[0], y[0])
    if (n == 2) {
        path.lineTo(x[1], y[1])
        return path
    }
    for (i in 0 until n - 1) {
        val x0 = x[i]; val y0 = y[i]
        val x1 = x[i + 1]; val y1 = y[i + 1]
        val mx0 = if (i == 0) x0 else (x[i - 1] + x0) / 2f
        val my0 = if (i == 0) y0 else (y[i - 1] + y0) / 2f
        val mx1 = if (i == n - 2) x1 else (x0 + x1) / 2f
        val my1 = if (i == n - 2) y1 else (y0 + y1) / 2f
        path.cubicTo(mx0 + (x0 - mx0), my0 + (y0 - my0), mx1, my1, x1, y1)
    }
    return path
}
