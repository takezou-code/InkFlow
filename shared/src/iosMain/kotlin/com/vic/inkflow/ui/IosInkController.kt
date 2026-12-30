package com.vic.inkflow.ui

import kotlin.math.hypot

/**
 * Variable-width ink for the iOS canvas (M3).
 *
 * Every sample gets a drawn width from the shared [com.vic.inkflow.util.InkWidthModel]
 * (velocity path; [IosSample.w]); the canvas renders the envelope the same way
 * Android does — a polyline of round-capped segments whose radius follows the
 * sample width. Keeping this here (not in the Composable) means the width rule
 * is testable and the UI stays a pure projection of [IosStroke].
 */
object IosInkController {

    /**
     * Builds a stroke from raw pointer samples (page fractions), applying the
     * velocity width model sample by sample.
     */
    fun buildStroke(
        colorArgb: Int,
        baseWidth: Float,
        points: List<Pair<Float, Float>>,
        widthPx: Float,
        heightPx: Float,
        dtMs: List<Long>? = null
    ): IosStroke {
        val out = ArrayList<IosSample>(points.size)
        var previous: IosSample? = null
        for (i in points.indices) {
            val (fx, fy) = points[i]
            val xPx = fx * widthPx
            val yPx = fy * heightPx
            val prev = previous
            val w = if (prev == null) {
                baseWidth
            } else {
                val distPx = hypot(xPx - prev.x * widthPx, yPx - prev.y * heightPx)
                val dt = dtMs?.getOrNull(i) ?: 16L
                com.vic.inkflow.util.InkWidthModel.widthFor(
                    distPx = distPx,
                    dtMs = dt,
                    previousWidth = prev.w,
                    baseWidth = baseWidth,
                    isHighlighter = false
                )
            }
            val sample = IosSample(fx, fy, w)
            out.add(sample)
            previous = sample
        }
        return IosStroke(colorArgb, baseWidth, out)
    }

    /** Draws one stroke's variable-width envelope via [drawSegment]. */
    inline fun render(stroke: IosStroke, drawSegment: (x0: Float, y0: Float, x1: Float, y1: Float, width: Float) -> Unit) {
        val pts = stroke.points
        if (pts.size < 2) return
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            // width is in page-fraction-relative points: keep the wider end.
            drawSegment(a.x, a.y, b.x, b.y, maxOf(a.w, b.w))
        }
    }
}
