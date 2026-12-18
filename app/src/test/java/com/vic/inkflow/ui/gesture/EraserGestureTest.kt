package com.vic.inkflow.ui.gesture

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M5a: the erase lifecycle must open/close the undo accumulator exactly once
 * per gesture, on every exit path.
 */
class EraserGestureTest {

    private class FakeSink : EraseSink {
        val calls = ArrayList<String>()
        override fun beginEraseGesture() {
            calls += "begin"
        }
        override fun deleteStrokes(
            points: List<Offset>,
            markEraseHit: Boolean,
            switchToPenAfterEraseHit: Boolean,
            accumulateToGesture: Boolean
        ) {
            calls += "delete(n=${points.size},mark=$markEraseHit,switch=$switchToPenAfterEraseHit,acc=$accumulateToGesture)"
        }
        override fun endEraseGesture() {
            calls += "end"
        }
        override fun discardEraseGesture() {
            calls += "discard"
        }
        override fun clearEraseHitPending() {
            calls += "clearHit"
        }
    }

    private fun pts(n: Int) = List(n) { Offset(it.toFloat(), it.toFloat()) }

    @Test
    fun eraserToolLifecycle() {
        val sink = FakeSink()
        val g = EraserGesture(sink, isEraserTool = true)
        g.onDown(1000)
        assertTrue(g.accumulate)
        g.onLive(1024, pts(2))
        g.onFinish(pts(2))
        g.onEnd()
        assertEquals(
            listOf("begin", "delete(n=2,mark=true,switch=false,acc=true)", "delete(n=2,mark=true,switch=true,acc=true)", "end"),
            sink.calls
        )
    }

    @Test
    fun liveIsThrottledAndNeedsTwoPoints() {
        val sink = FakeSink()
        val g = EraserGesture(sink, isEraserTool = true)
        g.onDown(1000)
        g.onLive(1010, pts(2)) // inside 24ms - dropped
        g.onLive(1024, pts(1)) // one point - dropped, throttle not consumed
        g.onLive(1024, pts(2)) // still due - dispatched
        g.onLive(1030, pts(2)) // inside the next interval - dropped
        assertEquals(2, sink.calls.size) // begin + one delete
        assertTrue(sink.calls[1].contains("n=2"))
    }

    @Test
    fun quickSwipeOpensAccumulatorOnce() {
        val sink = FakeSink()
        val g = EraserGesture(sink, isEraserTool = false)
        g.onDown(1000)
        assertEquals(listOf<String>(), sink.calls)
        assertTrue(g.onQuickSwipe())
        assertFalse(g.onQuickSwipe())
        g.onLive(1024, pts(2))
        g.onFinish(pts(2))
        g.onEnd()
        assertEquals(
            listOf("begin", "delete(n=2,mark=false,switch=false,acc=true)", "delete(n=2,mark=false,switch=false,acc=true)", "end"),
            sink.calls
        )
    }

    @Test
    fun abortSettlesTheAccumulator() {
        val sink = FakeSink()
        val g = EraserGesture(sink, isEraserTool = true)
        g.onDown(1000)
        g.onAbort()
        assertEquals(listOf("begin", "clearHit", "discard"), sink.calls)
        // The caller returns after an abort: no end() is expected.
    }

    @Test
    fun abortWithoutErasingDoesNothing() {
        val sink = FakeSink()
        val g = EraserGesture(sink, isEraserTool = false)
        g.onDown(1000)
        g.onAbort()
        assertEquals(listOf<String>(), sink.calls)
    }
}
