package com.vic.inkflow.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.ui.theme.InkDarkScheme
import com.vic.inkflow.ui.theme.InkLightScheme
import com.vic.inkflow.ui.theme.PaperInkColor

/**
 * InkFlow iOS — Milestone 0.
 *
 * The iOS entry point lives in `iosMain` rather than in a separate Xcode Kotlin
 * project: the shared UI (AuroraBackground, fauxGlassPanel, StrokePaint, the
 * envelope geometry) is already multiplatform, so a separate module would only
 * duplicate the theme wiring.
 *
 * What M0 deliberately does NOT have: persistence, PDF rendering, sync. Those
 * arrive in M1/M2 (see `docs/specs/ios.md`); this screen exists to prove the
 * Compose-in-UIKit path works on a device before anything depends on it.
 */
@Composable
fun InkFlowIosApp() {
    val isDark = isSystemInDarkTheme()
    // Primary comes from the shared scheme — the one accent variable rule.
    // iOS M0 has no user accent picker yet, so the scheme is taken as-is.
    MaterialTheme(
        colorScheme = if (isDark) InkDarkScheme else InkLightScheme
    ) {
        var openDocId by remember { mutableStateOf<String?>(null) }
        Box(Modifier.fillMaxSize()) {
            AuroraBackground(isDarkTheme = isDark, modifier = Modifier.fillMaxSize())
            if (openDocId == null) {
                IosLibraryScreen(isDark = isDark, onOpen = { openDocId = it })
            } else {
                IosEditorScreen(
                    isDark = isDark,
                    docId = openDocId!!,
                    onBack = { openDocId = null }
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

private data class SampleDoc(val id: String, val title: String, val subtitle: String)

private val SampleDocs = listOf(
    SampleDoc("sample-notes", "Handwritten notes", "Start drawing"),
    SampleDoc("sample-pdf", "PDF import", "Arrives in M1"),
    SampleDoc("sample-sync", "Tablet sync", "Arrives in M2")
)

@Composable
private fun IosLibraryScreen(isDark: Boolean, onOpen: (String) -> Unit) {
    val contentColor = glassContentColor(isDark)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(28.dp))
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Text(
                text = "InkFlow",
                color = contentColor,
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "iOS · Milestone 0",
                color = contentColor.copy(alpha = 0.6f),
                fontSize = 13.sp
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SampleDocs.forEach { doc ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp))
                        .glassClickable(onClick = { onOpen(doc.id) }, shape = RoundedCornerShape(22.dp))
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(doc.title, color = contentColor, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                        Text(doc.subtitle, color = contentColor.copy(alpha = 0.55f), fontSize = 12.sp)
                    }
                    Text("›", color = contentColor.copy(alpha = 0.5f), fontSize = 22.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Editor (M0): a paper page you can draw on with a finger, one stroke at a time
// ---------------------------------------------------------------------------

private val Palette = listOf(
    Color(0xFF1E293B), // ink
    Color(0xFF6366F1), // primary (the product's single accent)
    Color(0xFFEF4444),
    Color(0xFF10B981),
    Color(0xFFF59E0B)
)

@Composable
private fun IosEditorScreen(isDark: Boolean, docId: String, onBack: () -> Unit) {
    val contentColor = glassContentColor(isDark)
    var color by remember { mutableStateOf(Palette[0]) }
    var strokeWidth by remember { mutableStateOf(4f) }
    // Points per committed stroke. The in-progress stroke is a plain list that is
    // snapshotted into `strokes` on pointer-up — same shape as the shared
    // `Stroke` model, just without the envelope pass for M0.
    val strokes = remember { mutableStateListOf<Pair<List<Offset>, Color>>() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(20.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "‹ Library",
                color = com.vic.inkflow.ui.theme.DefaultAccentColor,
                fontSize = 15.sp,
                modifier = Modifier.glassClickable(onClick = onBack, shape = RoundedCornerShape(12.dp))
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = SampleDocs.firstOrNull { it.id == docId }?.title ?: docId,
                color = contentColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "Undo",
                color = contentColor.copy(alpha = 0.7f),
                fontSize = 14.sp,
                modifier = Modifier.glassClickable(
                    onClick = { strokes.removeLastOrNull() },
                    shape = RoundedCornerShape(12.dp)
                )
            )
        }

        // Paper
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .background(if (isDark) Color(0xFF1E293B) else Color.White, RoundedCornerShape(18.dp))
                .border(0.75.dp, contentColor.copy(alpha = 0.15f), RoundedCornerShape(18.dp))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitPointerEvent()
                            val pressed = down.changes.firstOrNull { it.pressed } ?: continue
                            val current = mutableListOf<Offset>()
                            current.add(pressed.position)
                            val pointerId = pressed.id
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                current.add(change.position)
                                change.consume()
                                if (!change.pressed) break
                            }
                            if (current.size > 1) strokes.add(current.toList() to color)
                        }
                    }
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                for ((points, c) in strokes) {
                    if (points.size < 2) continue
                    for (i in 1 until points.size) {
                        drawLine(
                            color = c,
                            start = points[i - 1],
                            end = points[i],
                            strokeWidth = strokeWidth * density,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round
                        )
                    }
                }
            }
        }

        // Palette row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Palette.forEach { c ->
                Box(
                    modifier = Modifier
                        .size(if (c == color) 34.dp else 28.dp)
                        .background(c, CircleShape)
                        .border(
                            width = if (c == color) 2.dp else 1.dp,
                            color = contentColor.copy(alpha = if (c == color) 0.9f else 0.25f),
                            shape = CircleShape
                        )
                        .glassClickable(onClick = { color = c }, shape = CircleShape)
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = "−",
                color = contentColor,
                fontSize = 20.sp,
                modifier = Modifier.glassClickable(
                    onClick = { strokeWidth = (strokeWidth - 1f).coerceAtLeast(1f) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Text("${strokeWidth.toInt()}", color = contentColor.copy(alpha = 0.7f), fontSize = 13.sp)
            Text(
                text = "+",
                color = contentColor,
                fontSize = 20.sp,
                modifier = Modifier.glassClickable(
                    onClick = { strokeWidth = (strokeWidth + 1f).coerceAtMost(24f) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
        }
    }
}
