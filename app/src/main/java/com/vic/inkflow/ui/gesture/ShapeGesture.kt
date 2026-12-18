package com.vic.inkflow.ui.gesture

import androidx.compose.foundation.gestures.awaitDragOrCancellation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.unit.Density
import com.vic.inkflow.ui.shouldTriggerQuickSwipeEraser

/**
 * What [shapeGesture] needs from InkCanvas (M5b of the touch-layer plan).
 * Only the members this gesture actually uses - the host is not a god object.
 */
internal interface ShapeGestureHost {
    /** Preview bounds; both null clears them (gesture voided). */
    fun showShape(start: Offset?, end: Offset?)
    fun bumpPathVersion()
    fun isPinchActive(): Boolean
    val quickSwipeEraserEnabled: Boolean
    val density: Density

    /** Quick-swipe erase of the whole shape trace (one undo step, never switches tool). */
    fun deleteStrokesIntersecting(points: List<Offset>)

    /** Commit the drawn shape. */
    fun saveShape(start: Offset, end: Offset)
}

/**
 * The SHAPE tool's drag loop, moved verbatim out of InkCanvas:
 * drag defines a bounding box, a fast swipe erases instead of saving.
 *
 * Always ends the gesture (the old branch returned on every exit), so the
 * caller just does `shapeGesture(...); return@awaitEachGesture`.
 *
 * The old inner `if (activeTool == Tool.SHAPE)` re-check is gone on purpose:
 * `activeTool` is a `pointerInput` key, so it cannot change inside one gesture.
 */
internal suspend fun AwaitPointerEventScope.shapeGesture(
    host: ShapeGestureHost,
    down: PointerInputChange,
    start: Offset,
) {
    host.showShape(start, start)
    host.bumpPathVersion()
    val gestureStartTime = down.uptimeMillis
    var lastEventTime = down.uptimeMillis
    val trace = mutableListOf(start)
    down.consume()
    var end: Offset = start
    var drag = awaitDragOrCancellation(down.id)
    while (drag != null && drag.pressed) {
        if (host.isPinchActive()) {
            host.showShape(null, null)
            host.bumpPathVersion()
            return
        }
        end = drag.position
        host.showShape(start, end)
        trace.add(end)
        lastEventTime = drag.uptimeMillis
        host.bumpPathVersion()
        drag.consume()
        drag = awaitDragOrCancellation(drag.id)
    }
    val quickSwipe = host.quickSwipeEraserEnabled &&
        shouldTriggerQuickSwipeEraser(
            points = trace,
            elapsedMs = lastEventTime - gestureStartTime,
            density = host.density
        )
    if (quickSwipe) {
        val points = if (start == end) {
            listOf(start, Offset(start.x + 0.01f, start.y))
        } else {
            listOf(start, end)
        }
        // 形狀工具的快滑擦除是「手勢結束才刪一次」＝本來就一格 undo。
        // markEraseHit 必須明示 false：預設 true 會把切筆旗標留給下一次
        // 真正的橡皮擦手勢，讓它沒擦到東西也自動切回畫筆（由 host 負責）。
        host.deleteStrokesIntersecting(points)
    } else {
        host.saveShape(start, end)
    }
    host.showShape(null, null)
    host.bumpPathVersion()
}
