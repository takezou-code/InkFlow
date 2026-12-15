package com.vic.inkflow.ui

import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vic.inkflow.ui.theme.ShapeLg

/** AI 抽屜寬度（dp）存在 prefs；平板記住上次拖到多寬。 */
const val KEY_FLOW_AI_DRAWER_WIDTH = "flow_ai_drawer_width"

/**
 * Flow 編輯器的左側 AI 抽屜（覆蓋式、無遮罩）。
 *
 * 本輪只做 Android：抽屜殼、來源切換、對話／編輯切換、拖寬都在這裡；
 * 逐字稿與網頁 AI 各自沿用 [LocalAiPanel]／[AiWebPanel]，不重寫引擎。
 */
@Composable
internal fun FlowAiDrawer(
    visible: Boolean,
    onClose: () -> Unit,
    prefs: SharedPreferences,
    isDarkTheme: Boolean,
    initialSource: Int = 0,
    localMessages: SnapshotStateList<LocalChatMessage>,
    readDoc: suspend () -> String,
    readSelection: suspend () -> String,
    onAppendMarkdown: (String) -> Unit,
    onApplyEdits: (editsJson: String, label: String) -> Unit,
    onPersistMessage: (LocalChatMessage) -> Unit,
    onMarkApplied: (LocalChatMessage) -> Unit,
    onDeleteAssistantAfter: (Long) -> Unit,
    onDeleteMessages: (List<LocalChatMessage>) -> Unit,
    onUndoApplied: (LocalChatMessage) -> Unit,
    readSummary: suspend () -> String?,
    saveSummary: suspend (summary: String, coveredUptoId: Long, removedDbIds: List<Long>) -> Unit,
    projectFolderId: String? = null,
    projectFolderName: String? = null,
    readProjectBlock: suspend (query: String) -> ProjectBlock = { ProjectBlock() },
    /** M5b-1：agent 讀筆記回答；null 代表這條通道不提供（本地面板會退回單次注入）。 */
    runProjectAgent: (suspend (instruction: String, onProgress: (String) -> Unit) -> ProjectAgentResult)? = null,
    onClearHistory: () -> Unit,
    aiProvider: AiProvider,
    onCycleProvider: () -> Unit,
    aiHost: String?,
    aiInitialUrl: String?,
    onUrlChanged: (String) -> Unit,
    webEditRequest: AiRequest?,
    onWebEditRequestConsumed: () -> Unit,
    onWebEditSend: (String) -> Unit,
    onPickedJson: (String) -> Unit,
    aiScope: kotlinx.coroutines.CoroutineScope,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val narrow = maxWidth < 900.dp
        var widthDp by remember { mutableFloatStateOf(prefs.getFloat(KEY_FLOW_AI_DRAWER_WIDTH, 420f)) }
        val drawerWidth = if (narrow) maxWidth * 0.92f else widthDp.dp.coerceIn(320.dp, 560.dp)

        var tab by remember { mutableIntStateOf(0) } // 0=對話 1=編輯
        var source by remember { mutableIntStateOf(initialSource.coerceIn(0, 1)) } // 0=本地 1=網頁

        // AI 來源切換（統一規格，與 PDF 編輯器同一顆 24dp 小圓鈕）：點一下換下一個來源。
        // 順序：本地模型（有設定才算數）→ 啟用的網頁 AI 依序輪替 → 回本地。本地未設定時
        // 網頁只剩一家就無處可去，給 Toast 而不是默默無反應（比照 PDF 的 switchAiProvider）。
        val drawerContext = LocalContext.current
        val enabledProviders = parseEnabledProviders(prefs.getString(KEY_AI_ENABLED_PROVIDERS, null))
        val localReady = LocalAiConfig.read(prefs).ready
        val nextSourceLabel = when {
            source == 0 -> aiProvider.label
            enabledProviders.size > 1 -> nextEnabledProvider(aiProvider, enabledProviders).label
            localReady -> "本地模型"
            else -> aiProvider.label
        }

        fun cycleSource() {
            when {
                source == 0 -> source = 1
                enabledProviders.size > 1 -> onCycleProvider()
                localReady -> source = 0
                else -> Toast.makeText(
                    drawerContext,
                    "只有一個 AI 可用，請到設定開啟更多",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val editMode = tab == 1

        var webInput by remember { mutableStateOf("") }
        var collectAllId by remember { mutableIntStateOf(0) }
        var webProposal by remember { mutableStateOf<List<FlowEditBlock>>(emptyList()) }
        var webProposalId by remember { mutableStateOf(0L) }
        var webProposalDoc by remember { mutableStateOf("") }
        var showWebProposal by remember { mutableStateOf(false) }
        var webNotice by remember { mutableStateOf<String?>(null) }
        var aiPickMode by remember { mutableStateOf(false) }
        val aiPickEnterId = remember { mutableIntStateOf(0) }
        val aiPickCollectId = remember { mutableIntStateOf(0) }

        // 切換來源／模式就重置圈選，避免按鈕狀態跨站殘留。
        LaunchedEffect(source, tab) {
            aiPickMode = false
            showWebProposal = false
        }

        LaunchedEffect(showWebProposal) {
            if (showWebProposal) {
                webProposalDoc = runCatching { readDoc() }.getOrDefault("")
            }
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(initialOffsetX = { -it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { -it }) + fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(drawerWidth)
                    .padding(vertical = 8.dp, horizontal = 8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .fauxGlassPanel(isDarkTheme, RoundedCornerShape(26.dp))
                        // 抽屜壓在「正亮的文件」上：玻璃 tint 太透，逐字稿字會被後面的字干擾。
                        // 這裡只補這個抽屜的不透明度（中性色，不動共用件的 tint 數值）；
                        // 使用者指定「不透明」→ 拉到近實心，要透一點再降這兩個數。
                        .background(
                            if (isDarkTheme) Color.Black.copy(alpha = 0.85f)
                            else Color.White.copy(alpha = 0.92f),
                            RoundedCornerShape(26.dp)
                        )
                        .padding(6.dp)
                ) {
                    // 標頭第一列：標題／對話-編輯／來源小圓鈕／關閉
                    // 來源切換與 PDF 編輯器統一：右上角 24dp 小圓鈕循環（本地→網頁各家），
                    // 不再用「本地｜網頁」分段條；「對話｜編輯」是 Flow 專屬模式，保留分段條。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "AI 討論",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        Spacer(Modifier.width(6.dp))
                        GlassSegmentedBar(
                            options = listOf("對話", "編輯"),
                            selectedIndex = tab,
                            onSelect = { tab = it },
                            isDark = isDarkTheme,
                            modifier = Modifier.width(112.dp)
                        )
                        Spacer(Modifier.weight(1f))
                        val cycleGlyph = if (source == 0) Icons.Outlined.Psychology else when (aiProvider.glyph) {
                            AiGlyph.SPARK -> Icons.Outlined.AutoAwesome
                            AiGlyph.CHAT -> Icons.Filled.ChatBubble
                        }
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .pressableGlass(
                                    interactionSource = remember { MutableInteractionSource() }
                                )
                                .pointerInput(Unit) {
                                    detectTapGestures { cycleSource() }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = cycleGlyph,
                                contentDescription = "切換 AI 到 $nextSourceLabel",
                                modifier = Modifier.size(14.dp),
                                tint = glassContentColor(isDarkTheme)
                            )
                        }
                        Spacer(Modifier.width(2.dp))
                        EditorIconButton(
                            onClick = onClose,
                            isActive = false,
                            icon = Icons.Outlined.Close,
                            contentDescription = "關閉 AI"
                        )
                    }

                    // 標頭第二列（只有網頁模式需要；本地模式由面板自己顯示模型）
                    if (source == 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassTextButton(
                                text = aiProvider.label,
                                onClick = onCycleProvider,
                                color = MaterialTheme.colorScheme.primary
                            )
                            GlassTextButton(
                                text = when {
                                    editMode -> "讀取回覆"
                                    aiPickMode -> "完成圈選"
                                    else -> "圈選回覆"
                                },
                                onClick = {
                                    if (editMode) {
                                        webNotice = null
                                        collectAllId++
                                    } else if (!aiPickMode) {
                                        aiPickMode = true
                                        aiPickEnterId.intValue++
                                    } else {
                                        aiPickMode = false
                                        aiPickCollectId.intValue++
                                    }
                                },
                                color = if (aiPickMode) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = when {
                                    editMode -> "輸入指令 → 送出 → 回完按「讀取回覆」"
                                    aiPickMode -> "點回覆內容，再按一次完成"
                                    else -> "在網頁提問；回覆可圈選寫入文件"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    webNotice?.let { text ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                        )
                    }

                    if (source == 0) {
                        LocalAiPanel(
                            prefs = prefs,
                            isDarkTheme = isDarkTheme,
                            messages = localMessages,
                            editMode = editMode,
                            readDoc = readDoc,
                            readSelection = readSelection,
                            onAppend = onAppendMarkdown,
                            onApplyEdits = onApplyEdits,
                            onPersist = onPersistMessage,
                            onMarkApplied = onMarkApplied,
                            onDeleteAssistantAfter = onDeleteAssistantAfter,
                            onDeleteMessages = onDeleteMessages,
                            onUndoApplied = onUndoApplied,
                            readSummary = readSummary,
                            saveSummary = saveSummary,
                            projectFolderId = projectFolderId,
                            projectFolderName = projectFolderName,
                            readProjectBlock = readProjectBlock,
                            runProjectAgent = runProjectAgent,
                            onClear = onClearHistory,
                            scope = aiScope,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            key(aiProvider) {
                                AiWebPanel(
                                    request = if (editMode) webEditRequest else null,
                                    onPromptConsumed = onWebEditRequestConsumed,
                                    pickEnterId = aiPickEnterId.intValue,
                                    pickCollectId = aiPickCollectId.intValue,
                                    collectAllId = collectAllId,
                                    onCollectedText = { json ->
                                        val text = flowPicksToMarkdown(json)
                                        val blocks = FlowEditBlocks.parse(text)
                                        if (blocks.isEmpty()) {
                                            webNotice =
                                                "沒有解析到可套用的編輯；請確認 AI 回了 SEARCH/REPLACE 區塊。"
                                        } else {
                                            webNotice = null
                                            val message = LocalChatMessage(
                                                role = "assistant",
                                                content = text,
                                                kind = "edit",
                                                editsJson = FlowEditBlocks.encode(blocks)
                                            )
                                            localMessages.add(message)
                                            onPersistMessage(message)
                                            webProposalId = message.id
                                            webProposal = blocks
                                            showWebProposal = true
                                        }
                                    },
                                    onPickedJson = { json ->
                                        aiPickMode = false
                                        onPickedJson(json)
                                    },
                                    webLight = !isDarkTheme,
                                    provider = aiProvider,
                                    hostOverride = aiHost,
                                    initialUrl = aiInitialUrl,
                                    onUrlChanged = onUrlChanged,
                                    active = true,
                                    modifier = Modifier.fillMaxSize(),
                                    onClose = onClose
                                )
                            }

                            // 編輯提案用原生的卡片覆蓋在網頁上；WebView 留在底層不重建。
                            if (showWebProposal) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(8.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "AI 編輯提案",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        GlassTextButton(
                                            text = "回到網頁",
                                            onClick = { showWebProposal = false },
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .verticalScroll(rememberScrollState())
                                    ) {
                                        FlowEditProposal(
                                            blocks = webProposal,
                                            docText = webProposalDoc,
                                            isDarkTheme = isDarkTheme,
                                            onApply = { indices ->
                                                val chosen = indices.mapNotNull {
                                                    webProposal.getOrNull(it)
                                                }
                                                if (chosen.isNotEmpty()) {
                                                    onApplyEdits(
                                                        FlowEditBlocks.encode(chosen),
                                                        "web-edit"
                                                    )
                                                    localMessages
                                                        .firstOrNull { it.id == webProposalId }
                                                        ?.let(onMarkApplied)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        if (editMode) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.Bottom
                            ) {
                                OutlinedTextField(
                                    value = webInput,
                                    onValueChange = { webInput = it },
                                    placeholder = { Text("編輯指令（例：把第二段改短）") },
                                    maxLines = 3,
                                    colors = glassFieldColors(isDarkTheme),
                                    shape = ShapeLg,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                GlassTextButton(
                                    text = "送出",
                                    onClick = {
                                        val text = webInput.trim()
                                        if (text.isNotEmpty()) {
                                            webInput = ""
                                            onWebEditSend(text)
                                        }
                                    },
                                    enabled = webInput.isNotBlank(),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // 右緣拖曳把手（窄畫面固定 92%，不給拖）
                if (!narrow) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(10.dp)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        prefs.edit()
                                            .putFloat(KEY_FLOW_AI_DRAWER_WIDTH, widthDp)
                                            .apply()
                                    }
                                ) { change, dragAmount ->
                                    change.consume()
                                    val delta = with(density) { dragAmount.toDp().value }
                                    widthDp = (widthDp + delta).coerceIn(320f, 560f)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height(44.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                )
                        )
                    }
                }
            }
        }
    }
}
