package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M0 of the touch-layer plan: the offline trace analyzer must be trustworthy
 * before it is used to compare gesture behavior before/after a refactor.
 *
 * Synthetic traces are written in the exact [com.vic.inkflow.util.TraceRecorder]
 * format. Note `off` is the list scroll offset: during a natural vertical pan
 * it runs opposite the finger, so `vertFidelity = −Δoff/Δcy` is +1 for perfect
 * 1:1 tracking.
 */
class TraceMetricsTest {

    private fun frame(
        t: Long,
        n: Int = 1,
        cx: Float = 100f,
        cy: Float = 100f,
        idx: Int = 0,
        off: Int = 0,
        px: Float = 0f,
    ): String = "F t=$t n=$n cx=${cx.toInt()} cy=${cy.toInt()} span=0 st=SINGLE_PAN o=- " +
        "idx=$idx off=$off px=${px.toInt()} z=1.0"

    @Test
    fun constantVerticalPanIsOneToOne() {
        // Finger moves down 10px per frame; scroll offset follows by -10.
        val lines = ArrayList<String>()
        lines += "S kind=END-SINGLE_PAN nframes=6 dropped=0"
        for (i in 0..5) lines += frame(t = i * 10L, cy = 100f + 10f * i, off = 500 - 10 * i)

        val summary = summarize(parseTrace(lines))
        assertEquals(6, summary.frames)
        assertEquals(1f, summary.vertFidelity, 1e-3f)
        assertEquals(0f, summary.postReleasePx, 1e-3f)
        assertEquals(0L, summary.engagementLagMs)
        assertEquals(0f, summary.jitterPx, 1e-3f)
    }

    @Test
    fun cappedFrameLandsInJitterNotFidelity() {
        // One 163px mega-frame applied as 96px: the residual (67px) must be
        // visible, and the frame must not look like perfect 1:1 tracking.
        val lines = listOf(
            frame(t = 0L, cy = 100f, off = 500),
            frame(t = 10L, cy = 263f, off = 404),
        )
        val summary = summarize(parseTrace(lines))
        assertEquals(67f, summary.jitterPx, 1f)
        assertTrue("fidelity must not read as 1:1", summary.vertFidelity < 0.7f)
    }

    @Test
    fun postReleaseMotionIsCaught() {
        val lines = listOf(
            frame(t = 0L, off = 100),
            frame(t = 10L, n = 1, off = 110),
            // fingers up; a fling keeps writing after release
            frame(t = 20L, n = 0, off = 130),
            frame(t = 30L, n = 0, off = 145),
        )
        val summary = summarize(parseTrace(lines))
        assertEquals(35f, summary.postReleasePx, 1e-3f)
    }

    @Test
    fun badAndIncompleteLinesAreSkipped() {
        val lines = listOf(
            "S kind=END-SINGLE_PAN nframes=3 dropped=0",
            frame(t = 1L),
            "F t=x n=1 cx=1 cy=2 idx=0 off=0",   // unparsable t
            "F t=2 n=1 cx=1 cy=2",               // missing idx/off
            "garbage",
            "F t=3 n=1 cx=1 cy=2 idx=0 off=5",   // optional fields omitted
        )
        val frames = parseTrace(lines)
        assertEquals(2, frames.size)
        assertEquals(1L, frames[0].t)
        assertEquals(3L, frames[1].t)
        assertEquals(0f, frames[1].panX, 0f)
        assertEquals(0f, frames[1].zoom, 0f)
        assertEquals("", frames[1].state)
    }

    @Test
    fun pageIndexChangesAreCounted() {
        val lines = listOf(
            frame(t = 0L, idx = 0),
            frame(t = 10L, idx = 0),
            frame(t = 20L, idx = 1),
            frame(t = 30L, idx = 1),
            frame(t = 40L, idx = 2),
        )
        assertEquals(2, summarize(parseTrace(lines)).pageIndexChanges)
    }

    @Test
    fun emptyTraceHasNoMeasurableValues() {
        val summary = summarize(emptyList())
        assertEquals(0, summary.frames)
        assertEquals(-1L, summary.engagementLagMs)
        assertTrue(summary.horizFidelity.isNaN())
        assertTrue(summary.vertFidelity.isNaN())
        assertEquals(0f, summary.jitterPx, 0f)
        assertEquals(0f, summary.postReleasePx, 0f)
    }
}
