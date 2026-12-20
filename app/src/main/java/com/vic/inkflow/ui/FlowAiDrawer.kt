package com.vic.inkflow.ui

import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
    /** 目前來源：0=本地 1=網頁 2=NVIDIA（狀態在編輯器層，頂欄與抽屜共用；切換鈕浮在抽屜右上角）。 */
    source: Int,
    onSourceChange: (Int) -> Unit,
    /** 目前 API 站設定（編輯器層持有，頂欄模型選單選完即時更新）。 */
    apiConfig: LocalAiConfig,
    /** 執行中狀態（sending／job／停止），編輯器層持有：關掉抽屜再開，執行中的那一輪還在。 */
    runState: LocalAiRunState,
    /** 主題重點色（#RRGGBB）：AI 逐字稿跟著同一個變數。 */
    accentHex: String? = null,
    localMessages: SnapshotStateList<LocalChatMessage>,
    readDoc: suspend () -> String,
    readSelection: suspend () -> String,
    onAppendMarkdown: (String) -> Unit,
    onApplyEdits: (editsJson: String, label: String) -> Unit,
    /** 編輯提案進「文件內 inline diff」預覽（抽屜會被編輯器層收起）。 */
    onPreviewEdits: (editsJson: String) -> Unit = {},
    onPersistMessage: (LocalChatMessage) -> Unit,
    onMarkApplied: (LocalChatMessage) -> Unit,
    onDeleteAssistantAfter: (Long) -> Unit,
    onDeleteMessages: (List<LocalChatMessage>) -> Unit,
    onUndoApplied: (LocalChatMessage) -> Unit,
    /** M6：目前對話 id 與清單操作（面板不碰 Room，全由編輯器層執行）。 */
    conversationId: Long,
    /** v44：目前開啟的文件 id；用來擋掉共享專案對話裡屬於別份文件的編輯提案。 */
    currentDocId: String = "",
    readConversations: suspend () -> List<com.vic.inkflow.data.FlowAiConversationEntity>,
    onSwitchConversation: (Long) -> Unit,
    onRenameConversation: suspend (id: Long, title: String) -> Unit,
    onDeleteConversation: suspend (id: Long) -> Unit,
    onNewConversation: () -> Unit,
    readSummary: suspend () -> String?,
    saveSummary: suspend (summary: String, coveredUptoId: Long, removedDbIds: List<Long>) -> Unit,
    projectFolderId: String? = null,
    projectFolderName: String? = null,
    readProjectBlock: suspend (query: String) -> ProjectBlock = { ProjectBlock() },
    /** M5b-1：agent 自己讀筆記回答；M5b-2 起也帶目前文件與前幾輪對話。 */
    runProjectAgent: (suspend (instruction: String, config: LocalAiConfig, document: String, documentAttached: Boolean, history: String, onProgress: (String) -> Unit, onReasoningDelta: (String) -> Unit) -> ProjectAgentResult)? = null,
    /** M5b-2：建立 agent 草擬的新文件（回傳錯誤訊息；null＝成功）。 */
    onCreateDoc: (suspend (title: String, markdown: String) -> String?)? = null,
    aiProvider: AiProvider,
    onCycleProvider: () -> Unit,
    aiHost: String?,
    aiInitialUrl: String?,
    onUrlChanged: (String) -> Unit,
    webEditRequest: AiRequest?,
    onWebEditRequestConsumed: () -> Unit,
    // 網頁圈選／提案狀態由編輯器層持有，操作鈕在頂欄 AI 區（照 PDF 工具列匯入鈕的位置）。
    aiPickMode: Boolean,
    onAiPickModeChange: (Boolean) -> Unit,
    aiPickEnterId: Int,
    aiPickCollectId: Int,
    collectAllId: Int,
    webProposal: List<FlowEditBlock>,
    webProposalDoc: String,
    showWebProposal: Boolean,
    onShowWebProposalChange: (Boolean) -> Unit,
    /** 網頁回覆抓回來了：交給編輯器層處理（建訊息掛提案卡，或提示沒解析到）。 */
    onWebCollected: (blocks: List<FlowEditBlock>, rawText: String) -> Unit,
    onWebProposalApply: (indices: List<Int>) -> Unit,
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

        // 來源與模式狀態在編輯器層（source 參數），這裡只負責循環規則與畫面。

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
                0 -> onSourceChange(if (nvidiaConfigured) 2 else 1)
                2 -> {
                    onSourceChange(1)
                    // 進站時若目前的網頁 AI 已是清單最後一家，順勢圈回第一家，循環才看得到每一家。
                    if (isLastWeb && enabledProviders.size > 1) onCycleProvider()
                }
                else -> when {
                    !isLastWeb -> onCycleProvider()
                    localReady -> onSourceChange(0)
                    nvidiaConfigured -> onSourceChange(2)
                    else -> Toast.makeText(
                        drawerContext,
                        "只有一個 AI 可用，請到設定開啟更多",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // 切換來源就重置圈選與提案覆蓋，避免按鈕狀態跨站殘留。
        LaunchedEffect(source) {
            onAiPickModeChange(false)
            onShowWebProposalChange(false)
        }

        // 抽屜常駐 composition、只做滑動＋淡出：網頁 AI 的 WebView 一旦離開 composition
        // 就被丟掉，下次打開整個重載（白閃、草稿消失）。收起來時 active=false 讓它
        // onPause 省電，但物件與頁面狀態留著，下次打開立刻回到原畫面。
        val drawerOffset by animateDpAsState(
            targetValue = if (visible) 0.dp else -(drawerWidth + 16.dp),
            animationSpec = tween(220),
            label = "aiDrawerOffset"
        )
        val drawerAlpha by animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(if (visible) 160 else 120),
            label = "aiDrawerAlpha"
        )
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = drawerOffset)
                .alpha(drawerAlpha)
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
                        // 直接鋪主題 surface 實色＋細邊框，徹底避免文件文字從底透出來。
                        .background(
                            MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(26.dp)
                        )
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            RoundedCornerShape(26.dp)
                        )
                        .padding(6.dp)
                ) {
                    // 卡片內容吃滿全高（最大化）：控制列都搬走了——模型與網頁操作去頂欄，
                    // 對話/編輯已合併成單一模式。來源切換小圓鈕浮在卡片右上角（PDF 原樣）。
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {

                    if (source == 0 || source == 2) {
                        // 本地面板重建＝逐字稿 WebView 重新載入＝開啟時閃一下。
                        // 第一次打開後就保持溫熱（之後開抽屜是瞬間），沒用過的人不多付記憶體。
                        var localPanelWarm by remember { mutableStateOf(false) }
                        LaunchedEffect(visible) { if (visible) localPanelWarm = true }
                        if (visible || localPanelWarm) LocalAiPanel(
                            prefs = prefs,
                            isDarkTheme = isDarkTheme,
                            messages = localMessages,
                            readDoc = readDoc,
                            readSelection = readSelection,
                            onAppend = onAppendMarkdown,
                            onApplyEdits = onApplyEdits,
                            onPreviewEdits = onPreviewEdits,
                            onPersist = onPersistMessage,
                            onMarkApplied = onMarkApplied,
                            onDeleteAssistantAfter = onDeleteAssistantAfter,
                            onDeleteMessages = onDeleteMessages,
                            onUndoApplied = onUndoApplied,
                            conversationId = conversationId,
                            currentDocId = currentDocId,
                            readConversations = readConversations,
                            onSwitchConversation = onSwitchConversation,
                            onRenameConversation = onRenameConversation,
                            onDeleteConversation = onDeleteConversation,
                            onNewConversation = onNewConversation,
                            readSummary = readSummary,
                            saveSummary = saveSummary,
                            projectFolderId = projectFolderId,
                            projectFolderName = projectFolderName,
                            readProjectBlock = readProjectBlock,
                            runProjectAgent = runProjectAgent,
                            onCreateDoc = onCreateDoc,
                            // API 站設定由編輯器層持有（頂欄模型選單選完即時換），面板只管聊天。
                            apiConfig = apiConfig,
                            runState = runState,
                            accentHex = accentHex,
                            scope = aiScope,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            key(aiProvider) {
                                AiWebPanel(
                                    request = webEditRequest,
                                    onPromptConsumed = onWebEditRequestConsumed,
                                    pickEnterId = aiPickEnterId,
                                    pickCollectId = aiPickCollectId,
                                    collectAllId = collectAllId,
                                    onCollectedText = { json ->
                                        val text = flowPicksToMarkdown(json)
                                        onWebCollected(FlowEditBlocks.parse(text), text)
                                    },
                                    onPickedJson = { json ->
                                        onAiPickModeChange(false)
                                        onPickedJson(json)
                                    },
                                    webLight = !isDarkTheme,
                                    provider = aiProvider,
                                    hostOverride = aiHost,
                                    initialUrl = aiInitialUrl,
                                    onUrlChanged = onUrlChanged,
                                    // 收起時 onPause：省電但不丟頁面狀態。
                                    active = visible,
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
                                            onClick = { onShowWebProposalChange(false) },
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
                                            onApply = { indices -> onWebProposalApply(indices) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 來源切換小圓鈕：浮在卡片右上角，不佔內容高度（與 PDF AI 抽屜同一個位置）。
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
                                .align(Alignment.TopEnd)
                                .padding(10.dp)
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                    CircleShape
                                )
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    CircleShape
                                )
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
                    } // Box 內容層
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
