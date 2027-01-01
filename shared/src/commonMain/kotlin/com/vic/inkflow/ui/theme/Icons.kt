package com.vic.inkflow.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Vector icon set for the iOS shell (and any platform that needs drawable
 * chrome without the Android-only material-icons-extended artifact).
 *
 * 24x24 outline glyphs; stroke-based so they tint with MaterialTheme colors.
 */
object InkIcons {

    private fun icon(build: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = "InkIcon",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).path(
            pathBuilder = build,
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ).build()

    private fun stroke(d: String): ImageVector = icon { applyPath(d) }

    private fun PathBuilder.applyPath(d: String) {
        val tokens = Regex("[a-zA-Z]|-?[0-9]*\\.?[0-9]+").findAll(d).map { it.value }.toList()
        var i = 0
        var cx = 0f
        var cy = 0f
        var sx = 0f
        var sy = 0f
        while (i < tokens.size) {
            val t = tokens[i]
            if (t[0].isLetter()) {
                i++
                when (t) {
                    "M" -> { cx = tokens[i].toFloat(); cy = tokens[i + 1].toFloat(); i += 2; moveTo(cx, cy); sx = cx; sy = cy }
                    "m" -> { cx += tokens[i].toFloat(); cy += tokens[i + 1].toFloat(); i += 2; moveTo(cx, cy); sx = cx; sy = cy }
                    "L" -> { cx = tokens[i].toFloat(); cy = tokens[i + 1].toFloat(); i += 2; lineTo(cx, cy) }
                    "l" -> { cx += tokens[i].toFloat(); cy += tokens[i + 1].toFloat(); i += 2; lineTo(cx, cy) }
                    "H" -> { cx = tokens[i].toFloat(); i++; lineTo(cx, cy) }
                    "h" -> { cx += tokens[i].toFloat(); i++; lineTo(cx, cy) }
                    "V" -> { cy = tokens[i].toFloat(); i++; lineTo(cx, cy) }
                    "v" -> { cy += tokens[i].toFloat(); i++; lineTo(cx, cy) }
                    "C" -> {
                        val x3 = tokens[i + 4].toFloat(); val y3 = tokens[i + 5].toFloat()
                        i += 6; lineTo(x3, y3); cx = x3; cy = y3
                    }
                    "c" -> {
                        val x3 = cx + tokens[i + 4].toFloat(); val y3 = cy + tokens[i + 5].toFloat()
                        i += 6; lineTo(x3, y3); cx = x3; cy = y3
                    }
                    "Z" -> { close(); cx = sx; cy = sy }
                    "z" -> { close(); cx = sx; cy = sy }
                    else -> i++
                }
            } else {
                i++
            }
        }
    }

    val Note: ImageVector by lazy { stroke("M4 4h16v16H4z M7 8h10 M7 12h10 M7 16h6") }
    val Folder: ImageVector by lazy { stroke("M3 6h6l2 2h10v11H3z") }
    val Search: ImageVector by lazy { stroke("M10.5 4.5a6 6 0 1 0 0 12a6 6 0 0 0 0-12z M15.5 15.5L21 21") }
    val Settings: ImageVector by lazy { stroke("M12 8a4 4 0 1 0 0 8a4 4 0 0 0 0-8z M12 3v2 M12 19v2 M3 12h2 M19 12h2") }
    val Undo: ImageVector by lazy { stroke("M9 14l-5-5l5-5 M4 9h10a5 5 0 0 1 0 10h-4") }
    val Redo: ImageVector by lazy { stroke("M15 14l5-5l-5-5 M20 9H10a5 5 0 0 0 0 10h4") }
    val Plus: ImageVector by lazy { stroke("M12 5v14 M5 12h14") }
    val Minus: ImageVector by lazy { stroke("M5 12h14") }
    val Close: ImageVector by lazy { stroke("M5 5l14 14 M19 5L5 19") }
    val ChevronLeft: ImageVector by lazy { stroke("M14 5l-7 7l7 7") }
    val ChevronRight: ImageVector by lazy { stroke("M10 5l7 7l-7 7") }
    val Share: ImageVector by lazy { stroke("M12 16V4 M8 8l4-4l4 4 M5 14v5h14v-5") }
    val Download: ImageVector by lazy { stroke("M12 4v12 M8 12l4 4l4-4 M5 20h14") }
    val Sync: ImageVector by lazy { stroke("M5 12a7 7 0 0 1 12-5l2 2 M19 12a7 7 0 0 1-12 5l-2-2 M19 4v5h-5 M5 20v-5h5") }
    val Sparkle: ImageVector by lazy { stroke("M12 4l1.8 5.2L19 11l-5.2 1.8L12 18l-1.8-5.2L5 11l5.2-1.8z") }
    val Pen: ImageVector by lazy { stroke("M4 20l4-1l10-10l-3-3L5 16z M14 6l3 3") }
    val Highlighter: ImageVector by lazy { stroke("M8 21h8 M9 16l8-8l3 3l-8 8z") }
    val Eraser: ImageVector by lazy { stroke("M4 20h7l10-10l-4-4L4 19z M8 16l5 5") }
    val Refresh: ImageVector by lazy { stroke("M20 12a8 8 0 1 1-2.3-5.7 M20 4v5h-5") }
    val Trash: ImageVector by lazy { stroke("M4 7h16 M9 7V4h6v3 M6 7l1 13h10l1-13 M10 11v6 M14 11v6") }
    val Page: ImageVector by lazy { stroke("M6 3h9l3 3v15H6z M15 3v3h3") }
    val ArrowUp: ImageVector by lazy { stroke("M12 19V5 M5 12l7-7l7 7") }
}
