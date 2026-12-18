package com.vic.inkflow.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.BackHand
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.HighlightAlt
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.ui.theme.GlassSelectionInk

/**
 * 原生頂欄（Android 專用）：返回／標題與存檔狀態、全部 Flow 工具、檔案動作。
 *
 * 為什麼是 `fauxGlassPanel` 而不是 `glassPanel`：頂欄下面就是 WebView，
 * Haze 取樣不到 WebView 的內容，真玻璃會變成一片透明壓在字上。
 */
internal data class FlowEditorUiState(
    val write: Boolean = true,
    val tool: String = "pen",
    val hand: Boolean = false,
    val color: String = "",
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val penWidth: Float = 3f,
    val ready: Boolean = false,
    val chars: Int = 0,
    val warnings: Int = 0,
    val saveState: String = "saved",
    val saveError: String? = null
)

@Composable
internal fun FlowEditorTopBar(
    title: String,
    state: FlowEditorUiState,
    isDarkTheme: Boolean,
    palette: List<String>,
    aiOpen: Boolean,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onModeChange: (Boolean) -> Unit,
    onTool: (String) -> Unit,
    onHand: (Boolean) -> Unit,
    onColor: (String) -> Unit,
    onWidth: (Float) -> Unit,
    onInkUndo: () -> Unit,
    onInkRedo: () -> Unit,
    onInsertBlank: () -> Unit,
    onDocUndo: () -> Unit,
    onDocRedo: () -> Unit,
    onExport: () -> Unit,
    onPrint: () -> Unit,
    onAi: () -> Unit,
    // ── AI 區（抽屜開著才顯示；控制從抽屜搬上來，抽屜只剩回覆內容最大化）──
    /** 目前來源：0=本地 1=網頁 2=NVIDIA */
    aiSource: Int = 0,
    /** API 站目前模型名（頂欄模型下拉顯示用，太長在這裡截斷） */
    aiModelName: String = "",
    aiModels: List<String> = emptyList(),
    aiModelsLoading: Boolean = false,
    /** 模型清單拉不到（連線失敗／沒有模型）：在頂欄原位顯示「無法使用」，不跳 Toast。 */
    aiModelsError: String? = null,
    onPickAiModel: (String) -> Unit = {},
    onRefreshAiModels: () -> Unit = {},
    /** 網頁站：圈選中？ */
    aiWebPickMode: Boolean = false,
    onAiWebSendDoc: () -> Unit = {},
    onAiWebPickToggle: () -> Unit = {},
    onAiWebCollect: () -> Unit = {},
    onMenuRename: () -> Unit,
    onInputMode: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingTitle by remember { mutableStateOf(false) }
    var titleDraft by remember { mutableStateOf(title) }
    var showMenu by remember { mutableStateOf(false) }
    var showWidth by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }

    LaunchedEffect(title) {
        if (!editingTitle) titleDraft = title
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .fauxGlassPanel(
                isDarkTheme,
                RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(60.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ── 左：返回＋標題／狀態 ────────────────────────────────────────
            EditorIconButton(
                onClick = onBack,
                isActive = false,
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回書庫",
                size = 34.dp
            )
            Spacer(Modifier.width(8.dp))
            // 固定寬度：狀態文字（字數／存檔狀態）會一直變，內容寬度會讓整排工具
            // 跟著左右跳。寧可讓標題省略號，也不要工具列抖。
            Column(
                modifier = Modifier.width(200.dp)
            ) {
                if (editingTitle) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicTextField(
                            value = titleDraft,
                            onValueChange = { titleDraft = it.take(80) },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    val next = titleDraft.trim()
                                    if (next.isNotEmpty() && next != title) onRename(next)
                                    editingTitle = false
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(remember { FocusRequester() })
                        )
                        EditorIconButton(
                            onClick = {
                                val next = titleDraft.trim()
                                if (next.isNotEmpty() && next != title) onRename(next)
                                editingTitle = false
                            },
                            isActive = false,
                            icon = Icons.Outlined.Check,
                            contentDescription = "確認改名",
                            size = 28.dp
                        )
                        Spacer(Modifier.width(2.dp))
                        EditorIconButton(
                            onClick = {
                                titleDraft = title
                                editingTitle = false
                            },
                            isActive = false,
                            icon = Icons.Outlined.Close,
                            contentDescription = "取消改名",
                            size = 28.dp
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = title.ifBlank { "未命名" },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clickable {
                                    titleDraft = title
                                    editingTitle = true
                                }
                        )
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clickable {
                                    titleDraft = title
                                    editingTitle = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            androidx.compose.material3.Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = "重新命名",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
                Text(
                    text = statusLine(state),
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        state.saveError != null -> MaterialTheme.colorScheme.error
                        !state.ready -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(10.dp))

            // ── 中：模式＋工具（可橫向捲動，窄畫面不擠爆）────────────────────
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                ModeSegment(
                    write = state.write,
                    isDarkTheme = isDarkTheme,
                    enabled = state.ready,
                    onModeChange = onModeChange
                )
                Spacer(Modifier.width(6.dp))

                if (state.write) {
                    Box {
                        EditorIconButton(
                            onClick = {
                                if (state.tool == "pen") showWidth = !showWidth else onTool("pen")
                            },
                            isActive = state.tool == "pen",
                            icon = Icons.Outlined.Brush,
                            contentDescription = "畫筆",
                            size = 34.dp
                        )
                        SolidGlassMenu(
                            expanded = showWidth,
                            onDismissRequest = { showWidth = false },
                            isDark = isDarkTheme
                        ) {
                            Column(modifier = Modifier.width(210.dp).padding(12.dp)) {
                                Text(
                                    text = "筆寬 ${state.penWidth.toInt()} px",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Slider(
                                    value = state.penWidth.coerceIn(1f, 8f),
                                    onValueChange = onWidth,
                                    valueRange = 1f..8f,
                                    steps = 6
                                )
                            }
                        }
                    }
                    EditorIconButton(
                        onClick = { onTool("eraser") },
                        isActive = state.tool == "eraser",
                        icon = Icons.Outlined.Delete,
                        contentDescription = "橡皮擦（整筆擦除）",
                        size = 34.dp
                    )
                    EditorIconButton(
                        onClick = { onHand(!state.hand) },
                        isActive = state.hand,
                        icon = Icons.Outlined.BackHand,
                        contentDescription = "手指捲動（不畫）",
                        size = 34.dp
                    )
                    Spacer(Modifier.width(4.dp))
                    palette.forEach { hex ->
                        ColorDot(
                            hex = hex,
                            selected = state.color.equals(hex, ignoreCase = true),
                            onClick = { onColor(hex) }
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    EditorIconButton(
                        onClick = onInkUndo,
                        isActive = false,
                        icon = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "復原筆跡",
                        size = 34.dp
                    )
                    EditorIconButton(
                        onClick = onInkRedo,
                        isActive = false,
                        icon = Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "重做筆跡",
                        size = 34.dp
                    )
                } else {
                    EditorIconButton(
                        onClick = onDocUndo,
                        isActive = false,
                        icon = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "復原文件",
                        size = 34.dp
                    )
                    EditorIconButton(
                        onClick = onDocRedo,
                        isActive = false,
                        icon = Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "重做文件",
                        size = 34.dp
                    )
                }
                EditorIconButton(
                    onClick = onInsertBlank,
                    isActive = false,
                    icon = Icons.Outlined.Add,
                    contentDescription = "插入手寫留白",
                    size = 34.dp
                )
            }

            Spacer(Modifier.width(8.dp))

            // ── AI 區（抽屜開著才出現）：API 站放模型下拉＋重新整理；
            //    網頁站放送文件／圈選／讀取三顆小鈕（照 PDF 工具列匯入鈕的位置）。
            if (aiOpen && aiSource != 1) {
                Box(Modifier.widthIn(max = 190.dp)) {
                    // 拉不到模型就在原位說「模型無法使用」＋短原因；不再跳全畫面 Toast。
                    val modelLabel = when {
                        aiModelsError != null -> "模型無法使用"
                        else -> aiModelName.ifBlank { "選擇模型" }.let {
                            if (it.length > 22) it.take(22) + "…" else it
                        }
                    }
                    GlassTextButton(
                        text = modelLabel,
                        onClick = { modelMenu = true },
                        color = if (aiModelsError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                    SolidGlassMenu(
                        expanded = modelMenu,
                        onDismissRequest = { modelMenu = false },
                        isDark = isDarkTheme
                    ) {
                        when {
                            aiModelsError != null -> {
                                GlassMenuItem(
                                    text = "無法取得模型：$aiModelsError（按 🔄 重試）",
                                    isDark = isDarkTheme,
                                    onClick = { modelMenu = false }
                                )
                            }
                            aiModels.isEmpty() -> {
                                GlassMenuItem(
                                    text = if (aiModelsLoading) "載入中…" else "沒有模型（點重新整理）",
                                    isDark = isDarkTheme,
                                    onClick = { modelMenu = false }
                                )
                            }
                            else -> {
                                aiModels.forEach { m ->
                                    GlassMenuItem(
                                        text = if (m == aiModelName) "✓ $m" else m,
                                        isDark = isDarkTheme,
                                        onClick = {
                                            onPickAiModel(m)
                                            modelMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.width(2.dp))
                EditorIconButton(
                    onClick = onRefreshAiModels,
                    isActive = false,
                    icon = Icons.Outlined.Refresh,
                    contentDescription = "重新整理模型清單",
                    size = 32.dp
                )
                Spacer(Modifier.width(2.dp))
            }
            if (aiOpen && aiSource == 1) {
                EditorIconButton(
                    onClick = onAiWebSendDoc,
                    isActive = false,
                    icon = Icons.Outlined.DocumentScanner,
                    contentDescription = "送文件給 AI 改（貼上不送出，在網站裡改指令再送）",
                    size = 32.dp
                )
                Spacer(Modifier.width(2.dp))
                EditorIconButton(
                    onClick = onAiWebPickToggle,
                    isActive = aiWebPickMode,
                    icon = Icons.Outlined.HighlightAlt,
                    contentDescription = if (aiWebPickMode) "完成圈選" else "圈選回覆",
                    size = 32.dp
                )
                Spacer(Modifier.width(2.dp))
                EditorIconButton(
                    onClick = onAiWebCollect,
                    isActive = false,
                    icon = Icons.Filled.Download,
                    contentDescription = "讀取回覆（抓回覆裡的編輯提案）",
                    size = 32.dp
                )
                Spacer(Modifier.width(2.dp))
            }

            // ── 右：檔案動作 ────────────────────────────────────────────────
            EditorIconButton(
                onClick = onExport,
                isActive = false,
                icon = Icons.Outlined.Share,
                contentDescription = "匯出 .md",
                size = 34.dp
            )
            Spacer(Modifier.width(2.dp))
            EditorIconButton(
                onClick = onPrint,
                isActive = false,
                icon = Icons.Outlined.Print,
                contentDescription = "列印",
                size = 34.dp
            )
            Spacer(Modifier.width(2.dp))
            EditorIconButton(
                onClick = onAi,
                isActive = aiOpen,
                // AI 入口鈕與 PDF 編輯器統一：Psychology 圖示＋32dp（EditorChrome toolButtonSize），
                // 不隨 provider 變；開啟時 isActive 亮起同一個狀態。
                icon = Icons.Outlined.Psychology,
                contentDescription = "AI 助手",
                size = 32.dp
            )
            Spacer(Modifier.width(2.dp))
            Box {
                EditorIconButton(
                    onClick = { showMenu = true },
                    isActive = false,
                    icon = Icons.Outlined.MoreVert,
                    contentDescription = "更多操作",
                    size = 34.dp
                )
                SolidGlassMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    isDark = isDarkTheme
                ) {
                    GlassMenuItem("重新命名", Icons.Outlined.Edit, isDarkTheme) {
                        showMenu = false
                        onMenuRename()
                    }
                    GlassMenuItem("輸入模式", Icons.Outlined.BackHand, isDarkTheme) {
                        showMenu = false
                        onInputMode()
                    }
                    GlassMenuItem("刪除", Icons.Outlined.DeleteOutline, isDarkTheme) {
                        showMenu = false
                        onDelete()
                    }
                }
            }
        }
    }
}

@Composable
private fun statusLine(state: FlowEditorUiState): String {
    if (!state.ready) return "載入中…"
    val save = when {
        // 只寫「存檔失敗」沒有用：使用者與 log 都拿不到原因。訊息由 webui 一路帶上來。
        state.saveError != null -> "存檔失敗：${state.saveError}"
        state.saveState == "saving" -> "儲存中…"
        else -> "已儲存"
    }
    val mode = if (state.write) "手寫" else "編輯"
    val warn = if (state.warnings > 0) " · ⚠ ${state.warnings} 公式" else ""
    return "${state.chars} 字 · $save · $mode$warn"
}

@Composable
private fun ModeSegment(
    write: Boolean,
    isDarkTheme: Boolean,
    enabled: Boolean,
    onModeChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fauxGlassPanel(isDarkTheme, CircleShape)
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SegmentItem("編輯", !write, enabled) { onModeChange(false) }
        SegmentItem("手寫", write, enabled) { onModeChange(true) }
    }
}

@Composable
private fun SegmentItem(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .height(28.dp)
            .then(if (selected) Modifier.glassSelectionPill(CircleShape) else Modifier)
            .glassClickable(onClick = onClick, shape = CircleShape, enabled = enabled)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            // 不因 enabled 改變亮度：載入完成時整段變亮就是一次肉眼可見的閃爍。
            // enabled 只影響能不能點，外觀保持一致。
            color = if (selected) GlassSelectionInk
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f)
        )
    }
}

@Composable
private fun ColorDot(hex: String, selected: Boolean, onClick: () -> Unit) {
    val color = parseHexColor(hex) ?: Color.Gray
    Box(
        modifier = Modifier
            .size(26.dp)
            .then(if (selected) Modifier.glassSelectionPill(CircleShape) else Modifier)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(if (selected) 15.dp else 17.dp)
                .background(color, CircleShape)
        )
    }
}

private fun parseHexColor(hex: String): Color? = runCatching {
    val v = hex.trim().removePrefix("#")
    if (v.length != 6) return@runCatching null
    Color(0xFF000000 or v.toLong(16))
}.getOrNull()
