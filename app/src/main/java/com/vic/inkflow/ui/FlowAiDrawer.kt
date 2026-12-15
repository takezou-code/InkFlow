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
import androidx.compose.material.icons.outlined.Bolt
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
 * Flow 編輯器的左側 AI 抽屜（覆蓋式、無遮罩），外殼抄 PDF 編輯器的 AI 側邊欄：
 * 左滑入大卡片（寬度比例制）、卡片頂部細條左邊是對話/編輯、右上角 24dp 小圓鈕切換來源、
 * 關閉靠頂欄入口鈕與系統返回。逐字稿與網頁 AI 沿用 [LocalAiPanel]／[AiWebPanel]。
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
    runProjectAgent: (suspend (instruction: String, config: LocalAiConfig, onProgress: (String) -> Unit) -> ProjectAgentResult)? = null,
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
        // 寬度照 PDF 的 AI 抽屜：以可用寬度比例為準（預設 42%、上限 80%、下限 320dp），
        // 不再是 320-560dp 的窄卡；拖曳結果仍存 dp 進 prefs（舊值 <320 會被下限鉗住）。
        var widthDp by remember { mutableFloatStateOf(prefs.getFloat(KEY_FLOW_AI_DRAWER_WIDTH, 0f)) }
        val drawerWidth = if (narrow) {
            maxWidth * 0.92f
        } else {
            (if (widthDp > 0f) widthDp.dp else maxWidth * 0.42f)
                .coerceIn(320.dp, maxWidth * 0.8f)
        }
        // 拖曳 lambda 在手勢 scope 裡，maxWidth 會被遮蔽；先把數字存成一般變數。
        val defaultDrawerDp = maxWidth.value * 0.42f
        val maxDrawerDp = maxWidth.value * 0.8f

        var tab by remember { mutableIntStateOf(0) } // 0=對話 1=編輯
        var source by remember { mutableIntStateOf(initialSource.coerceIn(0, 2)) } // 0=本地 1=網頁 2=NVIDIA

        // AI 來源循環（統一規格，與 PDF 編輯器同一顆 24dp 小圓鈕）：點一下換下一個來源。
        // 順序：本地(Basalt) → NVIDIA(有填 key 才有這站) → 網頁各家依序 → 回本地。
        // 網頁那段若只停在「換下一家」會永遠繞不回本地，所以以「目前是不是清單最後一家」
        // 判斷：是最後一家才往下一個站走，否則先在網頁裡輪替。
        val drawerContext = LocalContext.current
        val enabledProviders = parseEnabledProviders(prefs.getString(KEY_AI_ENABLED_PROVIDERS, null))
        val localReady = LocalAiConfig.read(prefs).ready
        val nvidiaConfigured = nvidiaStationConfigured(prefs)
        val webIndex = enabledProviders.indexOf(aiProvider)
        val isLastWeb = webIndex < 0 || webIndex == enabledProviders.lastIndex
        val nextSourceLabel = when (source) {
            0 -> if (nvidiaConfigured) "NVIDIA" else aiProvider.label
            2 -> nextEnabledProvider(aiProvider, enabledProviders).label
            else -> when {
                !isLastWeb -> nextEnabledProvider(aiProvider, enabledProviders).label
                localReady -> "本地模型"
                nvidiaConfigured -> "NVIDIA"
                else -> aiProvider.label
            }
        }

        fun cycleSource() {
            when (source) {
                0 -> source = if (nvidiaConfigured) 2 else 1
                2 -> {
                    source = 1
                    // 進站時若目前的網頁 AI 已是清單最後一家，順勢圈回第一家，循環才看得到每一家。
                    if (isLastWeb && enabledProviders.size > 1) onCycleProvider()
                }
                else -> when {
                    !isLastWeb -> onCycleProvider()
                    localReady -> source = 0
                    nvidiaConfigured -> source = 2
                    else -> Toast.makeText(
                        drawerContext,
                        "只有一個 AI 可用，請到設定開啟更多",
                        Toast.LENGTH_SHORT
                    ).show()
                }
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
                    // 卡片頂部細條（抄 PDF AI 抽屜的構成）：左＝對話/編輯分段條、右上角＝切換來源的小圓鈕。
                    // PDF 那邊沒有標頭列，內容貼齊卡片、切換鈕浮在右上角；Flow 的本地面板頂列有
                    // 模型/重新整理按鈕，所以保留這一條細條讓小圓鈕有位置、不去壓面板自己的按鈕。
                    // 標題與關閉鈕拿掉：與 PDF 相同，開關靠頂欄 AI 入口鈕再按一次／系統返回。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassSegmentedBar(
                            options = listOf("對話", "編輯"),
                            selectedIndex = tab,
                            onSelect = { tab = it },
                            isDark = isDarkTheme,
                            modifier = Modifier.width(112.dp)
                        )
                        Spacer(Modifier.weight(1f))
                        val cycleGlyph = when (source) {
                            0 -> Icons.Outlined.Psychology
                            2 -> Icons.Outlined.Bolt
                            else -> when (aiProvider.glyph) {
                                AiGlyph.SPARK -> Icons.Outlined.AutoAwesome
                                AiGlyph.CHAT -> Icons.Filled.ChatBubble
                            }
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
                    }

                    // 標頭第二列（只有網頁模式需要；本地模式由面板自己顯示模型）
                    if (source == 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 現在是哪家只用文字顯示；切換一律走右上角小圓鈕（本地→各家循環），
                            // 不再讓這個標籤自己兼任切換（它只能在網頁之間輪替，會讓「回本地」按不到）。
                            Text(
                                text = aiProvider.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp)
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

                    if (source == 0 || source == 2) {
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
                            // API 站跟著來源走：本地=Basalt 槽、NVIDIA=它自己的槽（模型選擇寫回各站的 key）。
                            apiConfig = if (source == 2) nvidiaLocalAiConfig(prefs) else LocalAiConfig.read(prefs),
                            apiModelKey = if (source == 2) KEY_NVIDIA_MODEL else KEY_LOCAL_AI_MODEL,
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
                                    val current = if (widthDp > 0f) widthDp else defaultDrawerDp
                                    widthDp = (current + delta)
                                        .coerceIn(320f, maxDrawerDp)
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
