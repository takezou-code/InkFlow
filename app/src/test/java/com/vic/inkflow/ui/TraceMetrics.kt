package com.vic.inkflow.ui

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Offline analyzer for [com.vic.inkflow.util.TraceRecorder] output
 * (`InkFlowTrace` logcat lines). Test-only: it never ships in the app.
 *
 * The recorder writes one `F t=… n=… cx=… cy=… span=… st=… o=… idx=… off=… px=… z=…`
 * line per applied frame, preceded by a `S kind=… nframes=… dropped=…` header.
 * `cx/cy` is the finger centroid, `off` the list scroll offset and `px` the
 * horizontal pan offset **after** the write, so fidelity = content px / finger px.
 */
internal data class TraceFrame(
    val t: Long, val n: Int, val cx: Float, val cy: Float, val span: Float,
    val state: String, val out: String,
    val idx: Int, val off: Int, val panX: Float, val zoom: Float,
)

/**
 * Aggregate metrics of one gesture.
 *
 * Sign conventions: `off` is a scroll offset, so it runs **opposite** the finger
 * during a natural vertical pan; `vertFidelity = −Δoff/Δcy` is therefore +1 for
 * perfect 1:1 tracking (and `horizFidelity = ΔpanX/Δcx` likewise). The magnitude
 * is the fidelity; a sign flip means content ran away from the finger.
 */
internal data class TraceSummary(
    val frames: Int,
    /** Finger first moved → content first moved, in ms; -1 when not measurable. */
    val engagementLagMs: Long,
    /** ΔpanX / Δcx over consecutive single-finger frames; NaN when no sample. */
    val horizFidelity: Float,
    /** −Δoff / Δcy within one page index; NaN when no sample. */
    val vertFidelity: Float,
    /** RMS of per-frame residuals (finger delta minus applied delta), px. */
    val jitterPx: Float,
    val pageIndexChanges: Int,
    /** |Δoff| + |ΔpanX| accumulated after the last frame with fingers down. */
    val postReleasePx: Float,
)

/** Parses `F …` lines; the `S …` header, garbage and lines missing fields are skipped. */
internal fun parseTrace(lines: List<String>): List<TraceFrame> {
    val out = ArrayList<TraceFrame>()
    for (line in lines) {
        val trimmed = line.trim()
        if (!trimmed.startsWith("F ")) continue
        val fields = HashMap<String, String>()
        for (token in trimmed.split(WHITESPACE)) {
            val eq = token.indexOf('=')
            if (eq <= 0) continue
            fields[token.substring(0, eq)] = token.substring(eq + 1)
        }
        val t = fields["t"]?.toLongOrNull() ?: continue
        val n = fields["n"]?.toIntOrNull() ?: continue
        val cx = fields["cx"]?.toFloatOrNull() ?: continue
        val cy = fields["cy"]?.toFloatOrNull() ?: continue
        val idx = fields["idx"]?.toIntOrNull() ?: continue
        val off = fields["off"]?.toIntOrNull() ?: continue
        out += TraceFrame(
            t = t, n = n, cx = cx, cy = cy,
            span = fields["span"]?.toFloatOrNull() ?: 0f,
            state = fields["st"].orEmpty(),
            out = fields["o"].orEmpty(),
            idx = idx, off = off,
            panX = fields["px"]?.toFloatOrNull() ?: 0f,
            zoom = fields["z"]?.toFloatOrNull() ?: 0f,
        )
    }
    return out
}

internal fun summarize(frames: List<TraceFrame>): TraceSummary {
    var horizNum = 0.0
    var horizDen = 0.0
    var vertNum = 0.0
    var vertDen = 0.0
    val residualX = ArrayList<Double>()
    val residualY = ArrayList<Double>()
    var pageIndexChanges = 0
    var fingerMoveT: Long? = null
    var contentMoveT: Long? = null

    var prev: TraceFrame? = null
    for (f in frames) {
        val p = prev
        if (p != null && f.n > 0 && p.n > 0) {
            val dcx = (f.cx - p.cx).toDouble()
            val dcy = (f.cy - p.cy).toDouble()
            val dOff = (f.off - p.off).toDouble()
            val dPan = (f.panX - p.panX).toDouble()

            if (f.n == 1 && p.n == 1 && abs(dcx) > EPS) {
                horizNum += dPan
                horizDen += dcx
            }
            if (p.idx == f.idx) {
                if (abs(dcy) > EPS) {
                    vertNum += -dOff
                    vertDen += dcy
                }
                residualY.add(dcy + dOff)
            }
            residualX.add(dcx - dPan)

            if (fingerMoveT == null && (abs(dcx) > MOVE_PX || abs(dcy) > MOVE_PX)) {
                fingerMoveT = f.t
            }
            if (fingerMoveT != null && contentMoveT == null &&
                (abs(dOff) > MOVE_PX || abs(dPan) > MOVE_PX)
            ) {
                contentMoveT = f.t
            }
        }
        if (p != null && p.idx != f.idx) pageIndexChanges++
        prev = f
    }

    val lastActive = frames.indexOfLast { it.n > 0 }
    var postRelease = 0.0
    if (lastActive >= 0) {
        for (i in lastActive + 1 until frames.size) {
            val a = frames[i - 1]
            val b = frames[i]
            postRelease += abs((b.off - a.off).toDouble()) + abs((b.panX - a.panX).toDouble())
        }
    }

    return TraceSummary(
        frames = frames.size,
        engagementLagMs = if (fingerMoveT != null && contentMoveT != null) {
            contentMoveT!! - fingerMoveT!!
        } else {
            -1L
        },
        horizFidelity = if (horizDen != 0.0) (horizNum / horizDen).toFloat() else Float.NaN,
        vertFidelity = if (vertDen != 0.0) (vertNum / vertDen).toFloat() else Float.NaN,
        jitterPx = hypot(rms(residualX), rms(residualY)).toFloat(),
        pageIndexChanges = pageIndexChanges,
        postReleasePx = postRelease.toFloat(),
    )
}

private fun rms(values: List<Double>): Double {
    if (values.isEmpty()) return 0.0
    var sum = 0.0
    for (v in values) sum += v * v
    return sqrt(sum / values.size)
}

private val WHITESPACE = Regex("\\s+")
private const val EPS = 1e-6
private const val MOVE_PX = 0.5
