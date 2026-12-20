package com.vic.inkflow.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vic.inkflow.ai.AiRunBus
import com.vic.inkflow.ai.AiRunService
import com.vic.inkflow.ui.theme.ShapeLg
import com.vic.inkflow.ui.theme.ShapeMd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * AI 面板的「執行中」狀態。
 *
 * 為什麼不放在面板裡：面板關掉就離開 composition，`remember` 的 job／sending 也跟著消失，
 * 但協程其實還在跑（scope 在編輯器層）。重開面板看到「沒在跑」→ 停止鈕不見、背景繼續燒 token。
 * 這個容器由編輯器 `remember`，面板只是借用；開關抽屜不再影響正在執行的那一輪。
 */
@Stable
internal class LocalAiRunState {
    var sendingState = mutableStateOf(false)
    var statusState = mutableStateOf<String?>(null)
    var jobState = mutableStateOf<Job?>(null)
    var compactionJobState = mutableStateOf<Job?>(null)
    /** 這一輪開始的 wall-clock 毫秒數（0＝沒在跑）。面板關掉再開，計時從原點繼續，不歸零。 */
    var startedAtState = mutableStateOf(0L)
}

/**
 * Flow 文件的原生「本地模型」面板（v2）。
 *
 * 逐字稿改用內嵌 WebView（[AiChatTranscript]）重用 `markdown-it + KaTeX`，
 * 原生只留標頭、context chips、輸入列與編輯提案卡。對話由外層持久化：
 * 面板只回報「這則完成了」／「這則已套用」，不直接碰 Room。
 */
@Composable
internal fun LocalAiPanel(
    prefs: SharedPreferences,
    isDarkTheme: Boolean,
    messages: SnapshotStateList<LocalChatMessage>,
    readDoc: suspend () -> String,
    readSelection: suspend () -> String,
    onAppend: (String) -> Unit,
    onApplyEdits: (editsJson: String, label: String) -> Unit,
    /** 編輯提案改走「文件內 inline diff」：面板把提案 JSON 交給編輯器層進預覽（收抽屜＋底部操作列）。 */
    onPreviewEdits: (editsJson: String) -> Unit = {},
    onPersist: (LocalChatMessage) -> Unit,
    onMarkApplied: (LocalChatMessage) -> Unit,
    onDeleteAssistantAfter: (Long) -> Unit,
    onDeleteMessages: (List<LocalChatMessage>) -> Unit,
    onUndoApplied: (LocalChatMessage) -> Unit,
    /** M6：目前對話 id（0＝尚未建立；對話列由編輯器層持有，面板不碰 Room）。 */
    conversationId: Long,
    /** v44：目前開啟的文件 id；共享專案對話中拿來判斷提案是否屬於目前文件。 */
    currentDocId: String = "",
    /** 這份文件的對話清單（最近使用在上），展開清單與切換後重讀。 */
    readConversations: suspend () -> List<com.vic.inkflow.data.FlowAiConversationEntity>,
    onSwitchConversation: (Long) -> Unit,
    onRenameConversation: suspend (id: Long, title: String) -> Unit,
    onDeleteConversation: suspend (id: Long) -> Unit,
    /** 「新對話」不再刪除舊對話——只是換一段新的（編輯器層把 conversationId 歸零）。 */
    onNewConversation: () -> Unit,
    readSummary: suspend () -> String?,
    saveSummary: suspend (summary: String, coveredUptoId: Long, removedDbIds: List<Long>) -> Unit,
    projectFolderId: String? = null,
    projectFolderName: String? = null,
    readProjectBlock: suspend (query: String) -> ProjectBlock = { ProjectBlock() },
    /** M5b-1／M5b-2：agent 自己讀筆記回答；document／history 讓它看得到目前文件與追問上下文。 */
    runProjectAgent: (suspend (
        instruction: String,
        config: LocalAiConfig,
        document: String,
        /** true＝目前文件有帶入（可能是空的），agent 才可以對它提案修改。 */
        documentAttached: Boolean,
        history: String,
        onProgress: (String) -> Unit,
        onReasoningDelta: (String) -> Unit
    ) -> ProjectAgentResult)? = null,
    /** M5b-2：建立 agent 草擬的新文件（回傳錯誤訊息；null＝成功）。 */
    onCreateDoc: (suspend (title: String, markdown: String) -> String?)? = null,
    /** 目前 API 站的設定（本地 Basalt 或 NVIDIA，由編輯器層持有；模型選擇在頂欄，面板只管聊天）。 */
    apiConfig: LocalAiConfig? = null,
    /** 執行中狀態（sending／job／status）由編輯器層持有：抽屜關掉再開，停止鈕與串流狀態還在。 */
    runState: LocalAiRunState? = null,
    /** 主題重點色（#RRGGBB）：逐字稿的使用者氣泡與執行中指示跟著同一個變數走。 */
    accentHex: String? = null,
    scope: kotlinx.coroutines.CoroutineScope,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    // Android 13+ 的通知權限：AI 在背景執行時那則通知需要它。
    // 拒絕不影響前景執行，只是看不到進度／停止通知。
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    // 切站（apiConfig 換值）就換設定；模型清單由編輯器層拉（頂欄下拉用），面板不再自己拉。
    var config by remember(apiConfig) { mutableStateOf(apiConfig ?: LocalAiConfig.read(prefs)) }
    var input by remember { mutableStateOf("") }
    val fallbackRunState = remember { LocalAiRunState() }
    val run = runState ?: fallbackRunState
    var sending by run.sendingState
    var status by run.statusState
    var job by run.jobState
    var startedAt by run.startedAtState
    // 對話模式預設自動讀文件（AI 自己看內容回答／產生編輯），不想附可以關掉。
    var includeFullDoc by remember { mutableStateOf(true) }
    var fullDocChars by remember { mutableStateOf(0) }
    var fullDocExcerpt by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf("") }
    // 訊息動作（複製／重新生成／寫入／刪除）全部在 webui 的錨定小浮層，不再跳原生全螢幕對話框。
    // M6：對話清單與其上的三個動作（切換／改名／刪除）。
    var conversations by remember {
        mutableStateOf<List<com.vic.inkflow.data.FlowAiConversationEntity>>(emptyList())
    }
    var showConversations by remember { mutableStateOf(false) }
    var showContextPopover by remember { mutableStateOf(false) }
    // ⋯ 用錨定下拉選單（不再跳全螢幕對話框）：menuConversation 是展開中那一列；
    // confirmingDelete＝選單已進入「確認刪除」第二步；改名直接在列上原地編輯。
    var menuConversation by remember {
        mutableStateOf<com.vic.inkflow.data.FlowAiConversationEntity?>(null)
    }
    var confirmingDelete by remember { mutableStateOf(false) }
    var renamingId by remember { mutableStateOf<Long?>(null) }
    var renamingText by remember { mutableStateOf("") }
    /** 自動壓縮產生的前情提要（DB 保存，逐字稿頂端以合成訊息呈現）。 */
    var summaryText by remember { mutableStateOf<String?>(null) }
    var compactionJob by run.compactionJobState
    /** Project 上下文開關；關掉就完全不注入（chip 會顯示）。 */
    var includeProject by remember { mutableStateOf(true) }
    /**
     * M5b-1：開 = agent 自己 list/search/read 筆記再回答（多輪、步驟可見）；
     * 關 = 退回 M3 的單次注入（app 先搜一次塞進 system）。預設開 — 這就是「AI 自動看筆記」。
     */
    var useAgent by remember { mutableStateOf(true) }
    var chipProjectBlock by remember { mutableStateOf<ProjectBlock?>(null) }

    // 摘要與對話清單都跟著對話走：切換對話（conversationId 變）就重讀。
    LaunchedEffect(conversationId) {
        summaryText = runCatching { readSummary() }.getOrNull()?.takeIf { it.isNotBlank() }
        conversations = runCatching { readConversations() }.getOrDefault(emptyList())
    }

    LaunchedEffect(projectFolderId) {
        chipProjectBlock = if (projectFolderId != null) {
            runCatching { readProjectBlock("") }.getOrNull()
        } else {
            null
        }
    }

    // 面板重開時，把上次被中斷的串流標記收乾淨，避免一直顯示「…」。
    // 但協程若還在跑（runState 已提到編輯器層），不能把它裝成停止，
    // 否則停止鈕消失、背景卻還在寫，使用者會以為已經結束。
    LaunchedEffect(Unit) {
        if (sending) return@LaunchedEffect
        for (i in messages.indices) {
            if (messages[i].streaming) messages[i] = messages[i].copy(streaming = false)
        }
    }

    // 模型清單改由頂欄拉（編輯器層持有），這裡只在設定沒填好時給一句狀態，填好就收掉。
    LaunchedEffect(config.ready) {
        status = if (!config.ready) {
            "請先到「設定 → 本地模型」填位址與模型"
        } else if (status?.startsWith("請先到") == true) {
            null
        } else {
            status
        }
    }

    // 選取來源：webui 選取文字（手寫模式沒有可選文字，讀不到就當沒有）。
    LaunchedEffect(messages.size) {
        selection = runCatching { readSelection() }.getOrDefault("")
    }

    LaunchedEffect(includeFullDoc) {
        fullDocChars = if (includeFullDoc) {
            runCatching { readDoc().length }.getOrDefault(0)
        } else {
            0
        }
        fullDocExcerpt = fullDocChars > AUTO_DOC_MAX_CHARS
    }

    fun stop() {
        job?.cancel()
        job = null
        sending = false
    }

    fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("InkFlow AI", text))
    }

    fun persist(message: LocalChatMessage) {
        onPersist(message)
    }

    /**
     * 對話自動壓縮：把超過門檻的舊訊息濃縮成「前情提要」。
     *
     * - 失敗就整個放棄（不刪任何東西），下一輪回覆完再試；
     * - 使用者送出新訊息會取消進行中的壓縮（見 [send]）；
     * - DB 寫入（upsert 摘要＋刪除舊訊息列）交給 [saveSummary]，面板不碰 Room。
     */
    fun maybeCompact() {
        if (compactionJob?.isActive == true) return
        val plan = compactionPlan(messages) ?: return
        val removed = plan.toSummarize
        val prev = summaryText
        status = "整理對話中…"
        compactionJob = scope.launch {
            try {
                var full = ""
                LocalAiClient.chat(
                    config,
                    listOf(
                        LocalAiMessage("system", LOCAL_AI_COMPACT_SYSTEM_PROMPT),
                        LocalAiMessage("user", buildCompactPrompt(prev, removed))
                    ),
                    temperature = 0.2,
                    // 實測 Basalt：結構化條列（標題＋LaTeX）400 tokens 會被截斷，600 有餘裕。
                    maxTokens = 600
                ).collect { event ->
                    when (event) {
                        is LocalAiEvent.Done -> full = event.full
                        is LocalAiEvent.Failed -> throw IllegalStateException(event.message)
                        is LocalAiEvent.Delta, is LocalAiEvent.Reasoning -> Unit
                    }
                }
                val summary = full.trim()
                if (summary.isBlank()) return@launch
                val dbIds = removed.map { it.dbId }.filter { it > 0 }
                saveSummary(summary, dbIds.maxOrNull() ?: 0L, dbIds)
                summaryText = summary
                val ids = removed.map { it.id }.toSet()
                messages.removeAll { it.id in ids }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // 安靜失敗：壓縮是背景整理，不值得跳錯誤打斷寫作。
            } finally {
                if (status == "整理對話中…") status = null
            }
        }
    }

    /**
     * 串流一輪助理回覆；[instruction] 是使用者這一輪說的話。
     *
     * 單一模式（2026-12-15 合併）：永遠走對話組裝（system＋上下文＋歷史）；要改文件靠
     * 回覆裡的 SEARCH/REPLACE 區塊，Done 時同一套解析自動變成編輯提案，不再分對話/編輯兩條路。
     */
    fun runAssistant(instruction: String) {
        if (!config.ready) {
            status = "請先到「設定 → 本地模型」填位址與模型"
            return
        }
        val assistantIndex = messages.size
        val placeholder = LocalChatMessage(role = "assistant", streaming = true)
        messages.add(placeholder)
        // 用 id 找 placeholder，而不是靠位置：期間清單若被重排/重載，位置會錯、id 不會。
        fun placeholderIndex(): Int = messages.indexOfFirst { it.id == placeholder.id }
        sending = true
        status = null
        // 執行列的計時原點：面板關掉再開也從這個時間算起。
        startedAt = System.currentTimeMillis()
        // 背景執行：前景服務讓 process 在切 app／鎖螢幕時不被凍結或殺掉。
        // 通知「停止」也叫回這裡（run 仍由 UI 層持有，服務只是殼）。
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("ai_notif_asked", false)
        ) {
            prefs.edit().putBoolean("ai_notif_asked", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val runTitle = messages.lastOrNull { it.role == "user" && it.content.isNotBlank() }
            ?.content?.trim()?.replace('\n', ' ')?.take(28).orEmpty()
        AiRunBus.onStop = { stop() }
        AiRunService.start(context, runTitle, "正在思考…")
        prefs.edit().putString(AiRunBus.KEY_IN_FLIGHT, conversationId.toString()).apply()
        job = scope.launch {
            var lastUi = 0L
            val content = StringBuilder()
            val reasoning = StringBuilder()
            fun push(force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastUi < 70) return
                lastUi = now
                val idx = placeholderIndex()
                if (idx < 0) return
                messages[idx] = messages[idx].copy(
                    content = content.toString(),
                    reasoning = reasoning.toString()
                )
            }
            try {
                // M5b-1：agent 讀筆記。
                // 可用條件與下方 chip 顯示同一組：專案開著、有 ready 來源、runner 有接上。
                val agentRunner = runProjectAgent
                if (useAgent && includeProject && projectFolderId != null &&
                    agentRunner != null &&
                    ((chipProjectBlock?.sourceCount ?: 0) > 0 ||
                        (chipProjectBlock?.documentCount ?: 0) > 0)
                ) {
                    // M5b-2：agent 現在看得到「你正在寫的這份文件」與前幾輪對話。
                    // 文件跟 chip 的開關走；歷史每輪自己帶（agent 不保存狀態）。
                    // 空文件也要照樣 attached＝true，agent 才知道可以 propose_edit 整份寫入。
                    val rawDoc = if (includeFullDoc) runCatching { readDoc() }.getOrNull() else null
                    val docForAgent = rawDoc.orEmpty()
                    val docAttached = rawDoc != null
                    // 本輪問題已由 instruction 單獨送進 agent；歷史要排除它（與最後的 placeholder），
                    // 否則同一句使用者的話在 prompt 裡出現兩次。
                    val historyForAgent = runCatching {
                        val turnStart = placeholderIndex().takeIf { it >= 0 } ?: assistantIndex
                        val prior = messages.take(turnStart).let { list ->
                            if (list.lastOrNull()?.role == "user") list.dropLast(1) else list
                        }
                        val recent = agentHistoryText(prior)
                        val summary = summaryText?.takeIf { it.isNotBlank() }
                        if (summary == null) recent else "（較早對話的摘要）\n$summary\n$recent"
                    }.getOrDefault("")
                    val result = agentRunner(
                        instruction,
                        config,
                        docForAgent,
                        docAttached,
                        historyForAgent,
                        { label ->
                            // 進度不再寫狀態小字：每一步直接進逐字稿的步驟列，使用者看得到真實動作。
                            reasoning.appendLine(label)
                            push(force = true)
                            AiRunService.update(context, runTitle, aiPhaseText(label))
                        },
                        { delta ->
                            // 思考串流：邊到邊接，不加換行（模型自己會送分段）。
                            reasoning.append(delta)
                            push()
                        }
                    )
                    val doneIndex = placeholderIndex()
                    val hasProposals = result.edits.isNotEmpty() || result.newDoc != null
                    // 提案成功但回答 compose 失敗時，runProjectAgent 會回中性 markdown＋failure；
                    // 那是「部分成功」，別把已通過驗證的提案一起丟掉。
                    val answerUsable = result.markdown.isNotBlank() &&
                        (result.failure == null || hasProposals)
                    if (doneIndex >= 0) {
                        if (!answerUsable) {
                            val failure =
                                result.failure ?: "AI 沒有產生回答（模型沒有回傳可用內容）"
                            messages[doneIndex] = messages[doneIndex].copy(
                                streaming = false,
                                reasoning = reasoning.toString(),
                                error = failure,
                                agentTrace = result.traceJson
                            )
                            // 失敗也要落庫：重開 app 後錯誤訊息與「重試」按鈕還在，
                            // 不會只剩使用者那句話沒有下文。
                            persist(messages[doneIndex])
                            status = failure
                        } else {
                            // 模型偶爾自己附「參考來源」清單：先剪掉（提示詞也說不要寫），
                            // 再附上 app 整理的 1–5 條精簡來源（只列回答真的引用到的）。
                            val answerMd = stripSourceAppendix(
                                normalizeLatexDelimiters(result.markdown).trim()
                            )
                            val content = if (result.citations.isNotEmpty()) {
                                answerMd + "\n\n---\n來源：\n" +
                                    result.citations.joinToString("\n") { "- $it" }
                            } else {
                                answerMd
                            } + result.failure?.let { "\n\n（回答未完成：$it）" }.orEmpty()
                            val done = messages[doneIndex].copy(
                                content = content,
                                // M6b：過程明細本來就在 reasoning（可展開），這裡把 trace 數字
                                // 接在尾端，重進 app 也看得到；結構化 JSON 另存 agentTrace 欄。
                                reasoning = reasoning.toString() +
                                    agentTraceLine(result.traceJson)
                                        ?.let { "\n\n—\n$it" }
                                        .orEmpty(),
                                streaming = false,
                                error = null,
                                kind = "chat",
                                agentTrace = result.traceJson
                            )
                            messages[doneIndex] = done
                            persist(done)
                            status = null
                        }
                    }
                    // 提案另外掛一則訊息：回答保持乾淨，diff 卡／新文件卡各認自己的 kind。
                    if (result.edits.isNotEmpty()) {
                        val editMessage = LocalChatMessage(
                            role = "assistant",
                            content = "編輯提案：${result.edits.size} 處",
                            kind = "edit",
                            editsJson = FlowEditBlocks.encode(
                                result.edits.map { FlowEditBlock(it.search, it.replace) }
                            )
                        )
                        messages += editMessage
                        persist(editMessage)
                        status = "已建立編輯提案，請在下方逐段確認"
                    }
                    result.newDoc?.let { draft ->
                        val docMessage = LocalChatMessage(
                            role = "assistant",
                            content = "新文件提案：《${draft.title}》",
                            kind = "newdoc",
                            editsJson = com.google.gson.JsonObject().apply {
                                addProperty("title", draft.title)
                                addProperty("markdown", draft.markdown)
                            }.toString()
                        )
                        messages += docMessage
                        persist(docMessage)
                        status = "已提出新文件，請在下方確認後建立"
                    }
                    return@launch
                }

                val doc = runCatching { readDoc() }.getOrDefault("")
                val selected = runCatching { readSelection() }.getOrDefault("")
                // Project 上下文（概覽＋搜尋片段）：專案開著就注入。
                val projectBlock = if (includeProject && projectFolderId != null) {
                    runCatching { readProjectBlock(instruction) }.getOrNull()
                } else {
                    null
                }
                // 單一模式：永遠走對話組裝（system＋上下文＋歷史）。
                val history = buildList {
                        // 只能有一則 system，而且必須在最前面：qwen3.5 的 chat template
                        // 會直接拒收「第二則 system」（LM Studio 回 500）。
                        // 文件／選取內容併進同一則 system，不另開訊息。
                        val context = buildList {
                            if (selected.isNotBlank()) {
                                add("使用者選取的段落（優先處理）：\n$selected")
                            }
                            if (!summaryText.isNullOrBlank()) {
                                // 摘要併進同一則 system（qwen3.5/Basalt 的模板只吃一則 system）。
                                add("前情提要（較早對話的濃縮）：\n$summaryText")
                            }
                            if (!projectBlock?.text.isNullOrBlank()) {
                                add(projectBlock!!.text)
                            }
                            if (includeFullDoc) {
                                buildAutoDocContext(doc)?.let { add(it) }
                            }
                        }
                        val system = if (context.isEmpty()) {
                            LOCAL_AI_SYSTEM_PROMPT
                        } else {
                            LOCAL_AI_SYSTEM_PROMPT + "\n\n" + context.joinToString("\n\n")
                        }
                        add(LocalAiMessage("system", system))
                        // 以 placeholder 的位置為界取得本輪以前的訊息（含剛送出的使用者訊息，
                        // 這條非 agent 路是整份 history 一起送，沒有另傳 instruction）。
                        val historyEnd = placeholderIndex().takeIf { it >= 0 } ?: assistantIndex
                        val usable = messages.take(historyEnd).filter { m ->
                            m.error == null && m.content.isNotBlank() &&
                                (m.role == "user" || !m.streaming) &&
                                (m.kind == "chat" || m.kind == "edit")
                        }
                        for (m in recentChatHistory(usable)) {
                            add(LocalAiMessage(m.role, m.content))
                        }
                }

                LocalAiClient.chat(config, history).collect { event ->
                    when (event) {
                        is LocalAiEvent.Reasoning -> {
                            reasoning.append(event.text)
                            push()
                        }
                        is LocalAiEvent.Delta -> {
                            if (content.isEmpty()) {
                                AiRunService.update(context, runTitle, "正在寫回答…")
                            }
                            content.append(event.text)
                            push()
                        }
                        is LocalAiEvent.Done -> {
                            val idx = placeholderIndex()
                            if (idx < 0) return@collect
                            // 思考吃滿 max_tokens 時 content 會是空的；假裝成功會留下一則空白訊息。
                            if (event.full.isBlank()) {
                                messages[idx] = messages[idx].copy(
                                    streaming = false,
                                    error = "回覆是空的（思考或生成被長度上限截斷）。請重試；或在設定把思考強度調低。"
                                )
                                persist(messages[idx])
                                status = "回覆是空的，請重試"
                                return@collect
                            }
                            // 回覆裡有 SEARCH/REPLACE 區塊就直接變成可套用的編輯提案，同一條解析。
                            val blocks = FlowEditBlocks.parse(event.full)
                            when {
                                blocks.isNotEmpty() -> {
                                    val done = messages[idx].copy(
                                        content = event.full,
                                        reasoning = reasoning.toString(),
                                        streaming = false,
                                        error = null,
                                        kind = "edit",
                                        editsJson = FlowEditBlocks.encode(blocks)
                                    )
                                    messages[idx] = done
                                    persist(done)
                                    status = "已建立編輯提案，請在下方逐段確認"
                                }
                                else -> {
                                    // 引用來源只列「真的搜尋到」的塊（模型自己編的引用不算數）。
                                    val citations = projectBlock?.citations.orEmpty()
                                    val chatContent = if (citations.isNotEmpty() &&
                                        !event.full.contains("參考來源：")
                                    ) {
                                        event.full.trimEnd() + "\n\n---\n參考來源：\n" +
                                            citations.joinToString("\n") { "- $it" }
                                    } else {
                                        event.full
                                    }
                                    val done = messages[idx].copy(
                                        content = chatContent,
                                        reasoning = reasoning.toString(),
                                        streaming = false,
                                        error = null,
                                        kind = "chat"
                                    )
                                    messages[idx] = done
                                    persist(done)
                                }
                            }
                        }
                        is LocalAiEvent.Failed -> {
                            val idx = placeholderIndex()
                            if (idx < 0) return@collect
                            messages[idx] = messages[idx].copy(
                                streaming = false,
                                error = event.message
                            )
                            persist(messages[idx])
                            status = event.message
                        }
                    }
                }
                // 回覆完成後評估要不要壓縮。
                maybeCompact()
            } catch (t: CancellationException) {
                val idx = placeholderIndex()
                if (idx >= 0) {
                    messages[idx] = messages[idx].copy(
                        streaming = false,
                        // 停了卻沒有任何回答：留一句可重試的說明，不要一個空白氣泡。
                        error = if (content.isBlank()) "已停止" else messages[idx].error
                    )
                }
                throw t
            } catch (t: Throwable) {
                val idx = placeholderIndex()
                if (idx >= 0) {
                    messages[idx] = messages[idx].copy(
                        streaming = false,
                        error = t.message ?: "未知錯誤"
                    )
                    persist(messages[idx])
                }
                status = t.message
            } finally {
                sending = false
                AiRunService.stop(context)
                prefs.edit().remove(AiRunBus.KEY_IN_FLIGHT).apply()
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || sending) return
        showContextPopover = false
        // 使用者的訊息優先：壓縮做到一半就取消，下一輪回覆完會重新評估。
        compactionJob?.cancel()
        input = ""
        messages.add(LocalChatMessage(role = "user", content = text))
        persist(messages.last())
        runAssistant(text)
    }

    fun regenerate(chatId: String) {
        if (sending) return
        val idx = messages.indexOfFirst { it.chatId() == chatId }
        if (idx < 0) return
        var userIdx = idx - 1
        while (userIdx >= 0 && messages[userIdx].role != "user") userIdx--
        if (userIdx < 0) return
        val user = messages[userIdx]
        val removed = messages.subList(userIdx + 1, messages.size).toList()
        while (messages.size > userIdx + 1) messages.removeAt(messages.lastIndex)
        // 重試會把目標之後的整段（含較晚的使用者訊息）從畫面拿掉；DB 也要一起刪，
        // 否則重開會冒出沒有答案的孤兒使用者訊息。助理列另外走 deleteAssistantAfter，
        // 連還在落庫中的失敗訊息也一併清掉。
        val laterUsers = removed.filter { it.role == "user" && it.dbId > 0 }
        if (laterUsers.isNotEmpty()) onDeleteMessages(laterUsers)
        if (user.dbId > 0) onDeleteAssistantAfter(user.dbId)
        runAssistant(user.content)
    }

    /**
     * 刪除單則訊息。
     *
     * 使用者訊息會連同它後面到下一個使用者訊息之前的助理回覆一起刪，
     * 否則會留下沒有問題的孤兒回答；助理訊息只刪自己。
     */
    fun deleteMessage(chatId: String) {
        if (sending) return
        val idx = messages.indexOfFirst { it.chatId() == chatId }
        if (idx < 0) return
        val removed = if (messages[idx].role == "user") {
            var end = idx + 1
            while (end < messages.size && messages[end].role != "user") end++
            messages.subList(idx, end).toList()
        } else {
            listOf(messages[idx])
        }
        val ids = removed.map { it.id }.toSet()
        messages.removeAll { it.id in ids }
        onDeleteMessages(removed)
    }

    // 編輯提案：自動進「文件內 inline diff」預覽的觸發在編輯器層（FlowEditorScreen）——
    // 面板的 remember 會隨抽屜開關重置，放在這裡會「重開抽屜又被收走」。面板只負責
    // 逐字稿裡「預覽編輯」按鈕的手動重開（onAction "preview"）。

    /** 新對話：清畫面、換一段新的；舊對話留在清單裡（刪除是清單裡的明確動作）。 */
    fun clearConversation() {
        stop()
        compactionJob?.cancel()
        messages.clear()
        summaryText = null
        // 新對話仍預設帶入目前文件：關掉的話 agent 看不到文件、也無法對它提出修改。
        includeFullDoc = true
        selection = ""
        input = ""
        status = null
        showConversations = false
        showContextPopover = false
        menuConversation = null
        confirmingDelete = false
        renamingId = null
        onNewConversation()
    }

    val currentTitle = conversations.firstOrNull { it.id == conversationId }?.title
        ?: if (conversationId == 0L) "新的對話" else "對話中"
    val currentId = conversationId

    // 外層 Box 讓對話歷史側欄可以整片蓋住面板（含標頭與輸入列），不再只蓋逐字稿一小塊。
    Box(modifier = modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // 標頭：左側是對話名稱（點了展開歷史側欄），右側是「新對話」快捷。
        // 右上角留 44dp 給抽屜的來源切換鈕（FlowAiDrawer 浮在同一位置）。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 44.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showConversations = true }
                    .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = currentTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = "切換對話",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .clickable { clearConversation() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "新對話",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 執行列：只要這一輪還在跑就常駐在標頭下方（逐字稿捲到哪裡都看得到）。
        // 明確回答「AI 到底有沒有在動」：目前動作、步數、經過時間，停止鈕也在手邊。
        AnimatedVisibility(
            visible = sending,
            enter = fadeIn(tween(140)) + expandVertically(tween(160)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(140))
        ) {
            AiRunBar(
                isDarkTheme = isDarkTheme,
                startedAt = startedAt,
                reasoning = messages.lastOrNull()?.reasoning,
                onStop = { stop() }
            )
        }

        // 狀態／錯誤列：小卡片、最多兩行，不再是一條被裁掉的紅字。
        AnimatedVisibility(
            visible = status != null,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(120))
        ) {
            status?.let { text ->
                val calm = text.startsWith("連線中") || text.startsWith("伺服器沒有") ||
                    text.startsWith("讀筆記中")
                val isError = !calm
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) MaterialTheme.colorScheme.onErrorContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AiChatTranscript(
                messages = messages,
                summary = summaryText,
                isDarkTheme = isDarkTheme,
                accentHex = accentHex,
                onAction = { id, action ->
                    when (action) {
                        "regen" -> regenerate(id)
                        // 長按選單現在由 webui 直接在訊息旁畫錨定浮層（不再走原生全螢幕對話框）。
                        "menu" -> Unit
                        "delete" -> deleteMessage(id)
                        "append" -> {
                            val m = messages.firstOrNull { it.chatId() == id }
                            if (m != null && m.content.isNotBlank()) onAppend(m.content)
                        }
                        // 提案卡已改成文件內 inline diff：逐字稿的「預覽編輯」回到預覽模式。
                        // v44 共享專案對話：別份文件時期的提案不能在目前文件預覽／套用。
                        "preview" -> {
                            val m = messages.firstOrNull { it.chatId() == id }
                            if (m?.editsJson != null) {
                                val owner = m.ownerDocId ?: currentDocId
                                if (owner != currentDocId) {
                                    status = "這項提案屬於另一份文件，請回到原本的文件操作"
                                } else {
                                    onPreviewEdits(m.editsJson!!)
                                }
                            }
                        }
                    }
                },
                onCopy = { text -> copyToClipboard(text) },
                modifier = Modifier.fillMaxSize()
            )

            // 帶入內容浮層：貼在輸入區上方的小方框（不是全螢幕對話框），帶縮放淡入。
            androidx.compose.animation.AnimatedVisibility(
                visible = showContextPopover,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(120))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { showContextPopover = false }
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = showContextPopover,
                enter = fadeIn(tween(140)) + scaleIn(
                    tween(160),
                    initialScale = 0.94f,
                    transformOrigin = TransformOrigin(0f, 1f)
                ),
                exit = fadeOut(tween(110)) + scaleOut(
                    tween(120),
                    targetScale = 0.94f,
                    transformOrigin = TransformOrigin(0f, 1f)
                ),
                modifier = Modifier.align(Alignment.BottomStart)
            ) {
                    Column(
                        modifier = Modifier
                            .padding(8.dp)
                            .fillMaxWidth(0.78f)
                            .widthIn(max = 300.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.98f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                RoundedCornerShape(16.dp)
                            )
                            .clickable { }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "這輪給 AI 看什麼",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ContextSwitchRow(
                            title = "目前文件",
                            desc = if (includeFullDoc && fullDocExcerpt) {
                                "你正在寫的這份文件；太長只附前後段（共 ${fullDocChars} 字）。"
                            } else {
                                "你正在寫的這份文件內文（改稿、續寫時用）。"
                            },
                            checked = includeFullDoc,
                            onCheckedChange = { includeFullDoc = it }
                        )
                        if (projectFolderId != null &&
                            ((chipProjectBlock?.sourceCount ?: 0) > 0 ||
                                (chipProjectBlock?.documentCount ?: 0) > 0)
                        ) {
                            if ((chipProjectBlock?.sourceCount ?: 0) > 0) {
                                ContextSwitchRow(
                                    title = "專案講義",
                                    desc = "這個專案的上傳講義（${chipProjectBlock!!.sourceCount} 份）。",
                                    checked = includeProject,
                                    onCheckedChange = { includeProject = it }
                                )
                            }
                            if ((chipProjectBlock?.documentCount ?: 0) > 0) {
                                ContextSwitchRow(
                                    title = "專案筆記",
                                    desc = "同專案的其他 Flow 筆記（${chipProjectBlock!!.documentCount} 份，唯讀參考）。",
                                    checked = includeProject,
                                    onCheckedChange = { includeProject = it }
                                )
                            }
                            ContextSwitchRow(
                                title = "AI 自己搜尋",
                                desc = "開：AI 自己多步搜尋再回答；關：只用概覽一次注入。",
                                checked = useAgent,
                                enabled = includeProject,
                                onCheckedChange = { useAgent = it }
                            )
                            if (!includeProject && useAgent) {
                                Text(
                                    text = "專案資料關閉中，AI 自己搜尋不生效。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                        }
                        if (selection.isNotBlank()) {
                            GlassTextButton(
                                text = "清除引用選取（${selection.length} 字）",
                                onClick = { selection = "" },
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
            }
        }

        // ── 新文件提案卡（agent 草擬；按「建立」才真的寫進目前文件所在位置）──────────
        val newDocMessage = messages.lastOrNull { it.kind == "newdoc" && !it.applied }
        val newDocDraft = remember(newDocMessage?.id) { parseNewDocDraft(newDocMessage?.editsJson) }
        if (newDocMessage != null && newDocDraft != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "新文件：《${newDocDraft.title}》",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    GlassTextButton(
                        text = "不要",
                        onClick = { onMarkApplied(newDocMessage) },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(4.dp))
                    GlassTextButton(
                        text = "建立",
                        onClick = {
                            scope.launch {
                                val error = onCreateDoc?.invoke(newDocDraft.title, newDocDraft.markdown)
                                if (error == null) {
                                    onMarkApplied(newDocMessage)
                                    status = "已建立《${newDocDraft.title}》"
                                    android.widget.Toast.makeText(
                                        context,
                                        "已建立《${newDocDraft.title}》，可在書庫查看",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    status = "建立失敗：$error"
                                }
                            }
                        },
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = newDocPreview(newDocDraft.markdown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // ── 輸入區（現代版）─────────────────────────────────────────────
        // 一整塊輸入面：上方多行輸入（無框、無 M3 TextField 內距），下方動作列
        //（帶入內容｜送出／停止）。執行中是「整個盒子」透一圈會呼吸的光暈，
        // 不畫進度線、也不讓文字閃爍（動畫要連貫、不要看起來在抽動）。
        var composerFocused by remember { mutableStateOf(false) }
        val glowTransition = rememberInfiniteTransition(label = "composerGlow")
        val glow by glowTransition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.65f,
            animationSpec = infiniteRepeatable(
                tween(1500, easing = FastOutSlowInEasing),
                RepeatMode.Reverse
            ),
            label = "composerGlowAlpha"
        )
        val glowColor = MaterialTheme.colorScheme.primary
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        // 只在執行中發光；glow／sending 都在 draw 階段讀取，
                        // 動畫只會重畫，不會讓整個輸入區逐幀重組。
                        if (!sending) return@drawBehind
                        val radius = 24.dp.toPx()
                        for (i in 1..4) {
                            val spread = i * 1.7.dp.toPx()
                            drawRoundRect(
                                color = glowColor.copy(alpha = glow * 0.15f / i),
                                topLeft = Offset(-spread, -spread),
                                size = Size(size.width + spread * 2, size.height + spread * 2),
                                cornerRadius = CornerRadius(radius + spread),
                                style = Stroke(width = 1.7.dp.toPx())
                            )
                        }
                    }
                    .fauxGlassPanel(isDarkTheme, ShapeLg)
                    .border(
                        1.dp,
                        when {
                            sending -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                            composerFocused -> MaterialTheme.colorScheme.primary.copy(alpha = 0.40f)
                            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        },
                        ShapeLg
                    )
                    .padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 8.dp)
            ) {
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { composerFocused = it.isFocused }
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 6,
                    decorationBox = { inner ->
                        Box {
                            if (input.isEmpty()) {
                                // 閒置時提示輪播（每 6 秒一句）；執行中改顯示 agent 目前動作
                                // ＋脈動點：「AI 到底有沒有在跑」在這裡也看得到。
                                val projectHasMaterial = (chipProjectBlock?.sourceCount ?: 0) > 0 ||
                                    (chipProjectBlock?.documentCount ?: 0) > 0
                                val baseHint = if (useAgent && includeProject && projectFolderId != null &&
                                    projectHasMaterial
                                ) {
                                    "問筆記的問題（AI 會自己搜尋講義與專案筆記）…"
                                } else {
                                    "輸入訊息…"
                                }
                                val tips = remember(baseHint) {
                                    listOf(
                                        baseHint,
                                        "想改哪一段？直接說，我會提案修改",
                                        "長按訊息可預覽或重新開啟編輯"
                                    )
                                }
                                var tipIndex by remember { mutableStateOf(0) }
                                LaunchedEffect(sending, input.isBlank()) {
                                    if (sending || input.isNotBlank()) return@LaunchedEffect
                                    while (true) {
                                        delay(6_000)
                                        tipIndex = (tipIndex + 1) % tips.size
                                    }
                                }
                                val hint = if (sending) {
                                    aiPhaseText(messages.lastOrNull()?.reasoning)
                                } else {
                                    tips[tipIndex % tips.size]
                                }
                                Crossfade(
                                    targetState = hint,
                                    animationSpec = tween(240),
                                    label = "composerHint"
                                ) { text ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (sending) {
                                            AiWorkingDot()
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text(
                                            text = text,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                .copy(alpha = 0.7f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            inner()
                        }
                    }
                )

                Spacer(Modifier.height(6.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 「帶入內容」：開啟中的上下文數量做成小徽章，不再是浮在框外的標籤。
                    val activeContexts =
                        (if (includeFullDoc) 1 else 0) +
                            (if (includeProject &&
                                ((chipProjectBlock?.sourceCount ?: 0) > 0 ||
                                    (chipProjectBlock?.documentCount ?: 0) > 0)) 1 else 0) +
                            (if (selection.isNotBlank()) 1 else 0)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (showContextPopover) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                }
                            )
                            .clickable { showContextPopover = !showContextPopover }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            tint = if (showContextPopover) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "帶入內容",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (showContextPopover) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (activeContexts > 0) {
                            Spacer(Modifier.width(5.dp))
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = activeContexts.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }

                    Spacer(Modifier.weight(1f))

                    // 送出／停止：一顆圓鈕，狀態用顏色與圖示分辨，不用文字擠輸入列。
                    val canSend = input.isNotBlank() && config.ready
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    sending -> MaterialTheme.colorScheme.error
                                    canSend -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                }
                            )
                            .clickable(enabled = sending || canSend) {
                                if (sending) stop() else send()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Crossfade(targetState = sending, label = "sendStop") { isSending ->
                            Icon(
                                imageVector = if (isSending) Icons.Filled.Stop
                                else Icons.Filled.ArrowUpward,
                                contentDescription = if (isSending) "停止" else "送出",
                                tint = when {
                                    isSending -> MaterialTheme.colorScheme.onError
                                    canSend -> MaterialTheme.colorScheme.onPrimary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                },
                                modifier = Modifier.size(if (isSending) 18.dp else 20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // ── 對話歷史側欄：整片蓋住面板（含遮罩＋不透明底），滑入淡入；點遮罩、X 或選一則後收起。──
    androidx.compose.animation.AnimatedVisibility(
        visible = showConversations,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(140))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f))
                .clickable { showConversations = false }
        )
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = showConversations,
        enter = slideInHorizontally(tween(220), initialOffsetX = { -it }) + fadeIn(tween(160)),
        exit = slideOutHorizontally(tween(180), targetOffsetX = { -it }) + fadeOut(tween(120)),
        modifier = Modifier.align(Alignment.CenterStart)
    ) {
        // 沒有頂欄（標題／X／「新對話」都拿掉）：點外面遮罩即關閉，「新對話」固定在清單底部，
        // ⋯ 用錨定下拉選單——不再跳全螢幕對話框。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .clickable { }
                .padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                if (conversations.isEmpty()) {
                    Text(
                        text = "還沒有舊對話\n送出第一則訊息後，這裡會開始累積。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 16.dp)
                    )
                }
                conversations.forEach { conversation ->
                    val selected = conversation.id == currentId
                    if (renamingId == conversation.id) {
                        // 原地改名：列變成輸入框＋確定／取消，不跳全螢幕對話框。
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = renamingText,
                                onValueChange = { renamingText = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        val newName = renamingText.trim()
                                        val id = conversation.id
                                        renamingId = null
                                        if (newName.isNotEmpty()) {
                                            scope.launch {
                                                onRenameConversation(id, newName)
                                                conversations = runCatching {
                                                    readConversations()
                                                }.getOrDefault(emptyList())
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "確定改名",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .clickable { renamingId = null },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "取消改名",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else Color.Transparent
                                )
                                .clickable {
                                    showConversations = false
                                    menuConversation = null
                                    confirmingDelete = false
                                    renamingId = null
                                    if (conversation.id != currentId) {
                                        stop()
                                        compactionJob?.cancel()
                                        messages.clear()
                                        summaryText = null
                                        status = null
                                        onSwitchConversation(conversation.id)
                                    }
                                }
                                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = conversation.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 10.dp)
                            )
                            Box {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            confirmingDelete = false
                                            menuConversation = conversation
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.MoreVert,
                                        contentDescription = "對話選項",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                // 錨定在 ⋯ 上的小選單：改名／刪除兩步確認，全程不離開側欄。
                                SolidGlassMenu(
                                    expanded = menuConversation?.id == conversation.id,
                                    onDismissRequest = {
                                        menuConversation = null
                                        confirmingDelete = false
                                    },
                                    isDark = isDarkTheme
                                ) {
                                    if (!confirmingDelete) {
                                        GlassMenuItem(
                                            text = "改名",
                                            icon = Icons.Outlined.Edit,
                                            isDark = isDarkTheme
                                        ) {
                                            renamingId = conversation.id
                                            renamingText = conversation.title
                                            menuConversation = null
                                        }
                                        GlassMenuItem(
                                            text = "刪除這段對話…",
                                            icon = Icons.Outlined.DeleteOutline,
                                            isDark = isDarkTheme
                                        ) {
                                            confirmingDelete = true
                                        }
                                    } else {
                                        GlassMenuItem(
                                            text = "確認刪除（無法復原）",
                                            icon = Icons.Outlined.Delete,
                                            isDark = isDarkTheme
                                        ) {
                                            val id = conversation.id
                                            menuConversation = null
                                            confirmingDelete = false
                                            scope.launch {
                                                onDeleteConversation(id)
                                                conversations = runCatching {
                                                    readConversations()
                                                }.getOrDefault(emptyList())
                                            }
                                        }
                                        GlassMenuItem(text = "取消", isDark = isDarkTheme) {
                                            menuConversation = null
                                            confirmingDelete = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            // 「新對話」固定在清單底部：整寬膠囊，按了直接開新的一段（舊對話保留在清單）。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                    .clickable {
                        showConversations = false
                        renamingId = null
                        clearConversation()
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "新對話",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
    } // 外層 Box
}

/**
 * 剪掉模型自己附加的來源清單（多數模型會無視指示，仍寫「## 參考來源」＋一長串檔名）。
 * 只認整行就是標題/標籤的情況，內文裡順口提到的「來源：」不會被誤切。
 */
internal fun stripSourceAppendix(markdown: String): String {
    val trimmed = markdown.trimEnd()
    if (trimmed.isEmpty()) return trimmed
    val marker = Regex(
        "^\\s*(?:#{1,4}\\s*)?(?:\\*\\*)?(?:參考來源|資料來源|來源|Sources?)\\s*[:：]?\\s*(?:\\*\\*)?\\s*$",
        RegexOption.IGNORE_CASE
    )
    val lines = trimmed.lines()
    val idx = lines.indexOfFirst { marker.matches(it.trim()) }
    if (idx <= 0) return trimmed
    var cut = idx
    while (cut > 0 && lines[cut - 1].isBlank()) cut--
    if (cut > 0 && lines[cut - 1].trim().matches(Regex("(?:-{3,}|\\*{3,}|_{3,})"))) cut--
    while (cut > 0 && lines[cut - 1].isBlank()) cut--
    return lines.subList(0, cut).joinToString("\n").trimEnd()
}

/** 編輯模式的模型輸入：整份文件（不截斷）＋指令；格式提醒放最後（小模型最聽最後一句）。 */
internal fun buildEditPrompt(doc: String, instruction: String): String = buildString {
    appendLine("請修改下面這份文件。")
    appendLine()
    appendLine("===== 文件開始 =====")
    appendLine(doc)
    appendLine("===== 文件結束 =====")
    appendLine()
    appendLine("修改指令：")
    appendLine(instruction)
    append("只輸出取代區塊；SEARCH 必須逐字複製上面文件裡的原文。")
}

/**
 * 輸入區的小鈕（pill）：文字置中、圓角膠囊、狀態靠底色。
 *
 * 不用 GlassTextButton 的原因：它是要對話框用的、強制圓形裁切（CircleShape），
 * 套在輸入框旁邊的鈕上會變成「符號卡在圓裡」的怪樣子（2026-12-15 實測回報）。
 */
/**
 * 執行列：agent 多步執行時的唯一「現在怎麼了」指標。
 *
 * 為什麼需要它：工具步驟只會在有新步驟時才動，等模型回覆的幾十秒裡逐字稿完全靜止，
 * 使用者分不出「在跑」和「卡死」。這列常駐顯示目前動作＋步數＋經過時間，
 * 計時原點存在 [LocalAiRunState]，面板關掉再開也不會歸零。
 */
/**
 * 目前動作一句話：執行列與輸入列提示共用同一套判斷。
 * 最後一行就是 agent 現在做的事：▸ 執行中的工具、✓/✗ 剛拿到結果（模型正在想下一步）、
 * 其餘是模型思考文字。原生端的前綴契約見 RoomProjectCorpus.agentStepLabel。
 */
private fun aiPhaseText(reasoning: String?): String {
    val lastLine = reasoning?.lineSequence()?.lastOrNull { it.isNotBlank() }?.trim()
    return when {
        lastLine == null -> "正在思考…"
        lastLine.startsWith("▸") -> lastLine.removePrefix("▸").trim()
        lastLine.startsWith("✓") || lastLine.startsWith("✗") -> "思考下一步…"
        lastLine.startsWith("⚠") -> lastLine.removePrefix("⚠").trim()
        else -> "正在思考…"
    }
}

@Composable
private fun AiRunBar(
    isDarkTheme: Boolean,
    startedAt: Long,
    reasoning: String?,
    onStop: () -> Unit
) {
    var elapsedSec by remember(startedAt) {
        mutableStateOf(
            if (startedAt <= 0L) 0
            else ((System.currentTimeMillis() - startedAt) / 1000).toInt().coerceAtLeast(0)
        )
    }
    LaunchedEffect(startedAt) {
        if (startedAt <= 0L) return@LaunchedEffect
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000).toInt().coerceAtLeast(0)
            delay(500)
        }
    }

    // 最後一行就是 agent 現在做的事：▸ 執行中的工具、✓/✗ 剛拿到結果（模型正在想下一步）、
    // 其餘是模型思考文字。原生端的前綴契約見 RoomProjectCorpus.agentStepLabel。
    val phase = aiPhaseText(reasoning)
    val stepCount = reasoning?.lineSequence()?.count { it.startsWith("▸") } ?: 0
    val elapsed = if (elapsedSec >= 60) "${elapsedSec / 60}m ${elapsedSec % 60}s" else "${elapsedSec}s"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .fauxGlassPanel(isDarkTheme, ShapeMd)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AiWorkingDot()
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "AI 正在工作",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = phase,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (stepCount > 0) {
            Text(
                text = "$stepCount 步",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = elapsed,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
                .clickable(onClick = onStop),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "停止",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** 執行中的脈動點：alpha 呼吸，讓「還有在動」一眼可見。 */
@Composable
private fun AiWorkingDot() {
    val transition = rememberInfiniteTransition(label = "aiWorking")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "aiWorkingAlpha"
    )
    Box(
        modifier = Modifier
            .size(9.dp)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = alpha), CircleShape)
    )
}

@Composable
private fun ContextSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                }
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                }
            )
        }
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

/** 小圓點狀態指示（灰＝未知、綠＝可用、紅＝錯誤）。 */
@Composable
internal fun AiStatusDot(color: androidx.compose.ui.graphics.Color) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
    )
}
