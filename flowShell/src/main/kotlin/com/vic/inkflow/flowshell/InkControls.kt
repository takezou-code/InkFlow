package com.vic.inkflow.flowshell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon

/**
 * InkFlow 自己的控件庫。
 *
 * 為什麼不用 Material3 的 Button／Switch／Slider：殼層與 webui 是同一套設計語言，
 * webui 是自製 CSS；殼層若用 M3 預設元件，圓角、高度、顏色、動效都會跟網頁不同，
 * 整體看起來就像兩個產品拼接。這裡只保留 Compose 的排版與手勢，外觀全部自己畫。
 */

enum class InkButtonKind { Primary, Secondary, Ghost, Danger }

/** 文字版（多數場合）。 */
@Composable
fun InkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: InkButtonKind = InkButtonKind.Secondary,
    enabled: Boolean = true
) {
    InkButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        kind = kind
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

/** 內容版：與 M3 的 `Button(onClick) { ... }` 呼叫形狀相同，方便整批替換。 */
@Composable
fun InkButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: InkButtonKind = InkButtonKind.Secondary,
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(
        when (kind) {
            InkButtonKind.Primary -> MaterialTheme.colorScheme.primary
            InkButtonKind.Secondary -> MaterialTheme.colorScheme.surfaceVariant
                .copy(alpha = if (hovered) 0.9f else 0.55f)
            InkButtonKind.Ghost -> if (hovered) MaterialTheme.colorScheme.surfaceVariant
                .copy(alpha = 0.5f) else Color.Transparent
            InkButtonKind.Danger -> MaterialTheme.colorScheme.error.copy(
                alpha = if (hovered) 0.25f else 0.14f
            )
        },
        label = "ink-btn-bg"
    )
    val fg = when (kind) {
        InkButtonKind.Primary -> MaterialTheme.colorScheme.onPrimary
        InkButtonKind.Secondary, InkButtonKind.Ghost -> MaterialTheme.colorScheme.onSurface
        InkButtonKind.Danger -> MaterialTheme.colorScheme.error
    }
    val showBorder = kind != InkButtonKind.Primary
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .height(30.dp)
            .clip(shape)
            .background(bg)
            .then(
                if (showBorder) Modifier.border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    shape
                ) else Modifier
            )
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides
                (if (enabled) fg else fg.copy(alpha = 0.4f))
        ) {
            content()
        }
    }
}

@Composable
fun InkIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (hovered) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(size * 0.6f), tint = tint)
    }
}

/** 小尺寸開關：36×20 的藥丸，取代 M3 的大 Switch。 */
@Composable
fun InkSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val knob by animateDpAsState(if (checked) 16.dp else 2.dp, label = "knob")
    val track by animateColorAsState(
        if (checked) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        label = "track"
    )
    Box(
        modifier
            .size(width = 36.dp, height = 20.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(track)
            .clickable { onCheckedChange(!checked) }
            .padding(2.dp)
    ) {
        Box(
            Modifier
                .offset(x = knob)
                .size(16.dp)
                .background(
                    if (checked) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    CircleShape
                )
        )
    }
}

@Composable
fun InkRadio(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier
            .size(18.dp)
            .clip(CircleShape)
            .border(
                1.5.dp,
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
                CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(Modifier.size(9.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
        }
    }
}

/** 自製滑桿：細軌道＋圓形拖曳點，沒有 M3 的刻度點與大陰影。 */
@Composable
fun InkSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    /** 與 M3 Slider 同名：刻度數（0＝連續）。呼叫端不用改參數。 */
    steps: Int = 0
) {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it != 0f } ?: 1f
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    fun update(x: Float, width: Int) {
        if (width <= 0) return
        var raw = valueRange.start + span * (x / width).coerceIn(0f, 1f)
        if (steps > 0) {
            val stepSize = span / (steps + 1)
            raw = (Math.round((raw - valueRange.start) / stepSize) * stepSize +
                valueRange.start).coerceIn(valueRange.start, valueRange.endInclusive)
        }
        onValueChange(raw)
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(26.dp)
            .pointerInput(valueRange) {
                detectTapGestures { update(it.x, size.width) }
            }
            .pointerInput(valueRange) {
                detectDragGestures { change, _ -> update(change.position.x, size.width) }
            }
    ) {
        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
            val cy = size.height / 2
            val trackH = 4.dp.toPx()
            drawRoundRect(
                color = Color(0xFF334155).copy(alpha = 0.6f),
                topLeft = Offset(0f, cy - trackH / 2),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(trackH / 2)
            )
            drawRoundRect(
                color = Color(0xFF6366F1),
                topLeft = Offset(0f, cy - trackH / 2),
                size = Size(size.width * fraction, trackH),
                cornerRadius = CornerRadius(trackH / 2)
            )
            drawCircle(
                color = Color(0xFF6366F1),
                radius = 7.dp.toPx(),
                center = Offset(size.width * fraction, cy)
            )
            drawCircle(
                color = Color(0xFFF8FAFC),
                radius = 3.dp.toPx(),
                center = Offset(size.width * fraction, cy)
            )
        }
    }
}

/** 自製輸入框：標籤在上、扁平底線框，不用 M3 的浮動 label。 */
@Composable
fun InkField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true
) {
    Column(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        val shape = RoundedCornerShape(8.dp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onSurface
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    shape
                )
                .padding(horizontal = 10.dp, vertical = 8.dp)
        )
    }
}
