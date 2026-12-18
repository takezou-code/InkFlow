package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min

/**
 * M4 of the touch-layer plan: the vertical pinch anchor, extracted from
 * `applyZoom` line by line. These tests pin the arithmetic - the on-device
 * feel (pinch at page top / middle / gap) is still verified by the user.
 */
class ZoomAnchorTest {

    private val topPad = 18f
    private val gap = 18f

    @Test
    fun anchorInsidePageKeepsIndexAndScalesPaperFraction() {
        // Zoom 1x -> 2x, finger 300px into a page whose paper is 1000px tall.
        val a = anchorScrollForZoom(
            fy = 300f,
            firstIndex = 1, firstOffset = 100, totalItems = 5,
            paperHOld = 1000f, paperHNew = 2000f,
            pageGapPx = gap, topPadPx = topPad
        )
        assertNotNull(a)
        a!!
        assertEquals(1, a.index)
        // paper fraction 400 -> 800, then minus fy: offset = 800 - 300.
        assertEquals(500, a.offset)
    }

    @Test
    fun anchorAtPageTopStaysOnThatPage() {
        val a = anchorScrollForZoom(
            fy = 0f,
            firstIndex = 1, firstOffset = 0, totalItems = 5,
            paperHOld = 1000f, paperHNew = 2000f,
            pageGapPx = gap, topPadPx = topPad
        )!!
        assertEquals(1, a.index)
        assertEquals(0, a.offset)
    }

    @Test
    fun anchorInGapScalesPaperButNotGap() {
        // Finger 9px into the gap after page 0 (paper 1000 -> 2000).
        val fy = 1009f // scrollOld = topPad, so relOld = 1009
        val a = anchorScrollForZoom(
            fy = fy,
            firstIndex = 0, firstOffset = 0, totalItems = 5,
            paperHOld = 1000f, paperHNew = 2000f,
            pageGapPx = gap, topPadPx = topPad
        )!!
        assertEquals(0, a.index)
        // Same 9px into the gap in the new layout: the anchor point is the
        // paper's new bottom edge while fy keeps its position.
        assertEquals(1000, a.offset)
        assertEquals(a.newScroll - fy, topPad + a.offset, 0.5f)
    }

    @Test
    fun indexIsClampedToTotalItemsAndOffsetNonNegative() {
        val a = anchorScrollForZoom(
            fy = 10_000f,
            firstIndex = 5, firstOffset = 900, totalItems = 3,
            paperHOld = 1000f, paperHNew = 2500f,
            pageGapPx = gap, topPadPx = topPad
        )!!
        assertTrue(a.index in 0..2)
        assertTrue(a.offset >= 0)
    }

    @Test
    fun zeroPaperHeightReturnsNull() {
        assertNull(
            anchorScrollForZoom(0f, 0, 0, 5, 0f, 2000f, gap, topPad)
        )
        assertNull(
            anchorScrollForZoom(0f, 0, 0, 5, 1000f, 0f, gap, topPad)
        )
    }

    @Test
    fun propertyThePointUnderFyIsPreserved() {
        var s = 12345L
        fun next(bound: Int): Int {
            s = s * 6364136223846793005L + 1442695040888963407L
            return ((s ushr 32) % bound).toInt()
        }
        repeat(2000) {
            val paperOld = 100f + next(1900)
            val paperNew = 100f + next(1900)
            val totalItems = 12
            val firstIndex = next(6)
            val itemFullOld = paperOld + gap
            val firstOffset = next(itemFullOld.toInt())
            val fy = next(1500).toFloat()

            val a = anchorScrollForZoom(
                fy, firstIndex, firstOffset, totalItems,
                paperOld, paperNew, gap, topPad
            ) ?: return@repeat
            val itemFullNew = paperNew + gap

            // S_new = P_new - fy, decomposed into (index, offset) - exact
            // unless the decomposition hit a clamp.
            val applied = topPad + a.index * itemFullNew + a.offset
            if (a.index < totalItems - 1 && a.newScroll - fy - topPad > 0f) {
                assertEquals("applied vs anchor", a.newScroll - fy, applied, 1.5f)
            }

            // The paper-space point under fy is the same before and after when
            // both sides land on the same item's paper (not in a gap).
            val relOld = (a.oldScroll + fy - topPad).coerceAtLeast(0f)
            val idxOld = (relOld / itemFullOld).toInt()
            val fracOld = relOld - idxOld * itemFullOld
            val relNew = (applied + fy - topPad).coerceAtLeast(0f)
            val idxNew = (relNew / itemFullNew).toInt()
            val fracNew = relNew - idxNew * itemFullNew
            if (idxOld == idxNew && a.newScroll - fy - topPad > 0f && a.index < totalItems - 1) {
                if (fracOld <= paperOld && fracNew <= paperNew) {
                    // Same relative point on the paper: the fraction scales with it.
                    assertEquals("paper ratio", fracOld / paperOld, fracNew / paperNew, 0.02f)
                } else if (fracOld > paperOld && fracNew > paperNew) {
                    // Same position in the gap: the gap does not scale.
                    assertEquals("gap offset", fracOld - paperOld, fracNew - paperNew, 1.5f)
                }
            }
        }
    }

    @Test
    fun oldAndNewScrollDescribeTheSameAnchor() {
        val a = anchorScrollForZoom(
            fy = 250f,
            firstIndex = 2, firstOffset = 400, totalItems = 8,
            paperHOld = 900f, paperHNew = 1350f,
            pageGapPx = gap, topPadPx = topPad
        )!!
        // newScroll is the anchor in document space; it moved by the paper
        // scaling of the fraction under the finger.
        assertTrue(a.newScroll > a.oldScroll)
        val itemFullNew = 1350f + gap
        val applied = topPad + a.index * itemFullNew + a.offset
        assertEquals(a.newScroll - 250f, applied, 1.5f)
    }
}
