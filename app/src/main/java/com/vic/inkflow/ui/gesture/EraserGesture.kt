package com.vic.inkflow.ui.gesture

import androidx.compose.ui.geometry.Offset
import com.vic.inkflow.ui.ERASER_LIVE_DISPATCH_INTERVAL_MS

/**
 * The eraser's side effects, as InkCanvas implements them (ViewModels).
 * Kept as an interface so [EraserGesture] is testable without Android.
 */
internal interface EraseSink {
    fun beginEraseGesture()
    fun deleteStrokes(
        points: List<Offset>,
        markEraseHit: Boolean,
        switchToPenAfterEraseHit: Boolean,
        accumulateToGesture: Boolean
    )
    fun endEraseGesture()
    fun discardEraseGesture()
    fun clearEraseHitPending()
}

/**
 * Lifecycle of one erase gesture - the eraser tool and the pen/highlighter
 * quick-swipe erase share it (M5a of the touch-layer plan).
 *
 * Why this is its own class: R1's undo semantics ("one whole erase = one undo
 * step") depend on who opens and who closes the accumulator, and those calls
 * were spread over five return paths (normal end, second finger, system
 * cancel, zoom changed mid-gesture, pressure rejection). This class collapses
 * them into [onFinish] / [onAbort] / [onEnd], line for line with the old code.
 *
 * @param isEraserTool `activeTool == Tool.ERASER` at down; fixed for the gesture.
 */
internal class EraserGesture(
    private val sink: EraseSink,
    private val isEraserTool: Boolean
) {
    /** Whether the undo accumulator is open (eraser at down; quick-swipe when it fires). */
    var accumulate: Boolean = isEraserTool
        private set

    /** The pen's quick-swipe erase fired; the rest of the gesture runs the erase path. */
    var quickSwipeTriggered: Boolean = false
        private set

    private var lastDispatchMs = 0L

    fun onDown(downTimeMs: Long) {
        lastDispatchMs = downTimeMs
        if (isEraserTool) sink.beginEraseGesture()
    }

    /** Quick-swipe just fired. Returns true the first time (caller resets the visuals). */
    fun onQuickSwipe(): Boolean {
        if (quickSwipeTriggered) return false
        quickSwipeTriggered = true
        // Same gate as the eraser tool: the whole quick-swipe (live + final)
        // must merge into one undo step, not one per 24ms batch.
        if (!accumulate) {
            sink.beginEraseGesture()
            accumulate = true
        }
        return true
    }

    private val isErasing: Boolean get() = isEraserTool || quickSwipeTriggered

    /**
     * Live erase of a recent window while dragging (throttled).
     * [points] is already windowed by the caller.
     */
    fun onLive(nowMs: Long, points: List<Offset>) {
        if (!isErasing) return
        if (nowMs - lastDispatchMs < ERASER_LIVE_DISPATCH_INTERVAL_MS) return
        if (points.size < 2) return
        sink.deleteStrokes(
            points = points,
            // Mid-gesture never switches tool: a pointerInput key change would
            // restart the gesture. Quick-swipe is a pen, so it never flags.
            markEraseHit = isEraserTool,
            switchToPenAfterEraseHit = false,
            accumulateToGesture = accumulate
        )
        lastDispatchMs = nowMs
    }

    /** Final erase of the whole path at gesture end. */
    fun onFinish(points: List<Offset>) {
        if (!isErasing) return
        sink.deleteStrokes(
            points = points,
            markEraseHit = isEraserTool,
            switchToPenAfterEraseHit = isEraserTool,
            accumulateToGesture = accumulate
        )
    }

    /**
     * The gesture was voided (second finger, system cancel, zoom changed):
     * settle the accumulator so already-committed tombstones stay undoable.
     */
    fun onAbort() {
        if (isEraserTool) sink.clearEraseHitPending()
        if (accumulate) sink.discardEraseGesture()
    }

    /** Normal end: merge into one undo step and close the accumulator. */
    fun onEnd() {
        if (accumulate) sink.endEraseGesture()
    }
}
