package com.vic.inkflow.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.ui.theme.InkIcons

/**
 * Editor chrome for the iOS shell: top bar, page strip, tool bar and colour
 * palette, each a small composable so IosEditorScreen reads as layout only.
 *
 * All surfaces are the shared glass material (fauxGlassPanel + glassClickable);
 * the accent comes from MaterialTheme.colorScheme.primary — never a literal.
 */

@Composable
internal fun EditorTopBar(
    isDark: Boolean,
    contentColor: Color,
    title: String,
    pageIndex: Int,
    pageCount: Int,
    canUndo: Boolean,
    canRedo: Boolean,
    exportedName: String?,
    onBack: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onAddPage: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onExport: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(20.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .glassClickable(onClick = onBack, shape = RoundedCornerShape(10.dp))
                    .padding(4.dp)
            ) {
                Icon(InkIcons.ChevronLeft, contentDescription = IosStrings.back, tint = accent, modifier = Modifier.size(20.dp))
                Text(IosStrings.back, color = accent, fontSize = 14.sp)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                color = contentColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            IconAction(InkIcons.Undo, IosStrings.undo, contentColor, canUndo, onUndo)
            IconAction(InkIcons.Redo, IosStrings.redo, contentColor, canRedo, onRedo)
            IconAction(InkIcons.Share, IosStrings.export, accent, true, onExport)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconAction(InkIcons.ChevronLeft, IosStrings.back, contentColor, pageIndex > 0, onPrevPage)
            Text(
                text = IosStrings.pageOf(pageIndex + 1, pageCount.coerceAtLeast(1)),
                color = contentColor.copy(alpha = 0.7f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            IconAction(InkIcons.ChevronRight, IosStrings.addPage, contentColor, pageIndex + 1 < pageCount, onNextPage)
            Spacer(Modifier.width(8.dp))
            IconAction(InkIcons.Plus, IosStrings.addPage, accent, true, onAddPage)
        }
    }
}

@Composable
internal fun IconAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val c = if (enabled) tint else tint.copy(alpha = 0.25f)
    Icon(
        icon,
        contentDescription = label,
        tint = c,
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .size(24.dp)
            .glassClickable(onClick = { if (enabled) onClick() }, shape = RoundedCornerShape(8.dp))
            .padding(6.dp)
    )
}

@Composable
internal fun EditorToolBar(
    isDark: Boolean,
    contentColor: Color,
    highlighter: Boolean,
    eraser: Boolean,
    strokeWidth: Float,
    onHighlighter: () -> Unit,
    onEraser: () -> Unit,
    onWidthChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(20.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ToolToggle(
            icon = if (highlighter) InkIcons.Highlighter else InkIcons.Pen,
            label = if (highlighter) IosStrings.highlight else IosStrings.pen,
            active = highlighter && !eraser,
            isDark = isDark,
            contentColor = contentColor,
            onClick = onHighlighter
        )
        ToolToggle(
            icon = InkIcons.Eraser,
            label = IosStrings.eraser,
            active = eraser,
            isDark = isDark,
            contentColor = contentColor,
            onClick = onEraser
        )
        Spacer(Modifier.weight(1f))
        IconAction(InkIcons.Minus, IosStrings.strokeWidth, contentColor, true) { onWidthChange((strokeWidth - 1f).coerceAtLeast(1f)) }
        Text("${strokeWidth.toInt()}", color = contentColor.copy(alpha = 0.75f), fontSize = 13.sp)
        IconAction(InkIcons.Plus, IosStrings.strokeWidth, contentColor, true) { onWidthChange((strokeWidth + 1f).coerceAtMost(24f)) }
    }
}

@Composable
internal fun ToolToggle(
    icon: ImageVector,
    label: String,
    active: Boolean,
    isDark: Boolean,
    contentColor: Color,
    onClick: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(12.dp))
            .glassClickable(onClick = onClick, shape = RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, contentDescription = label, tint = if (active) accent else contentColor, modifier = Modifier.size(17.dp))
        Text(
            text = label,
            color = if (active) accent else contentColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
internal fun EditorPaletteBar(
    isDark: Boolean,
    contentColor: Color,
    palette: List<Color>,
    selected: Color,
    onSelect: (Color) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        palette.forEach { c ->
            Box(
                modifier = Modifier
                    .size(if (c == selected) 30.dp else 24.dp)
                    .background(c, CircleShape)
                    .border(
                        width = if (c == selected) 2.dp else 1.dp,
                        color = contentColor.copy(alpha = if (c == selected) 0.9f else 0.25f),
                        shape = CircleShape
                    )
                    .glassClickable(onClick = { onSelect(c) }, shape = CircleShape)
            )
        }
    }
}
