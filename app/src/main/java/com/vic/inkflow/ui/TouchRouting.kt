package com.vic.inkflow.ui

import androidx.compose.ui.input.pointer.PointerType

/**
 * What the first contact of a gesture should do.
 *
 * - [CLAIM_INK]: this contact belongs to ink; the canvas consumes it.
 * - [PASS_TO_HUB]: do not consume; the workspace gesture hub pans/zooms.
 * - [REJECT]: silently drop it (palm); neither ink nor hub.
 */
internal enum class DownRoute { CLAIM_INK, PASS_TO_HUB, REJECT }

/**
 * Down-routing decision for [InkCanvas], extracted verbatim from the old
 * inline early-return tree so the branch order is testable.
 *
 * **The order below is the contract** (it is the order of the old code, not a
 * redesign):
 *  1. Touch in `STYLUS_ONLY` → hub (the stylus is the only ink source).
 *  2. Touch and palm-sized → reject (applies in every mode).
 *  3. Touch in `PALM_REJECTION`, finger-sized, tool != ERASER → hub.
 *     (The eraser is the one tool a finger may use.)
 *  4. Inline text editor open → ink (the contact commits the text first).
 *  5. Any tool incl. IMAGE → ink (CLAIM_INK only means "reach the tool
 *     branch"). IMAGE's branch then decides by hit test: image/handle hit
 *     consumes (hub yields via isConsumed), blank does not (hub pans).
 *     Routing IMAGE straight to the hub here would early-return before
 *     that branch ever runs — images could never be dragged (實測).
 *
 * Reordering these rules changes behavior: e.g. moving (4) above (1) would
 * commit text on a `STYLUS_ONLY` finger contact that is supposed to pan.
 */
internal fun routeInitialDown(
    inputMode: InputMode,
    tool: Tool,
    pointerType: PointerType,
    isPalmSized: Boolean,
    isFingerSized: Boolean,
    inlineTextOpen: Boolean,
): DownRoute {
    val touch = pointerType == PointerType.Touch
    if (touch && inputMode == InputMode.STYLUS_ONLY) return DownRoute.PASS_TO_HUB
    if (touch && isPalmSized) return DownRoute.REJECT
    if (touch && inputMode == InputMode.PALM_REJECTION && isFingerSized && tool != Tool.ERASER) {
        return DownRoute.PASS_TO_HUB
    }
    if (inlineTextOpen) return DownRoute.CLAIM_INK
    return DownRoute.CLAIM_INK
}
