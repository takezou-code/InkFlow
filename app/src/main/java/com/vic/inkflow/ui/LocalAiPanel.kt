package com.vic.inkflow.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vic.inkflow.ui.theme.ShapeLg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
    editMode: Boolean,
    readDoc: suspend () -> String,
    readSelection: suspend () -> String,
    onAppend: (String) -> Unit,
    onApplyEdits: (editsJson: String, label: String) -> Unit,
    onPersist: (LocalChatMessage) -> Unit,
    onMarkApplied: (LocalChatMessage) -> Unit,
    onDeleteAssistantAfter: (Long) -> Unit,
    onDeleteMessages: (List<LocalChatMessage>) -> Unit,
    onUndoApplied: (LocalChatMessage) -> Unit,
    readSummary: suspend () -> String?,
    saveSummary: suspend (summary: String, coveredUptoId: Long, removedDbIds: List<Long>) -> Unit,
    projectFolderId: String? = null,
    projectFolderName: String? = null,
    readProjectBlock: suspend (query: String) -> ProjectBlock = { ProjectBlock() },
    /** M5b-1：agent 自己讀筆記回答；null = 不提供（退回 M3 單次注入）。config 跟著面板目前的 API 站走。 */
    runProjectAgent: (suspend (instruction: String, config: LocalAiConfig, onProgress: (String) -> Unit) -> ProjectAgentResult)? = null,
    /** 目前 API 站的設定（本地 Basalt 或 NVIDIA）；null = 自己讀本地槽（舊呼叫端相容）。 */
    apiConfig: LocalAiConfig? = null,
    /** 模型選單選了模型要寫回哪個 pref key（跟著站走，兩站互不覆蓋）。 */
    apiModelKey: String = KEY_LOCAL_AI_MODEL,
    onClear: () -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    // 切站（apiConfig 換值）就換設定：模型選單會對新端點重拉（見下方 LaunchedEffect(config.baseUrl)）。
    var config by remember(apiConfig) { mutableStateOf(apiConfig ?: LocalAiConfig.read(prefs)) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelMenu by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    // 對話模式預設自動讀文件（AI 自己看內容回答／產生編輯），不想附可以關掉。
    var includeFullDoc by remember { mutableStateOf(true) }
    var fullDocChars by remember { mutableStateOf(0) }
    var fullDocExcerpt by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf("") }
    /** 長按訊息叫出的選單目標；null 代表不顯示。 */
    var menuMessage by remember { mutableStateOf<LocalChatMessage?>(null) }
    /** 自動壓縮產生的前情提要（DB 保存，逐字稿頂端以合成訊息呈現）。 */
    var summaryText by remember { mutableStateOf<String?>(null) }
    var compactionJob by remember { mutableStateOf<Job?>(null) }
    /** Project 上下文開關；關掉就完全不注入（chip 會顯示）。 */
    var includeProject by remember { mutableStateOf(true) }
    /**
     * M5b-1：開 = agent 自己 list/search/read 筆記再回答（多輪、步驟可見）；
     * 關 = 退回 M3 的單次注入（app 先搜一次塞進 system）。預設開 — 這就是「AI 自動看筆記」。
     */
    var useAgent by remember { mutableStateOf(true) }
    var chipProjectBlock by remember { mutableStateOf<ProjectBlock?>(null) }

    LaunchedEffect(Unit) {
        summaryText = runCatching { readSummary() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    LaunchedEffect(projectFolderId) {
        chipProjectBlock = if (projectFolderId != null) {
            runCatching { readProjectBlock("") }.getOrNull()
        } else {
            null
        }
    }

    // 面板重開時，把上次被中斷的串流標記收乾淨，避免一直顯示「…」。
    LaunchedEffect(Unit) {
        for (i in messages.indices) {
            if (messages[i].streaming) messages[i] = messages[i].copy(streaming = false)
        }
    }

    LaunchedEffect(config.baseUrl) {
        if (!config.ready) {
            status = "請先到「設定 → 本地模型」填位址與模型"
            return@LaunchedEffect
        }
        status = "連線中…"
        LocalAiClient.listModels(config).fold(
            onSuccess = { list ->
                models = list
                status = if (list.isEmpty()) "伺服器沒有可用模型" else null
            },
            onFailure = { status = it.message }
        )
    }

    // 選取只在編輯模式有意義；手寫模式沒有可選文字，不假裝有。
    LaunchedEffect(editMode, messages.size) {
        selection = if (editMode) runCatching { readSelection() }.getOrDefault("") else ""
    }

    LaunchedEffect(includeFullDoc) {
        fullDocChars = if (includeFullDoc) {
            runCatching { readDoc().length }.getOrDefault(0)
        } else {
            0
        }
        fullDocExcerpt = fullDocChars > AUTO_DOC_MAX_CHARS
    }

    fun chooseModel(model: String) {
        config = config.copy(model = model)
        prefs.edit().putString(apiModelKey, model).apply()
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

    /** 串流一輪助理回覆；[instruction] 是使用者這一輪說的話。 */
    fun runAssistant(instruction: String, asEdit: Boolean) {
        if (!config.ready) {
            status = "請先到「設定 → 本地模型」填位址與模型"
            return
        }
        val assistantIndex = messages.size
        messages.add(
            LocalChatMessage(
                role = "assistant",
                streaming = true,
                kind = if (asEdit) "edit" else "chat"
            )
        )
        sending = true
        status = null
        job = scope.launch {
            var lastUi = 0L
            val content = StringBuilder()
            val reasoning = StringBuilder()
            fun push(force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastUi < 70) return
                lastUi = now
                if (assistantIndex >= messages.size) return
                messages[assistantIndex] = messages[assistantIndex].copy(
                    content = content.toString(),
                    reasoning = reasoning.toString()
                )
            }
            try {
                // M5b-1：agent 讀筆記（僅對話模式；編輯模式維持 SEARCH/REPLACE 流程）。
                // 可用條件與下方 chip 顯示同一組：專案開著、有 ready 來源、runner 有接上。
                val agentRunner = runProjectAgent
                if (!asEdit && useAgent && includeProject && projectFolderId != null &&
                    agentRunner != null && (chipProjectBlock?.sourceCount ?: 0) > 0
                ) {
                    status = "讀筆記中…"
                    val result = agentRunner(instruction, config) { label ->
                        reasoning.appendLine(label)
                        status = "讀筆記中… $label"
                        push(force = true)
                    }
                    if (assistantIndex < messages.size) {
                        if (result.failure != null || result.markdown.isBlank()) {
                            val failure =
                                result.failure ?: "AI 沒有產生回答（模型沒有回傳可用內容）"
                            messages[assistantIndex] = messages[assistantIndex].copy(
                                streaming = false,
                                reasoning = reasoning.toString(),
                                error = failure
                            )
                            status = failure
                        } else {
                            val answerMd = normalizeLatexDelimiters(result.markdown).trim()
                            val content = if (result.citations.isNotEmpty() &&
                                !answerMd.contains("參考來源：")
                            ) {
                                answerMd + "\n\n---\n參考來源：\n" +
                                    result.citations.joinToString("\n") { "- $it" }
                            } else {
                                answerMd
                            }
                            val done = messages[assistantIndex].copy(
                                content = content,
                                reasoning = reasoning.toString(),
                                streaming = false,
                                error = null,
                                kind = "chat"
                            )
                            messages[assistantIndex] = done
                            persist(done)
                            status = null
                        }
                    }
                    return@launch
                }

                val doc = runCatching { readDoc() }.getOrDefault("")
                val selected = if (asEdit) "" else runCatching { readSelection() }.getOrDefault("")
                // Project 上下文（概覽＋搜尋片段）：只在對話模式注入；編輯模式維持全文流程。
                val projectBlock = if (!asEdit && includeProject && projectFolderId != null) {
                    runCatching { readProjectBlock(instruction) }.getOrNull()
                } else {
                    null
                }
                val history = if (asEdit) {
                    listOf(
                        LocalAiMessage("system", LOCAL_AI_EDIT_SYSTEM_PROMPT),
                        LocalAiMessage("user", buildEditPrompt(doc, instruction))
                    )
                } else {
                    buildList {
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
                        val usable = messages.take(assistantIndex).filter { m ->
                            m.error == null && m.content.isNotBlank() &&
                                (m.role == "user" || !m.streaming) &&
                                (m.kind == "chat" || m.kind == "edit")
                        }
                        for (m in recentChatHistory(usable)) {
                            add(LocalAiMessage(m.role, m.content))
                        }
                    }
                }

                LocalAiClient.chat(config, history).collect { event ->
                    when (event) {
                        is LocalAiEvent.Reasoning -> {
                            reasoning.append(event.text)
                            push()
                        }
                        is LocalAiEvent.Delta -> {
                            content.append(event.text)
                            push()
                        }
                        is LocalAiEvent.Done -> {
                            if (assistantIndex >= messages.size) return@collect
                            // 思考吃滿 max_tokens 時 content 會是空的；假裝成功會留下一則空白訊息。
                            if (event.full.isBlank()) {
                                messages[assistantIndex] = messages[assistantIndex].copy(
                                    streaming = false,
                                    error = "回覆是空的（思考或生成被長度上限截斷）。請重試；或在設定把思考強度調低。"
                                )
                                status = "回覆是空的，請重試"
                                return@collect
                            }
                            // 對話與編輯共用同一條解析：AI 在任何模式下回了
                            // SEARCH/REPLACE，就直接變成可套用的編輯提案。
                            val blocks = FlowEditBlocks.parse(event.full)
                            when {
                                blocks.isNotEmpty() -> {
                                    val done = messages[assistantIndex].copy(
                                        content = event.full,
                                        reasoning = reasoning.toString(),
                                        streaming = false,
                                        error = null,
                                        kind = "edit",
                                        editsJson = FlowEditBlocks.encode(blocks)
                                    )
                                    messages[assistantIndex] = done
                                    persist(done)
                                    if (!asEdit) status = "已建立編輯提案，請在下方逐段確認"
                                }
                                asEdit -> {
                                    messages[assistantIndex] = messages[assistantIndex].copy(
                                        content = event.full,
                                        reasoning = reasoning.toString(),
                                        streaming = false,
                                        error = "AI 沒有回傳可套用的編輯（格式不符）。請重試或換個說法。",
                                        kind = "edit"
                                    )
                                    status = "AI 沒有回傳可套用的編輯"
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
                                    val done = messages[assistantIndex].copy(
                                        content = chatContent,
                                        reasoning = reasoning.toString(),
                                        streaming = false,
                                        error = null,
                                        kind = "chat"
                                    )
                                    messages[assistantIndex] = done
                                    persist(done)
                                }
                            }
                        }
                        is LocalAiEvent.Failed -> {
                            if (assistantIndex >= messages.size) return@collect
                            messages[assistantIndex] = messages[assistantIndex].copy(
                                streaming = false,
                                error = event.message
                            )
                            status = event.message
                        }
                    }
                }
                // 對話回覆完成後評估要不要壓縮（編輯模式每次都帶全文，沒有歷史可壓）。
                if (!asEdit) maybeCompact()
            } catch (t: CancellationException) {
                if (assistantIndex < messages.size) {
                    messages[assistantIndex] = messages[assistantIndex].copy(streaming = false)
                }
                throw t
            } catch (t: Throwable) {
                if (assistantIndex < messages.size) {
                    messages[assistantIndex] = messages[assistantIndex].copy(
                        streaming = false,
                        error = t.message ?: "未知錯誤"
                    )
                }
                status = t.message
            } finally {
                sending = false
            }
        }
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || sending) return
        // 使用者的訊息優先：壓縮做到一半就取消，下一輪回覆完會重新評估。
        compactionJob?.cancel()
        input = ""
        messages.add(LocalChatMessage(role = "user", content = text))
        persist(messages.last())
        runAssistant(text, editMode)
    }

    fun regenerate(chatId: String) {
        if (sending) return
        val idx = messages.indexOfFirst { it.chatId() == chatId }
        if (idx < 0) return
        var userIdx = idx - 1
        while (userIdx >= 0 && messages[userIdx].role != "user") userIdx--
        if (userIdx < 0) return
        val user = messages[userIdx]
        val asEdit = messages.getOrNull(idx)?.kind == "edit"
        while (messages.size > userIdx + 1) messages.removeAt(messages.lastIndex)
        if (user.dbId > 0) onDeleteAssistantAfter(user.dbId)
        runAssistant(user.content, asEdit)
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

    val proposal = messages.lastOrNull { it.kind == "edit" && !it.editsJson.isNullOrBlank() }
    var proposalDoc by remember(proposal?.editsJson) { mutableStateOf<String?>(null) }
    var hiddenProposal by remember { mutableStateOf<String?>(null) }
    val proposalBlocks = remember(proposal?.editsJson) {
        proposal?.editsJson?.let { FlowEditBlocks.decode(it) } ?: emptyList()
    }
    val proposalVisible = editMode && proposal != null &&
        proposalBlocks.isNotEmpty() && hiddenProposal != proposal.editsJson

    LaunchedEffect(proposal?.editsJson, proposalVisible) {
        if (proposalVisible) {
            proposalDoc = runCatching { readDoc() }.getOrDefault("")
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                GlassTextButton(
                    text = config.model.ifBlank { "選擇模型" },
                    onClick = { modelMenu = true }
                )
                SolidGlassMenu(
                    expanded = modelMenu,
                    onDismissRequest = { modelMenu = false },
                    isDark = isDarkTheme
                ) {
                    if (models.isEmpty()) {
                        GlassMenuItem(
                            text = "沒有模型（按重新整理）",
                            isDark = isDarkTheme,
                            onClick = { modelMenu = false }
                        )
                    } else {
                        models.forEach { m ->
                            GlassMenuItem(
                                text = m,
                                isDark = isDarkTheme,
                                onClick = {
                                    chooseModel(m)
                                    modelMenu = false
                                }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = config.baseUrl,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            GlassTextButton(
                text = "重新整理",
                onClick = {
                    if (config.ready) {
                        scope.launch {
                            status = "連線中…"
                            LocalAiClient.listModels(config).fold(
                                onSuccess = { list ->
                                    models = list
                                    status = if (list.isEmpty()) "伺服器沒有可用模型" else null
                                },
                                onFailure = { status = it.message }
                            )
                        }
                    }
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            GlassTextButton(
                text = "新對話",
                onClick = {
                    stop()
                    compactionJob?.cancel()
                    messages.clear()
                    summaryText = null
                    includeFullDoc = false
                    selection = ""
                    input = ""
                    hiddenProposal = null
                    status = null
                    onClear()
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        status?.let { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = if (text.startsWith("連線中") || text.startsWith("伺服器沒有") ||
                    text.startsWith("讀筆記中")
                )
                    MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
            )
        }

        AiChatTranscript(
            messages = messages,
            summary = summaryText,
            isDarkTheme = isDarkTheme,
            onAction = { id, action ->
                when (action) {
                    "regen" -> regenerate(id)
                    "menu" -> { menuMessage = messages.firstOrNull { it.chatId() == id } }
                    "delete" -> deleteMessage(id)
                    "append" -> {
                        val m = messages.firstOrNull { it.chatId() == id }
                        if (m != null && m.content.isNotBlank()) onAppend(m.content)
                    }
                }
            },
            onCopy = { text -> copyToClipboard(text) },
            modifier = Modifier.weight(1f).fillMaxWidth()
        )

        if (proposalVisible) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .padding(horizontal = 8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (editMode) "AI 編輯提案" else "編輯提案",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    GlassTextButton(
                        text = "收起",
                        onClick = { hiddenProposal = proposal?.editsJson },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 4.dp)
                ) {
                    FlowEditProposal(
                        blocks = proposalBlocks,
                        docText = proposalDoc.orEmpty(),
                        isDarkTheme = isDarkTheme,
                        alreadyApplied = proposal?.applied == true,
                        onApply = { indices ->
                            val chosen = indices.mapNotNull { proposalBlocks.getOrNull(it) }
                            if (chosen.isNotEmpty()) {
                                onApplyEdits(FlowEditBlocks.encode(chosen), "local-edit")
                                proposal?.let { onMarkApplied(it) }
                            }
                        }
                    )
                }
            }
        }

        // Context chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassTextButton(
                text = when {
                    !includeFullDoc -> "附上文件"
                    fullDocExcerpt -> "已附文件（節錄 ${fullDocChars} 字）"
                    else -> "已附上文件（${fullDocChars} 字）"
                },
                onClick = { includeFullDoc = !includeFullDoc },
                color = if (includeFullDoc) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (editMode && selection.isNotBlank()) {
                Spacer(Modifier.width(4.dp))
                GlassTextButton(
                    text = "引用選取 ${selection.length} 字 ×",
                    onClick = { selection = "" },
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (projectFolderId != null && (chipProjectBlock?.sourceCount ?: 0) > 0) {
                Spacer(Modifier.width(4.dp))
                GlassTextButton(
                    text = if (includeProject) {
                        "專案：${projectFolderName ?: "資料夾"}（${chipProjectBlock!!.sourceCount} 份）"
                    } else {
                        "專案已關"
                    },
                    onClick = { includeProject = !includeProject },
                    color = if (includeProject) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!editMode && projectFolderId != null && runProjectAgent != null &&
                (chipProjectBlock?.sourceCount ?: 0) > 0
            ) {
                Spacer(Modifier.width(4.dp))
                GlassTextButton(
                    text = if (useAgent) "AI 自動讀筆記" else "自動讀筆記關",
                    onClick = { useAgent = !useAgent },
                    color = if (useAgent) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.weight(1f))
            if (includeFullDoc && fullDocExcerpt) {
                Text(
                    text = "文件很長，只附前後段",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = {
                    Text(
                        when {
                            editMode -> "告訴 AI 要怎麼改這份文件…"
                            useAgent && projectFolderId != null &&
                                (chipProjectBlock?.sourceCount ?: 0) > 0 ->
                                "問筆記的問題（AI 會自己搜尋講義）…"
                            else -> "問本地模型…"
                        }
                    )
                },
                maxLines = 4,
                colors = glassFieldColors(isDarkTheme),
                shape = ShapeLg,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            if (sending) {
                GlassTextButton(
                    text = "停止",
                    onClick = { stop() },
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                GlassTextButton(
                    text = "送出",
                    onClick = { send() },
                    enabled = input.isNotBlank() && config.ready,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }

    // 長按訊息的選單：刪除／撤回這次套用。內容由訊息型態決定，不做即時刪除按鈕牆。
    AnimatedDialog(visible = menuMessage != null) {
        menuMessage?.let { target ->
            GlassDialogCustom(
                onDismissRequest = { menuMessage = null },
                isDark = isDarkTheme,
                title = { Text(if (target.role == "user") "你的訊息" else "AI 訊息") },
                text = {
                    Column {
                        if (target.kind == "edit" && target.applied) {
                            GlassTextButton(
                                text = "撤回這次套用（退回文件修改）",
                                onClick = {
                                    onUndoApplied(target)
                                    menuMessage = null
                                },
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        GlassTextButton(
                            text = "刪除這則訊息",
                            onClick = {
                                deleteMessage(target.chatId())
                                menuMessage = null
                            },
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                },
                buttons = {
                    GlassTextButton(
                        text = "取消",
                        onClick = { menuMessage = null },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            )
        }
    }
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
