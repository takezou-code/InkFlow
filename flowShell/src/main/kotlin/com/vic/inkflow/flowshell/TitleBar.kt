package com.vic.inkflow.flowshell

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import java.awt.Frame
import java.awt.Point
import java.awt.event.WindowEvent

/**
 * 自繪標題列。
 *
 * 為什麼不用系統標題列：Windows 的標題列圖示固定 16px，不能放大；系統標題列也是
 * 淺色／深色另一個來源。自繪（`Window(undecorated = true)`）後圖示、按鈕、配色
 * 全部由 App 決定，與內容同一套主題。縮放由 [androidx.compose.ui.window.UndecoratedWindowResizer]
 * 保留；代價是失去 Windows 的 Snap Layout 飛出視窗（按鈕仍是最大化／還原）。
 */
@Composable
fun FrameWindowScope.ShellTitleBar() {
    val win = window
    var maximized by remember { mutableStateOf(win.extendedState == Frame.MAXIMIZED_BOTH) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(MaterialTheme.colorScheme.surface)
            .pointerInput(win) {
                detectTapGestures(onDoubleTap = {
                    win.extendedState =
                        if (win.extendedState == Frame.MAXIMIZED_BOTH) Frame.NORMAL
                        else Frame.MAXIMIZED_BOTH
                    maximized = win.extendedState == Frame.MAXIMIZED_BOTH
                })
            }
            .pointerInput(win) {
                detectDragGestures { change, drag ->
                    change.consume()
                    if (win.extendedState == Frame.MAXIMIZED_BOTH) {
                        win.extendedState = Frame.NORMAL
                        maximized = false
                    }
                    win.location = Point(win.x + drag.x.toInt(), win.y + drag.y.toInt())
                }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.width(10.dp))
        AppIcon(22.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            "InkFlow Flow",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        WindowButton(Icons.Filled.Remove, "最小化") { win.extendedState = Frame.ICONIFIED }
        WindowButton(
            if (maximized) Icons.Filled.FilterNone else Icons.Filled.CropSquare,
            if (maximized) "還原" else "最大化"
        ) {
            win.extendedState =
                if (win.extendedState == Frame.MAXIMIZED_BOTH) Frame.NORMAL
                else Frame.MAXIMIZED_BOTH
            maximized = win.extendedState == Frame.MAXIMIZED_BOTH
        }
        WindowButton(Icons.Filled.Close, "關閉", danger = true) {
            win.dispatchEvent(WindowEvent(win, WindowEvent.WINDOW_CLOSING))
        }
    }
}

private enum class ResizeSide {
    LEFT, RIGHT, TOP, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
}

/**
 * 無邊框視窗的縮放熱區（8 個邊／角落）。
 *
 * Compose 1.12 的 `UndecoratedWindowResizer` 是 internal，不能用；這裡直接改
 * `window.bounds`。熱區只有 4–10dp，蓋在內容邊緣，不影響操作。
 * 最大化時忽略（拖邊不該把視窗拉變形）。
 */
@Composable
fun WindowResizeOverlay(window: java.awt.Window) {
    Box(Modifier.fillMaxSize()) {
        ResizeZone(window, ResizeSide.TOP, Modifier.align(Alignment.TopCenter).fillMaxWidth().height(4.dp))
        ResizeZone(window, ResizeSide.BOTTOM, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp))
        ResizeZone(window, ResizeSide.LEFT, Modifier.align(Alignment.CenterStart).fillMaxHeight().width(4.dp))
        ResizeZone(window, ResizeSide.RIGHT, Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(4.dp))
        ResizeZone(window, ResizeSide.TOP_LEFT, Modifier.align(Alignment.TopStart).size(10.dp))
        ResizeZone(window, ResizeSide.TOP_RIGHT, Modifier.align(Alignment.TopEnd).size(10.dp))
        ResizeZone(window, ResizeSide.BOTTOM_LEFT, Modifier.align(Alignment.BottomStart).size(10.dp))
        ResizeZone(window, ResizeSide.BOTTOM_RIGHT, Modifier.align(Alignment.BottomEnd).size(10.dp))
    }
}

@Composable
private fun ResizeZone(window: java.awt.Window, side: ResizeSide, modifier: Modifier) {
    Box(modifier.pointerInput(window, side) {
        detectDragGestures { change, drag ->
            change.consume()
            if (window is Frame && window.extendedState == Frame.MAXIMIZED_BOTH) return@detectDragGestures
            val b = window.bounds
            var x = b.x
            var y = b.y
            var w = b.width
            var h = b.height
            val dx = drag.x.toInt()
            val dy = drag.y.toInt()
            if (side == ResizeSide.LEFT || side == ResizeSide.TOP_LEFT || side == ResizeSide.BOTTOM_LEFT) {
                x += dx; w -= dx
            }
            if (side == ResizeSide.RIGHT || side == ResizeSide.TOP_RIGHT || side == ResizeSide.BOTTOM_RIGHT) {
                w += dx
            }
            if (side == ResizeSide.TOP || side == ResizeSide.TOP_LEFT || side == ResizeSide.TOP_RIGHT) {
                y += dy; h -= dy
            }
            if (side == ResizeSide.BOTTOM || side == ResizeSide.BOTTOM_LEFT || side == ResizeSide.BOTTOM_RIGHT) {
                h += dy
            }
            if (w >= 900 && h >= 600) window.bounds = java.awt.Rectangle(x, y, w, h)
        }
    })
}

@Composable
private fun WindowButton(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val background = when {
        hovered && danger -> Color(0xFFE81123)
        hovered -> MaterialTheme.colorScheme.surfaceVariant
        else -> Color.Transparent
    }
    Box(
        Modifier
            .size(width = 44.dp, height = 36.dp)
            .background(background)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            modifier = Modifier.size(14.dp),
            tint = if (hovered && danger) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
