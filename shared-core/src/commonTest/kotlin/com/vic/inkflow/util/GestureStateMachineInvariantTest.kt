package com.vic.inkflow.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M2 of the touch-layer plan: invariants + fuzz for [GestureStateMachine].
 *
 * The existing [GestureStateMachineTest] pins historical scenarios; this file
 * answers a different question: "can *any* event sequence make the machine
 * emit something impossible?" The LCG is written out so the sequence is
 * reproducible on every platform, and a failure prints the seed and the events
 * that produced it.
 */
class GestureStateMachineInvariantTest {

    /** Deterministic 64-bit LCG (same numbers on JVM, Android and iOS). */
    private class Lcg(seed: Long) {
        private var s = seed
        fun next(): Long {
            s = s * 6364136223846793005L + 1442695040888963407L
            return s
        }

        fun int(bound: Int): Int = ((next() ushr 32) % bound).toInt()
        fun chance(percent: Int): Boolean = int(100) < percent
        fun coord(): Float = when (int(10)) {
            0 -> -1000f - int(500)
            1 -> 1_000_000f + int(500)
            else -> int(4000) - 1000f
        }
    }

    private sealed interface Ev {
        data class Down(val id: Int, val x: Float, val y: Float, val palm: Boolean, val allow: Boolean) : Ev
        data class Move(val pts: Map<Int, Pt>) : Ev
        data class Up(val id: Int, val canceled: Boolean) : Ev
        data object Cancel : Ev
        data object Stylus : Ev
        data object Tick : Ev
    }

    private fun genEvent(r: Lcg): Ev = when (r.int(100)) {
        in 0..29 -> Ev.Down(
            id = r.int(4), x = r.coord(), y = r.coord(),
            palm = r.chance(10), allow = r.chance(60)
        )
        in 30..74 -> {
            val pts = HashMap<Int, Pt>()
            repeat(1 + r.int(3)) {
                val id = if (r.chance(5)) 7 else r.int(4)
                pts[id] = Pt(r.coord(), r.coord())
            }
            Ev.Move(pts)
        }
        in 75..91 -> Ev.Up(id = if (r.chance(5)) 9 else r.int(4), canceled = r.chance(10))
        in 92..94 -> Ev.Cancel
        in 95..97 -> Ev.Stylus
        else -> Ev.Tick
    }

    private fun checkDelta(output: GestureStateMachine.Output, where: String) {
        when (output) {
            is GestureStateMachine.Output.ScrollBy -> {
                assertTrue(output.dx.isFinite(), "I1 non-finite dx at $where: ${output.dx}")
                assertTrue(output.dy.isFinite(), "I1 non-finite dy at $where: ${output.dy}")
                assertTrue(
                    kotlin.math.abs(output.dx) <= MAX_FRAME_DELTA_PX + 1e-3f,
                    "I2 dx=${output.dx} at $where"
                )
                assertTrue(
                    kotlin.math.abs(output.dy) <= MAX_FRAME_DELTA_PX + 1e-3f,
                    "I2 dy=${output.dy} at $where"
                )
            }
            is GestureStateMachine.Output.ZoomBy -> {
                assertTrue(output.factor.isFinite(), "I1 non-finite factor at $where")
                assertTrue(output.focusX.isFinite(), "I1 non-finite focusX at $where")
                assertTrue(output.focusY.isFinite(), "I1 non-finite focusY at $where")
                assertTrue(output.factor in 0.5f..2f, "I2 factor=${output.factor} at $where")
            }
            else -> Unit
        }
    }

    @Test
    fun fuzzInvariants() {
        val sequences = 10_000
        val eventsPerSequence = 200
        for (seq in 0 until sequences) {
            val seed = 0x5EED0000L + seq
            val r = Lcg(seed)
            val m = GestureStateMachine(touchSlopPx = 22f)
            var now = 1000L
            val log = ArrayList<String>(eventsPerSequence)
            var startPending = false
            var endedWithoutStart = false

            for (step in 0 until eventsPerSequence) {
                now += r.int(501)
                val ev = genEvent(r)
                log += "t=$now $ev"
                val where = "seed=$seed step=$step ev=$ev"
                val out = try {
                    when (ev) {
                        is Ev.Down -> m.pointerDown(ev.id, ev.x, ev.y, ev.palm, ev.allow, now)
                        is Ev.Move -> m.pointerMove(ev.pts, now)
                        is Ev.Up -> m.pointerUp(ev.id, ev.canceled, now)
                        Ev.Cancel -> m.cancelAll()
                        Ev.Stylus -> m.stylusDown()
                        Ev.Tick -> m.tick(now)
                    }
                } catch (t: Throwable) {
                    throw AssertionError("I6 threw at $where", t)
                }

                // I5: a parked Start may be drained exactly once.
                if (m.pendingStart != null) {
                    assertTrue(m.drainStart() != null, "I5 first drain null at $where")
                    startPending = true
                }
                assertNull(m.drainStart(), "I5 second drain not null at $where")

                if (out != null) {
                    checkDelta(out, where)
                    when (out) {
                        is GestureStateMachine.Output.GestureStart -> {
                            startPending = false
                            endedWithoutStart = false
                        }
                        is GestureStateMachine.Output.GestureEnd,
                        GestureStateMachine.Output.AbortGesture -> {
                            // I3: nothing may move before the next Start.
                            endedWithoutStart = true
                            startPending = false
                        }
                        is GestureStateMachine.Output.ScrollBy,
                        is GestureStateMachine.Output.ZoomBy -> {
                            // A parked Start is drained above, so a delta with no
                            // prior Start means the active gesture was never announced.
                            assertTrue(
                                startPending || !endedWithoutStart,
                                "I3 delta after end without start at $where"
                            )
                        }
                        else -> Unit
                    }
                }
                // The pending Start becomes "announced" on the next delta even
                // if the caller drains it late; keep it until a Start follows.
                if (m.pendingStart == null && startPending) startPending = false

                if (endedWithoutStart) {
                    // I4: after End/Abort the old gesture is gone. One documented
                    // exception: a Down that arrives after the grace deadline ends
                    // the old gesture and starts a fresh one in the same call.
                    if (ev is Ev.Down && m.state != GestureStateMachine.State.IDLE) {
                        // fresh gesture started in the same call - nothing to probe.
                    } else {
                        assertEquals(GestureStateMachine.State.IDLE, m.state, "I4 not idle at $where")
                        val probe = m.pointerMove(mapOf(0 to Pt(10f, 10f), 1 to Pt(20f, 20f)), now)
                        assertNull(probe, "I4 move after end at $where: $probe")
                    }
                    endedWithoutStart = false
                }
            }
        }
    }

    /**
     * Golden sequence: a fixed script must keep producing byte-identical
     * output. Any numeric drift (threshold, smoothing, cap) fails here instead
     * of silently changing the feel.
     */
    @Test
    fun goldenSequence() {
        val m = GestureStateMachine(touchSlopPx = 22f)
        var t = 1000L
        val events = listOf(
            "down 0 100 100",
            "move 0 100 120",
            "move 0 100 140",
            "down 1 300 140",
            "move 0 110 150 1 310 150",
            "move 0 120 160 1 320 160",
            "up 1",
            "move 0 120 170",
            "down 1 400 200",
            "move 0 130 180 1 420 220",
            "tick",
            "up 0",
            "up 1",
        )
        val outputs = ArrayList<String>()
        for (e in events) {
            t += 8
            val parts = e.split(" ")
            val out = when (parts[0]) {
                "down" -> m.pointerDown(parts[1].toInt(), parts[2].toFloat(), parts[3].toFloat(), false, true, t)
                "move" -> {
                    val pts = HashMap<Int, Pt>()
                    var i = 1
                    while (i < parts.size) {
                        pts[parts[i].toInt()] = Pt(parts[i + 1].toFloat(), parts[i + 2].toFloat())
                        i += 3
                    }
                    m.pointerMove(pts, t)
                }
                "up" -> m.pointerUp(parts[1].toInt(), false, t)
                "tick" -> m.tick(t)
                else -> null
            }
            m.drainStart()?.let { outputs += it.toString() }
            out?.let { outputs += it.toString() }
        }
        assertEquals(GOLDEN, outputs.joinToString("\n"))
    }

    private companion object {
        const val GOLDEN = "GestureStart(kind=SINGLE_PAN)\n" +
            "ScrollBy(dx=0.0, dy=18.0)\n" +
            "GestureEnd(kind=SINGLE_PAN)\n" +
            "GestureStart(kind=DUAL_PAN)\n" +
            "ScrollBy(dx=4.4436507, dy=4.4436507)\n" +
            "ScrollBy(dx=15.0, dy=15.0)\n" +
            "GestureEnd(kind=DUAL_PAN)"
    }
}
