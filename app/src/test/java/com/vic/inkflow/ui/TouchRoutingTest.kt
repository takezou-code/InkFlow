package com.vic.inkflow.ui

import androidx.compose.ui.input.pointer.PointerType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M3 of the touch-layer plan: the full down-routing matrix.
 *
 * The expected route is spelled out as an ordered rule list (not by calling
 * [routeInitialDown]) so a change in branch order shows up as a failing cell,
 * not as a silently different behavior on the tablet.
 */
class TouchRoutingTest {

    private fun expected(
        mode: InputMode,
        tool: Tool,
        type: PointerType,
        palm: Boolean,
        finger: Boolean,
        inline: Boolean,
    ): DownRoute {
        val touch = type == PointerType.Touch
        return when {
            // 1. STYLUS_ONLY + touch: the hub owns it (before every other rule).
            touch && mode == InputMode.STYLUS_ONLY -> DownRoute.PASS_TO_HUB
            // 2. Palm-sized touch is dropped in every mode.
            touch && palm -> DownRoute.REJECT
            // 3. PALM_REJECTION: finger pans unless it is the eraser.
            touch && mode == InputMode.PALM_REJECTION && finger && tool != Tool.ERASER ->
                DownRoute.PASS_TO_HUB
            // 4. Open inline editor: this contact commits it.
            inline -> DownRoute.CLAIM_INK
            // 5. Every tool reaches its branch (incl. IMAGE: its branch
            //    consumes on image/handle hit, leaves blank to the hub).
            else -> DownRoute.CLAIM_INK
        }
    }

    @Test
    fun fullMatrix() {
        var cells = 0
        for (mode in InputMode.entries) {
            for (tool in Tool.entries) {
                for (type in listOf(PointerType.Touch, PointerType.Stylus)) {
                    for (palm in listOf(false, true)) {
                        for (finger in listOf(false, true)) {
                            for (inline in listOf(false, true)) {
                                val want = expected(mode, tool, type, palm, finger, inline)
                                val got = routeInitialDown(mode, tool, type, palm, finger, inline)
                                val label = "mode=$mode tool=$tool type=$type " +
                                    "palm=$palm finger=$finger inline=$inline"
                                assertEquals(label, want, got)
                                cells++
                            }
                        }
                    }
                }
            }
        }
        assertEquals(336, cells)
    }

    /** The order-sensitive cells, pinned one by one. */
    @Test
    fun branchOrderIsPinned() {
        // A finger in STYLUS_ONLY must pan, not commit an open text editor.
        assertEquals(
            DownRoute.PASS_TO_HUB,
            routeInitialDown(InputMode.STYLUS_ONLY, Tool.TEXT, PointerType.Touch, false, false, true)
        )
        // A palm must be dropped, not treated as "inline editor open".
        assertEquals(
            DownRoute.REJECT,
            routeInitialDown(InputMode.FREE, Tool.PEN, PointerType.Touch, true, false, true)
        )
        // Eraser is the only tool a PALM_REJECTION finger may use.
        assertEquals(
            DownRoute.CLAIM_INK,
            routeInitialDown(InputMode.PALM_REJECTION, Tool.ERASER, PointerType.Touch, false, true, false)
        )
        // IMAGE reaches its own branch (hit consumes / blank passes to hub
        // there); routing it straight to the hub made image drag unreachable.
        assertEquals(
            DownRoute.CLAIM_INK,
            routeInitialDown(InputMode.FREE, Tool.IMAGE, PointerType.Touch, false, false, false)
        )
        assertEquals(
            DownRoute.CLAIM_INK,
            routeInitialDown(InputMode.FREE, Tool.IMAGE, PointerType.Touch, false, false, true)
        )
        // Stylus is never gated by touch-mode rules.
        for (mode in InputMode.entries) {
            assertEquals(
                DownRoute.CLAIM_INK,
                routeInitialDown(mode, Tool.PEN, PointerType.Stylus, false, false, false)
            )
        }
    }
}
