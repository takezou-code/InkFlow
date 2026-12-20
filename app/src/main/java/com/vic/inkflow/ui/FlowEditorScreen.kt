package com.vic.inkflow.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.Log
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.NavController
import com.vic.inkflow.agent.AgentGoal
import com.vic.inkflow.agent.AgentStep
import com.vic.inkflow.agent.AgentLoop
import com.vic.inkflow.agent.LlmRequest
import com.vic.inkflow.agent.NewFlowDoc
import com.vic.inkflow.agent.OpenDocument
import com.vic.inkflow.agent.ProposedEdit
import com.vic.inkflow.agent.flowDocReadTools
import com.vic.inkflow.agent.projectReadTools
import com.vic.inkflow.agent.projectWriteTools
import com.vic.inkflow.ai.AiRunBus
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.flowAiScopeKey
import com.vic.inkflow.data.resolveProjectRootFolderId
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.ui.theme.ShapeLg
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume


/**
 * Flow 文件編輯器（M2）：Compose 殼 ＋ 內嵌 WebView 載入 webui bundle。
 *
 * - 內容單一真相在 Room `flow_documents`（Markdown+LaTeX），落庫走 [FlowBridge]
 *   （JSON-RPC，低頻整體式；hot path 一律不過橋，D8）。
 * - bundle 打包在 APK assets `webui/index.html`（build.gradle.kts 的 syncWebUIAssets
 *   由 npm run build 產出；dist/ 不入版控）。
 * - **開文件即手寫**：URL 帶 `mode=write`，並把 Android 設定頁的筆寬／調色盤／橡皮／
 *   觸控筆模式換成 webui 參數（換算集中在 [FlowEditorParams]，與 Windows 殼同一條契約）。
 * - 返回／App 進背景前先 `inkFlushSave()`：webui 的存檔有 800ms debounce，
 *   Android 橋是同步的，flush 完再 pop 才不會吃掉最後一段字。
 * - 列印走 `PrintManager`（WebView 的 `window.print()` 在 Android 不存在）；
 *   匯出 `.md` 走原生分享（blob 下載在 WebView 不會動）。
 */
/**
 * 驗證 agent 提出的 SEARCH/REPLACE：使用者看到卡片前先擋掉一定套不上去的提案。
 * 空文件允許一處 `search=""` 代表整份寫入（與 webui applyEdits 同一契約）。
 */
/**
 * 模型有時在 propose_edit 失敗後仍然寫「請在下方確認這項修改」——使用者按不到任何東西。
 * 沒有真的提案時，把這句話改成如實的提醒。
 */
internal fun flagFalseProposalClaim(markdown: String, hasProposal: Boolean): String {
    if (hasProposal) return markdown
    val claims = listOf("請在下方確認", "請確認", "修改提案", "提案已建立", "已提出修改", "已提出")
    if (!claims.any { markdown.contains(it) }) return markdown
    return markdown.trimEnd() +
        "\n\n（注意：這輪的修改提案沒有成功建立，請看上方步驟列的錯誤訊息，再說一次你要改什麼。）"
}

internal fun validateSuggestedEdits(document: String, edits: List<ProposedEdit>): String? {
    val docEmpty = document.isBlank()
    val problems = edits.mapIndexedNotNull { index, edit ->
        if (edit.search.isEmpty()) {
            if (docEmpty) null
            else "第 ${index + 1} 處的 SEARCH 是空的，但文件不是空的；請從文件原文逐字複製 SEARCH"
        } else {
            when (FlowEditBlocks.resolveMatch(document, edit.search).kind) {
                FlowEditBlocks.MatchKind.MATCH -> null
                FlowEditBlocks.MatchKind.AMBIGUOUS ->
                    "第 ${index + 1} 處的 SEARCH 在文件裡出現多次，請加上前後文讓它唯一"
                FlowEditBlocks.MatchKind.MISSING ->
                    "第 ${index + 1} 處的 SEARCH 在目前文件裡找不到，請逐字複製（含標點與換行），可先用 read_current_document 讀原文"
            }
        }
    }
    val duplicate = edits.groupBy { it.search.trim() }
        .entries.firstOrNull { it.value.size > 1 }
    return when {
        problems.isNotEmpty() -> problems.joinToString("；")
        duplicate != null && duplicate.key.isEmpty() ->
            "空文件的整份新增只能放一處（search 留空）"
        duplicate != null ->
            "同一個 SEARCH 被提出兩次（${duplicate.key.take(40)}…）；請合併成一處"
        else -> null
    }
}

/**
 * 一輪 agent 內累積的編輯提案。
 *
 * [wholeDocProposed] 記住「空文件的整份新增」是否已經收過：實測模型（qwen4-35b-a3b）
 * 會把同一份草稿分 5 輪反覆呼叫 propose_edit（只微調引言那句），每輪單獨驗證都合法，
 * 舊版直接 `proposed += edits` 累積成 5 個 search="" 區塊；套用時 5 個都命中空文件
 * 判定，整份內容被插入 5 次。規則改成：整份新增只收第一份、之後的呼叫回報已提出；
 * 非空 SEARCH 若重複出現＝模型微調同一段，以最新內容取代而不是疊加。
 */
internal data class ProposedEditsState(
    val edits: List<ProposedEdit> = emptyList(),
    val wholeDocProposed: Boolean = false
)

internal data class ProposedEditsMerge(
    val state: ProposedEditsState,
    val error: String? = null
)

internal fun mergeProposedEdits(
    document: String,
    state: ProposedEditsState,
    incoming: List<ProposedEdit>
): ProposedEditsMerge {
    validateSuggestedEdits(document, incoming)?.let { return ProposedEditsMerge(state, it) }
    if (incoming.any { it.search.isEmpty() }) {
        return if (state.wholeDocProposed) {
            ProposedEditsMerge(
                state,
                "整份文件的提案本輪已提出過，不會重複建立；請直接輸出最終回答，不要再呼叫 propose_edit。"
            )
        } else {
            ProposedEditsMerge(ProposedEditsState(incoming.toList(), wholeDocProposed = true))
        }
    }
    val searches = incoming.map { it.search.trim() }.toSet()
    val kept = state.edits.filterNot { it.search.trim() in searches }
    return ProposedEditsMerge(state.copy(edits = kept + incoming))
}

@Composable
fun FlowEditorScreen(
    navController: NavController,
    db: AppDatabase,
    docId: String,
    isDarkTheme: Boolean = false,
    prefs: SharedPreferences,
    accentArgb: Int
) {
    val context = LocalContext.current
    val repos = remember(db) { InkFlowRepositories(db) }
    // M6／v44：目前這段對話（0＝尚未建立；「新對話」歸零，第一則訊息落庫時才建列）。
    // 對話列不因為開新對話而刪除——刪除是清單裡的明確動作。
    var aiConversationId by remember(docId) { mutableLongStateOf(0L) }
    var aiFallbackTitle by remember(docId) { mutableStateOf("") }
    var aiNeedsAutoName by remember(docId) { mutableStateOf(false) }
    // 畫面已載入的對話 id：persist 剛建立的對話不重載——重載會把進行中 run 的
    // placeholder 洗掉、index 對不上，整輪回覆被默默丟棄（2026-12-16 實測）。
    var loadedConversationId by remember(docId) { mutableLongStateOf(-1L) }
    // 訊息存檔序列化：問題與回答幾乎同時 persist 時，不能各建出一條對話列。
    val aiPersistMutex = remember(docId) { Mutex() }

    // 本文件所在資料夾（只是文件的擺放位置，例 A/B）；null = 沒有資料夾。
    var docFolderId by remember(docId) { mutableStateOf<String?>(null) }
    var docFolderName by remember(docId) { mutableStateOf<String?>(null) }
    // v44：AI「專案」＝往上走到的**最上層資料夾**（例 A）；A 底下所有子孫資料夾共用同一個專案。
    var projectFolderId by remember(docId) { mutableStateOf<String?>(null) }
    var projectFolderName by remember(docId) { mutableStateOf<String?>(null) }
    // 對話 scope：`folder:<專案根>` 或未分類文件的 `doc:<docId>`。
    var aiScopeKey by remember(docId) { mutableStateOf<String?>(null) }
    LaunchedEffect(docId) {
        val folderId = repos.flowDocuments.getById(docId)?.folderId
        docFolderId = folderId
        val allFolders = runCatching { repos.folders.getAllFolders().first() }.getOrDefault(emptyList())
        docFolderName = folderId?.let { fid -> allFolders.firstOrNull { it.id == fid }?.name }
        val rootId = resolveProjectRootFolderId(
            folderId,
            allFolders.associate { it.id to it.parentFolderId }
        )
        projectFolderId = rootId
        projectFolderName = rootId?.let { rid -> allFolders.firstOrNull { it.id == rid }?.name }
        // 開文件時回到這個專案（或未分類文件）最近使用的那段對話；沒有就 0，等第一則訊息再建列。
        val scopeKey = flowAiScopeKey(rootId, docId)
        aiScopeKey = scopeKey
        aiConversationId = runCatching {
            repos.flowAiConversations.latest(scopeKey)?.id
        }.getOrNull() ?: 0L
    }

    /**
     * M3：把 project 概覽＋來源清單＋本次搜尋片段組裝成注入文字。
     * query 空白 = 只回概覽/清單（給 chip 顯示用，不搜 chunk）。
     */
    suspend fun buildProjectBlock(query: String): ProjectBlock {
        val rootId = projectFolderId ?: return ProjectBlock()
        val projectName = projectFolderName ?: "專案"
        val ids = (repos.folders.getFolderAndDescendantIds(rootId) + rootId).distinct()
        val sources = repos.projectSources.listForFolders(ids)
            .filter { it.status == com.vic.inkflow.data.ProjectSourceEntity.STATUS_READY }
        // v44：同一個專案（最上層資料夾含所有子孫）裡的其他未刪除非空 Flow 筆記（唯讀參考）。
        val otherDocs = repos.flowDocuments.getAliveSync()
            .filter { it.folderId in ids && it.id != docId && it.markdown.isNotBlank() }
            .sortedByDescending { it.updatedAt }
        if (sources.isEmpty() && otherDocs.isEmpty()) return ProjectBlock()
        val titleBySource = sources.associate { it.id to it.title }
        val parts = ArrayList<String>()
        parts += "【專案資料：$projectName】引用講義內容時請標 [來源名 p.頁]，引用其他 Flow 筆記時標 《筆記名》（不加頁碼）；" +
            "查不到就明確說這個專案裡沒有，不要編造。"
        repos.projectOverviews.get(rootId)?.overviewMd?.takeIf { it.isNotBlank() }?.let {
            parts += "【概覽】\n${it.take(4_000)}"
        }
        val citations = ArrayList<String>()
        if (sources.isNotEmpty()) {
            val inventory = StringBuilder()
            for (s in sources) {
                val line = "- 《${s.title}》${s.pageCount} 頁" +
                    (s.summaryMd?.takeIf { it.isNotBlank() }?.let { "：${it.take(400)}" } ?: "")
                if (inventory.length + line.length > 3_000 && inventory.isNotEmpty()) break
                if (inventory.isNotEmpty()) inventory.append('\n')
                inventory.append(line)
            }
            if (inventory.isNotEmpty()) parts += "【來源清單】\n$inventory"
        }
        if (otherDocs.isNotEmpty()) {
            val notes = StringBuilder()
            for (d in otherDocs) {
                val line = "- 《${d.title}》（${d.markdown.length} 字）"
                if (notes.length + line.length > 2_000 && notes.isNotEmpty()) break
                if (notes.isNotEmpty()) notes.append('\n')
                notes.append(line)
            }
            parts += "【專案筆記】同專案的其他 Flow 筆記（唯讀參考；可用 flow_doc_list／flow_doc_search／flow_doc_read 查閱，" +
                "不能修改它們；要改目前文件用 propose_edit，要新建用 create_flow_doc）：\n$notes"
        }
        if (query.isNotBlank()) {
            if (sources.isNotEmpty()) {
                val chunks = repos.projectSources.chunksForFolders(ids)
                if (chunks.isNotEmpty()) {
                    val hits = ProjectSearch.search(
                        query,
                        chunks.map { (it.heading ?: "") + " " + it.text },
                        topK = 8
                    )
                    val section = StringBuilder()
                    for (hit in hits) {
                        val c = chunks[hit.chunkIndex]
                        val cite = "${titleBySource[c.sourceId] ?: "講義"} p.${c.pageStart}" +
                            if (c.pageEnd > c.pageStart) "-${c.pageEnd}" else ""
                        val line = "[$cite] ${c.text}"
                        if (section.length + line.length > 12_000 && section.isNotEmpty()) break
                        if (section.isNotEmpty()) section.append("\n\n")
                        section.append(line)
                        citations += cite
                    }
                    if (section.isNotEmpty()) parts += "【相關片段】\n$section"
                }
            }
            if (otherDocs.isNotEmpty()) {
                val flowCorpus = RoomFlowDocCorpus(repos, rootId, excludeDocId = docId)
                val noteHits = runCatching { flowCorpus.search(query, 3) }.getOrDefault(emptyList())
                if (noteHits.isNotEmpty()) {
                    val section = StringBuilder()
                    for (p in noteHits) {
                        val cite = p.citation()
                        val line = "[$cite] ${p.text}"
                        if (section.length + line.length > 6_000 && section.isNotEmpty()) break
                        if (section.isNotEmpty()) section.append("\n\n")
                        section.append(line)
                        citations += cite
                    }
                    if (section.isNotEmpty()) parts += "【相關筆記片段】\n$section"
                }
            }
        }
        return ProjectBlock(
            text = parts.joinToString("\n\n"),
            citations = citations.distinct(),
            sourceCount = sources.size,
            documentCount = otherDocs.size
        )
    }

    /**
     * M5b-1：agent 自己讀筆記回答（多輪 list/search/read → 引用回答）。
     *
     * 與 M3 的差別只在「搜尋由模型決定」：pageHint 先給概覽＋來源清單（模型知道有哪些講義，
     * 不必為清單多花一輪），實際片段仍由工具按需搜/讀；引用以 corpus 實際讀到的段落為準。
     */
    suspend fun runProjectAgent(
        instruction: String,
        config: LocalAiConfig,
        document: String,
        documentAttached: Boolean,
        history: String,
        onProgress: (String) -> Unit,
        onReasoningDelta: (String) -> Unit
    ): ProjectAgentResult {
        val fid = projectFolderId
            ?: resolveProjectRootFolderId(repos, docFolderId ?: repos.flowDocuments.getById(docId)?.folderId)
            ?: return ProjectAgentResult(failure = "這份文件尚未分類到專案，無法讀取專案內容（把文件移入專案後再試）")
        val corpus = RoomProjectCorpus(repos, fid)
        // v44：同一個專案（根 A 含子孫）內其他 Flow 筆記，唯讀工具。
        val flowDocs = RoomFlowDocCorpus(repos, fid, excludeDocId = docId)
        // provider 跟著面板目前的 API 站走（本地 Basalt 或 NVIDIA），不再寫死本地槽。
        val provider = OpenAiAgentProvider(config)
        val docTitle = runCatching { repos.flowDocuments.getById(docId)?.title }.getOrNull().orEmpty()
        // M5b-2：這一輪 agent 提出的東西（只記錄，等使用者確認才寫入）。
        // 累積規則見 [mergeProposedEdits]：重複的整份新增與重提的同一段都不會疊加。
        var proposed = ProposedEditsState()
        var newDoc: NewFlowDoc? = null
        // 文件分頁讀取：節錄之外的部分，agent 自己翻（M5b-4）。
        val openDoc = OpenDocument(docTitle, document.length) { offset, length ->
            if (offset >= document.length) {
                ""
            } else {
                document.substring(offset, (offset + length).coerceAtMost(document.length))
            }
        }
        // 空文件也要給寫入工具（整份寫入走 search=""），否則「write md …」只能回在聊天裡。
        val writeTools = if (documentAttached) {
            projectWriteTools(
                editSink = { edits ->
                    // 先對原文驗一次：等使用者看到卡片才發現「找不到原文」是最差的體驗。
                    // 再把合法的一批併進本輪累積提案（重複整份新增／重提同段不疊加）。
                    val merged = mergeProposedEdits(document, proposed, edits)
                    proposed = merged.state
                    merged.error
                },
                docSink = { draft ->
                    newDoc = draft
                    null
                },
                openDocument = openDoc
            )
        } else {
            emptyList()
        }
        val hint = runCatching { buildProjectBlock("").text }.getOrDefault("").take(4_000)
        val outcome = AgentLoop(
            provider = provider,
            tools = projectReadTools(corpus) + flowDocReadTools(flowDocs) + writeTools,
            // 額度要留給「提出修改／作答」：實測 8 次工具常被搜尋與翻閱吃光，
            // 提案被拒（例如 SEARCH 空）後就沒有重試機會，只能被迫整理現有資料。
            maxSteps = 10,
            maxToolCalls = 12,
            answerMode = true
        ).run(
            AgentGoal(
                instruction = instruction,
                pageHint = hint,
                documentUri = projectFolderName.orEmpty(),
                documentName = docTitle,
                // 使用者正在寫的文件與前幾輪對話：沒有它們，agent 只能泛泛回答。
                documentText = if (documentAttached) agentDocExcerpt(document) else "",
                documentAttached = documentAttached,
                history = history
            )
        ) { step ->
            when (step) {
                is AgentStep.ThoughtDelta -> onReasoningDelta(step.text)
                else -> agentStepLabel(step).takeIf { it.isNotBlank() }?.let(onProgress)
            }
        }
        // 每次 run 一行 trace：改提示詞或工具後，用 logcat 就能比較步數／token／耗時。
        outcome.trace?.let { t ->
            android.util.Log.i(
                "LocalAiAgent",
                "trace model=${config.model} steps=${t.steps} tools=${t.toolCalls} " +
                    "promptChars=${t.promptChars} answerChars=${t.answerChars} " +
                    "tokens=${t.promptTokens ?: "?"}/${t.completionTokens ?: "?"} " +
                    "ms=${t.durationMs} fail=${t.failure ?: "-"}"
            )
        }
        // M6b：同一份 trace 落進訊息列（logcat 會被系統沖掉，DB 不會）。
        val traceJson = outcome.trace?.let { buildAgentTraceJson(config.model, it) }
        val answer = outcome.answer
        val draft = newDoc
        // 只提出提案、回答沒寫成：仍然把提案交出去（那是使用者要的東西），
        // 用一句中性說明代替回答，不把整輪當失敗。
        if (answer == null && (proposed.edits.isNotEmpty() || draft != null)) {
            val failure = outcome.failure
            return ProjectAgentResult(
                markdown = buildString {
                    append("已提出")
                    if (proposed.edits.isNotEmpty()) append(" ${proposed.edits.size} 處修改")
                    if (proposed.edits.isNotEmpty() && draft != null) append("與")
                    if (draft != null) append("新文件《${draft.title}》")
                    append("，請在下方確認後套用。")
                },
                edits = proposed.edits,
                newDoc = draft,
                failure = failure?.let { userFacingAgentFailure(it) },
                traceJson = traceJson
            )
        }
        if (answer == null) {
            return ProjectAgentResult(
                failure = outcome.failure?.let { userFacingAgentFailure(it) }
                    ?: outcome.rawAnswer?.take(300)?.takeIf { it.isNotBlank() }
                    ?: "AI 沒有產生回答（模型沒有回傳可用內容）",
                traceJson = traceJson
            )
        }
        // 來源頁尾只保留回答實際引用的來源（依書名合併頁碼、最多 5 條），
        // 不再把整輪看過的段落全部列出來。
        val actualCitations = (
            corpus.citedSourceLines(answer.markdown, answer.citations) +
                flowDocs.citedDocLines(answer.markdown, answer.citations)
            ).distinct().take(5)
        return ProjectAgentResult(
            markdown = flagFalseProposalClaim(
                answer.markdown,
                proposed.edits.isNotEmpty() || newDoc != null
            ),
            citations = actualCitations,
            edits = proposed.edits,
            newDoc = draft,
            traceJson = traceJson
        )
    }
    // AI 寫入：先預覽再寫入；真正的存檔結果由 webui 的 `appendResult` 通知（見 FlowBridge）。
    var pendingAppend by remember { mutableStateOf<String?>(null) }
    // 預覽文字單獨留著：關閉對話框的淡出期間 pendingAppend 已變 null，內容才不會先閃空。
    var appendPreview by remember { mutableStateOf("") }
    var appendNotice by remember { mutableStateOf<AppendNotice?>(null) }
    var appendPendingId by remember { mutableStateOf<String?>(null) }
    val appendResult = remember { mutableStateOf<AppendResult?>(null) }

    // ── 編輯提案的「文件內 inline diff」預覽 ─────────────────────────────────
    // 提案出現時 LocalAiPanel 呼叫 [previewAiEdits]：webui 在 CodeMirror 上掛
    // 紅刪綠增的裝飾與逐段採用／捨棄按鈕；抽屜收起，這裡只留底部操作列。
    // 結束（aiPreviewDone）後由下面的 LaunchedEffect 收尾（要等 markAiApplied 宣告）。
    var aiReviewActive by remember { mutableStateOf(false) }
    var aiReviewPlanned by remember { mutableIntStateOf(0) }
    var aiPreviewJson by remember { mutableStateOf<String?>(null) }
    var aiPreviewDone by remember { mutableStateOf<Triple<Int, String, Int>?>(null) }
    var aiPreviewError by remember { mutableStateOf<String?>(null) }
    // 直接套用的結果回呼（requestId → callback）：bridge 的 applyResult 用它領回，
    // 讓呼叫端（web 提案卡）能在「真的套上」時才把訊息標成已套用。
    val pendingApplyResults = remember {
        java.util.concurrent.ConcurrentHashMap<String, (Int, String, String?) -> Unit>()
    }

    // ── 原生頂欄狀態：單一快照（由 webui 的 inkState / flowStats 通知驅動）──────
    // 一個 immutable state 一次更新：不會出現「模式換了、顏色還沒」的中間畫面，
    // 工具列只重組一次。型別在 FlowEditorTopBar.kt（頂欄自己消費）。
    var flowUiState by remember { mutableStateOf(FlowEditorUiState()) }

    val bridge = remember(repos, context) {
        FlowBridge(
            context = context,
            repository = repos.flowDocuments,
            strokes = repos.flowStrokes,
            deleteDocSession = { repos.flowAiConversations.deleteDocScope(it) },
            onAppendResult = { requestId, ok, message ->
                // 回呼在 WebView 的 JavaBridge 執行緒；Compose 狀態一律切回主執行緒再寫。
                Handler(Looper.getMainLooper()).post {
                    appendResult.value = AppendResult(requestId, ok, message)
                }
            },
            onFlowStats = { chars, warnings, save, error ->
                Handler(Looper.getMainLooper()).post {
                    flowUiState = flowUiState.copy(
                        chars = chars,
                        warnings = warnings,
                        saveState = save,
                        saveError = error
                    )
                }
            },
            onInkState = { write, tool, hand, color, undo, redo, width ->
                Handler(Looper.getMainLooper()).post {
                    flowUiState = flowUiState.copy(
                        write = write,
                        tool = tool,
                        hand = hand,
                        color = color,
                        canUndo = undo,
                        canRedo = redo,
                        penWidth = width
                    )
                }
            },
            onFlowReady = {
                Handler(Looper.getMainLooper()).post {
                    flowUiState = flowUiState.copy(ready = true)
                }
            },
            onApplyResult = { requestId, applied, failedJson, length, error ->
                Handler(Looper.getMainLooper()).post {
                    // 有掛回呼的直接套用（web 提案卡）：先回呼（卡片據此標記已套用），再發通知。
                    pendingApplyResults.remove(requestId)?.invoke(applied, failedJson, error)
                    appendNotice = when {
                        error != null -> AppendNotice(false, "套用失敗：$error", canUndo = false)
                        applied > 0 -> AppendNotice(
                            true,
                            "已套用 $applied 段編輯（全文 $length 字，可復原）",
                            canUndo = true
                        )
                        else -> AppendNotice(
                            false,
                            "沒有套用任何段落${failedHint(failedJson)}",
                            canUndo = false
                        )
                    }
                }
            },
            onAiPreviewDone = { applied, failedJson, length, error ->
                Handler(Looper.getMainLooper()).post {
                    aiReviewActive = false
                    if (error != null) {
                        aiPreviewError = error
                    } else {
                        aiPreviewDone = Triple(applied, failedJson, length)
                    }
                }
            }
        )
    }
    val scope = rememberCoroutineScope()

    var title by remember { mutableStateOf("Flow 文件") }
    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var renameInput by remember { mutableStateOf("") }
    var showDelete by remember { mutableStateOf(false) }
    var inputModeVersion by remember { mutableStateOf(0) }

    // 瀏覽器實例不是 Compose 狀態（factory 內寫 state 會造成 recomposition 抖動）
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    // 返回只處理一次、只 pop 一次：evaluateJavascript 的回呼與逾時後備可能都到。
    val exitGuard = remember { booleanArrayOf(false) }
    val poppedGuard = remember { booleanArrayOf(false) }

    fun popOnce() {
        if (poppedGuard[0]) return
        poppedGuard[0] = true
        navController.popBackStack()
    }

    fun flushSave() {
        webViewHolder[0]?.evaluateJavascript("window.inkFlushSave&&window.inkFlushSave()", null)
    }

    fun exitToLibrary() {
        if (exitGuard[0]) return
        exitGuard[0] = true
        val wv = webViewHolder[0]
        if (wv == null) {
            popOnce()
            return
        }
        wv.evaluateJavascript("window.inkFlushSave&&window.inkFlushSave()") { popOnce() }
        // WebView 若已被 destroy（回呼不來），不要讓使用者卡在編輯器。
        Handler(Looper.getMainLooper()).postDelayed({ popOnce() }, 800)
    }

    fun evalJs(code: String) {
        webViewHolder[0]?.evaluateJavascript(code, null)
    }

    fun jsFloat(value: Float): String = String.format(java.util.Locale.US, "%.2f", value)

    fun applyMode(write: Boolean) {
        flowUiState = flowUiState.copy(write = write)
        evalJs("window.inkSetMode&&window.inkSetMode($write)")
    }

    fun applyTool(tool: String) {
        flowUiState = flowUiState.copy(tool = tool)
        evalJs("window.inkSetTool&&window.inkSetTool(${JSONObject.quote(tool)})")
    }

    fun applyHand(hand: Boolean) {
        flowUiState = flowUiState.copy(hand = hand)
        evalJs("window.inkSetHand&&window.inkSetHand($hand)")
    }

    fun applyColor(color: String) {
        flowUiState = flowUiState.copy(color = color)
        evalJs("window.inkSetColor&&window.inkSetColor(${JSONObject.quote(color)})")
    }

    fun applyWidth(width: Float) {
        flowUiState = flowUiState.copy(penWidth = width)
        evalJs("window.inkSetWidth&&window.inkSetWidth(${jsFloat(width)})")
    }

    fun renameTo(next: String) {
        scope.launch {
            runCatching { repos.flowDocuments.rename(docId, next) }
                .onSuccess { renamed ->
                    title = renamed.title.ifBlank { "未命名" }
                    // webui 的 currentDoc 仍拿著舊 title；不同步的話「匯出 .md」會用舊檔名。
                    evalJs("window.inkSetTitle&&window.inkSetTitle(${JSONObject.quote(title)})")
                }
                .onFailure {
                    android.widget.Toast.makeText(
                        context, "重新命名失敗：${it.message}", android.widget.Toast.LENGTH_LONG
                    ).show()
                }
        }
    }

    fun cycleInputMode() {
        val current = prefs.getString("default_input_mode", InputMode.FREE.name)
            ?: InputMode.FREE.name
        val next = if (current == InputMode.STYLUS_ONLY.name) InputMode.FREE else InputMode.STYLUS_ONLY
        flushSave()
        prefs.edit().putString("default_input_mode", next.name).apply()
        inputModeVersion++
        android.widget.Toast.makeText(
            context,
            if (next == InputMode.STYLUS_ONLY) "輸入模式：僅觸控筆" else "輸入模式：手指也可以",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }

    LaunchedEffect(docId) {
        title = repos.flowDocuments.getById(docId)?.title ?: "Flow 文件"
    }

    // AI 寫入結果：webui 在 flush 完成（或失敗）後透過 appendResult 通知，這裡才說成功。
    LaunchedEffect(appendResult.value) {
        val result = appendResult.value ?: return@LaunchedEffect
        appendResult.value = null
        if (appendPendingId != result.requestId) return@LaunchedEffect
        appendPendingId = null
        appendNotice = if (result.ok) {
            AppendNotice(true, "已寫入並存檔（全文 ${result.message} 字）", canUndo = true)
        } else {
            AppendNotice(false, "寫入未存檔：${result.message}", canUndo = false)
        }
    }
    // 橋斷了（WebView 重建／render process gone）時不要永遠停在「寫入中」。
    LaunchedEffect(appendPendingId) {
        val id = appendPendingId ?: return@LaunchedEffect
        delay(10_000)
        if (appendPendingId == id) {
            appendPendingId = null
            appendNotice = AppendNotice(false, "存檔沒有回應，請確認文件內容", canUndo = false)
        }
    }

    BackHandler { exitToLibrary() }

    // App 進背景（Home／切 App）也 flush 一次：debounce 還沒到的字不能只靠 beforeunload。
    val activity = context as? androidx.activity.ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) flushSave()
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    // 只在 Flow 編輯器這頁調整鍵盤行為，不要改 Manifest 影響 PDF 畫布（曾被調整視窗
    // 大小後整个 compose canvas 位移）。離開時一定要還原原本的 softInputMode。
    val window = activity?.window
    DisposableEffect(window) {
        val previous = window?.attributes?.softInputMode
        window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose {
            if (previous != null) window.setSoftInputMode(previous)
        }
    }

    // 校正值是 dp；WebView 的 clientX/Y 是 CSS px，而 1dp = 1 CSS px——
    // 直接傳 dp，不要乘 density（乘了會放大 density 倍，實機回報「offset 太多」）。
    // 原生 InkCanvas 才需要 toPx()（它的座標是 view px）。
    // 必須在 remember 外讀：MaterialTheme.colorScheme 是 @Composable 存取。
    val cssTokens = com.vic.inkflow.ui.theme.InkTokens.cssTokensParam(MaterialTheme.colorScheme)
    val webSettings = remember(docId, isDarkTheme, accentArgb, inputModeVersion, cssTokens) {
        val touchCal = prefs.getBoolean("default_touch_cal_enabled", false)
        val inputMode = prefs.getString("default_input_mode", InputMode.FREE.name) ?: InputMode.FREE.name
        FlowEditorWebSettings(
            penWidthCssPx = FlowEditorParams.penWidthCssPx(prefs.getFloat("default_pen_width", 4f)),
            paletteHex = FlowEditorParams.paletteHex(prefs.getString("default_recent_colors", null)),
            accentHex = FlowEditorParams.argbToHex(accentArgb),
            fastEraser = prefs.getBoolean("default_quick_swipe_eraser_enabled", false),
            autoSwitchBack = prefs.getBoolean("default_auto_switch_to_pen_after_erase", false),
            // Android 沒有壓力感應錐度設定；0 = 關（webui 預設也是 0）。
            pressureTaper = 0,
            fingerOffsetX = if (touchCal) prefs.getFloat("default_touch_cal_dx_dp", 0f) else 0f,
            fingerOffsetY = if (touchCal) prefs.getFloat("default_touch_cal_dy_dp", 0f) else 0f,
            velocityWidth = FlowEditorParams.velocityWidth(
                prefs.getFloat("default_stroke_speed_sensitivity", 1f)
            ),
            stylusOnly = inputMode == InputMode.STYLUS_ONLY.name,
            // 原生主題 → 網頁 CSS 變數：兩邊不可能漂移（見 InkTokens）。
            tokens = cssTokens
        )
    }
    val url = remember(docId, isDarkTheme, webSettings) {
        FlowEditorParams.buildUrl(
            baseUrl = "file:///android_asset/webui/index.html",
            docId = docId,
            isDark = isDarkTheme,
            settings = webSettings
        )
    }

    fun printPage() {
        val wv = webViewHolder[0] ?: return
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val adapter = wv.createPrintDocumentAdapter("InkFlow-${title.ifBlank { "Flow" }}")
        printManager.print("InkFlow Flow", adapter, PrintAttributes.Builder().build())
    }

    fun exportMarkdown() {
        webViewHolder[0]?.evaluateJavascript("window.inkExportMarkdown&&window.inkExportMarkdown()", null)
    }

    // ── AI 面板（與 PDF 編輯器同一份 AiWebPanel）─────────────────────────────
    // Windows 版可以「AI 回覆寫入 Flow 文件」（FlowRpc.aiListDocs / aiAppendToDoc）；
    // Android 之前只有 PDF 能圈選匯入。這裡把回覆直接接進目前這份文件：
    // 圈選 → flowPicksToMarkdown → webui 的 inkAppendMarkdown（走既有存檔管線）。
    val enabledAi = remember(prefs) {
        parseEnabledProviders(prefs.getString(KEY_AI_ENABLED_PROVIDERS, null))
    }
    var aiProvider by remember {
        mutableStateOf(
            coerceEnabledProvider(
                runCatching {
                    AiProvider.valueOf(
                        prefs.getString(KEY_AI_PROVIDER, AiProvider.GEMINI.name)
                            ?: AiProvider.GEMINI.name
                    )
                }.getOrDefault(AiProvider.GEMINI),
                enabledAi
            )
        )
    }
    var showAi by remember { mutableStateOf(false) }
    // AI 執行中狀態（sending／job／停止）放在編輯器層：抽屜關掉時面板離開 composition，
    // 但協程還在跑，重開要能接回同一輪（否則停止鈕消失、背景繼續燒）。
    val aiRunState = remember(docId) { LocalAiRunState() }
    // 網頁 AI 的編輯指令：由抽屜按「送出」時組好，交給 AiWebPanel 自動注入並送出。
    var webEditRequest by remember { mutableStateOf<AiRequest?>(null) }

    // ── AI 來源與 API 站設定（2026-12-15 提升到編輯器層）─────────────────────
    // 頂欄的模型下拉與抽屜共用這份狀態：控制搬上頂欄後，抽屜裡就不再有標頭列。
    // 來源：0=本地(Basalt 槽) 1=網頁 2=NVIDIA。初值與舊版相同：本地有設定就先本地。
    var aiSource by remember(docId) {
        mutableIntStateOf(if (LocalAiConfig.read(prefs).ready) 0 else 1)
    }
    var apiConfig by remember(docId, aiSource) {
        mutableStateOf(
            if (aiSource == 2) nvidiaLocalAiConfig(prefs) else LocalAiConfig.read(prefs)
        )
    }
    var apiModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var apiModelsLoading by remember { mutableStateOf(false) }
    /** 模型清單拉不到的原因：在頂欄模型鈕原位顯示「模型無法使用」，不跳 Toast。 */
    var apiModelsError by remember { mutableStateOf<String?>(null) }

    fun loadApiModels() {
        if (apiModelsLoading) return
        val cfg = apiConfig
        if (!cfg.ready) return
        apiModelsLoading = true
        apiModelsError = null
        scope.launch {
            LocalAiClient.listModels(cfg).fold(
                onSuccess = { list ->
                    apiModels = list
                    apiModelsLoading = false
                    if (list.isEmpty()) apiModelsError = "伺服器沒有可用模型"
                },
                onFailure = { e ->
                    apiModelsLoading = false
                    apiModelsError = e.message?.take(60) ?: "連線失敗"
                }
            )
        }
    }

    // 切站就拉該站的模型清單（頂欄下拉用）。
    LaunchedEffect(aiSource) {
        if (aiSource != 1) loadApiModels()
    }

    // ── 自動選站：目前來源打得通就留著，打不通才換（Basalt 優先，再試 NVIDIA）──
    // 開文件後背景探測一次；結果只反映在頂欄（模型鈕／模型清單），不跳任何訊息。
    // 注意：key 只能是 docId。以前 key 用 aiAutoProbed 並在 effect 內設 true，
    // 會把自己取消重啟 → 探測永遠不執行（2026-12-18 實測）。
    LaunchedEffect(docId) {
        if (aiSource == 1) return@LaunchedEffect // 使用者選了網頁站：不搶
        val current = aiSource
        val basalt = LocalAiConfig.read(prefs)
        val nvidia = nvidiaLocalAiConfig(prefs)
        if (!basalt.ready && !nvidia.ready) return@LaunchedEffect
        val currentOk = when (current) {
            2 -> nvidia.ready && LocalAiClient.listModels(nvidia).isSuccess
            else -> basalt.ready && LocalAiClient.listModels(basalt).isSuccess
        }
        if (currentOk) {
            Log.i("FlowAi", "auto-pick: source=$current ok")
            return@LaunchedEffect
        }
        // 剛剛已驗證失敗的站不再重試一輪；換試另一個。
        val target = when (current) {
            0 -> if (nvidia.ready && LocalAiClient.listModels(nvidia).isSuccess) 2 else null
            2 -> if (basalt.ready && LocalAiClient.listModels(basalt).isSuccess) 0 else null
            else -> null
        }
        Log.i("FlowAi", "auto-pick: source=$current failed, target=$target")
        // 使用者在探測期間手動選了站就不搶。
        if (target != null && aiSource == current) {
            aiSource = target
        }
    }

    fun chooseApiModel(model: String) {
        apiConfig = apiConfig.copy(model = model)
        prefs.edit()
            .putString(if (aiSource == 2) KEY_NVIDIA_MODEL else KEY_LOCAL_AI_MODEL, model)
            .apply()
    }

    // 網頁圈選／提案狀態（操作鈕在頂欄，提案覆蓋卡仍畫在抽屜裡）。
    var aiPickMode by remember { mutableStateOf(false) }
    val aiPickEnterId = remember { mutableIntStateOf(0) }
    val aiPickCollectId = remember { mutableIntStateOf(0) }
    var collectAllId by remember { mutableIntStateOf(0) }
    var webProposal by remember { mutableStateOf<List<FlowEditBlock>>(emptyList()) }
    var webProposalId by remember { mutableStateOf(0L) }
    var webProposalDoc by remember { mutableStateOf("") }
    var showWebProposal by remember { mutableStateOf(false) }

    LaunchedEffect(aiSource) {
        aiPickMode = false
        showWebProposal = false
    }
    // 本地模型（OpenAI 相容 API）與網頁 AI 並存；有設定就預設用本地。
    // 對話留在 FlowEditorScreen 這一層：AI 面板關掉再開還在（並持久化在 Room）。
    val localAiMessages = remember { mutableStateListOf<LocalChatMessage>() }
    val aiCustomUrl = prefs.getString(aiCustomUrlKey(aiProvider), null)
    val aiHost = aiProvider.effectiveHost(aiCustomUrl)
    val aiInitialUrl = remember(docId, aiProvider, aiCustomUrl, showAi) {
        aiProvider.resolveRestoreUrl(
            prefs.getString(aiDocUrlKey(docId, aiProvider), null),
            aiCustomUrl
        )
    }

    // 圈選完成 → 先放進預覽，使用者確認後才寫入（取消完全不動文件）。
    fun appendPickedJson(json: String) {
        val markdown = flowPicksToMarkdown(json)
        if (markdown.isBlank()) {
            appendNotice = AppendNotice(false, "沒抓到內容，請重新圈選回覆", canUndo = false)
            return
        }
        pendingAppend = markdown
        appendPreview = markdown
    }

    fun confirmAppend(text: String) {
        pendingAppend = null
        val wv = webViewHolder[0]
        if (wv == null) {
            appendNotice = AppendNotice(false, "編輯器還沒準備好，請稍後再試", canUndo = false)
            return
        }
        val requestId = "append-${System.currentTimeMillis()}"
        appendPendingId = requestId
        // 回傳值只代表「有沒有排入存檔」；0 = 文件未載入或沒有實際變更。
        // 真正的成敗由 webui 的 appendResult 通知（appendPendingId 對應 requestId）。
        wv.evaluateJavascript(
            "window.inkAppendMarkdown&&window.inkAppendMarkdown(" +
                "${JSONObject.quote(text)}, ${JSONObject.quote(requestId)})"
        ) { result ->
            val accepted = result?.trim()?.toIntOrNull() ?: -1
            if (appendPendingId != requestId) return@evaluateJavascript
            when {
                accepted > 0 -> Unit // 已排入，等 appendResult 通知真正結果
                accepted == 0 -> {
                    appendPendingId = null
                    appendNotice = AppendNotice(false, "沒有可寫入的內容", canUndo = false)
                }
                else -> {
                    appendPendingId = null
                    appendNotice = AppendNotice(false, "編輯器尚未載入，請稍後再試", canUndo = false)
                }
            }
        }
    }

    fun cycleAiProvider() {
        val list = enabledAi.ifEmpty { listOf(AiProvider.GEMINI) }
        val next = list[(list.indexOf(aiProvider).coerceAtLeast(0) + 1) % list.size]
        if (next == aiProvider && list.size == 1) return
        aiProvider = next
        prefs.edit().putString(KEY_AI_PROVIDER, next.name).apply()
        android.widget.Toast.makeText(
            context, "AI 來源：${next.label}", android.widget.Toast.LENGTH_SHORT
        ).show()
    }

    // ── AI 抽屜與 webui 之間的通道 ────────────────────────────────────────
    // evaluateJavascript 回傳的是 JSON 字面值（"..." 或 null），不是純文字；
    // 這裡集中解碼，避免到處出現引號包住的文件。
    fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            org.json.JSONTokener(raw).nextValue() as? String ?: ""
        }.getOrDefault("")
    }

    fun readJsString(script: String, done: (String) -> Unit) {
        val wv = webViewHolder[0]
        if (wv == null) {
            done("")
            return
        }
        runCatching { wv.evaluateJavascript(script) { raw -> done(decodeJsString(raw)) } }
            .onFailure { done("") }
    }

    suspend fun readDocText(): String = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val finished = booleanArrayOf(false)
        fun finish(text: String) {
            if (!finished[0] && cont.isActive) {
                finished[0] = true
                cont.resume(text)
            }
        }
        Handler(Looper.getMainLooper()).post {
            readJsString("window.inkGetMarkdown&&window.inkGetMarkdown()") { text ->
                finish(text)
            }
        }
        // WebView 還沒掛好時 evaluateJavascript 的回呼不會來；不要讓 AI 送出卡死。
        Handler(Looper.getMainLooper()).postDelayed({ finish("") }, 3_000)
    }

    suspend fun readSelectionText(): String = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val finished = booleanArrayOf(false)
        fun finish(text: String) {
            if (!finished[0] && cont.isActive) {
                finished[0] = true
                cont.resume(text)
            }
        }
        Handler(Looper.getMainLooper()).post {
            readJsString("window.inkSelectedText&&window.inkSelectedText()") { text ->
                finish(text)
            }
        }
        Handler(Looper.getMainLooper()).postDelayed({ finish("") }, 1_500)
    }

    // 送網頁 AI：把格式說明＋整份文件＋指令包成一個 prompt，由 AiWebPanel 注入。
    // autoSend=true 直接送出；false 只貼上不送（頂欄「送文件」鈕用，照 PDF 整頁送 AI：
    // 在網站輸入框改好指令再自己送）。
    fun sendWebEdit(instruction: String, autoSend: Boolean = true) {
        scope.launch {
            val doc = readDocText()
            webEditRequest = AiRequest(
                id = System.nanoTime(),
                action = AiAction.SEND_PROMPT,
                prompt = buildWebEditPrompt(doc, instruction),
                autoSend = autoSend
            )
        }
    }

    /**
     * 套用編輯提案（webui `inkApplyEdits`）。
     *
     * [onResult] 在主執行緒回報 `(applied, failedJson, error)`：
     * - `error != null`：編輯器未載入／webui 尚未就緒（腳本根本沒跑），呼叫端不要當成套用成功。
     * - `applied == 0`：提案在目前文件找不到原文，呼叫端不該把卡片標成已套用。
     * 直接套用的結果走 bridge `applyResult`（[pendingApplyResults] 用 requestId 領回）。
     */
    fun applyAiEdits(
        editsJson: String,
        onResult: ((applied: Int, failedJson: String, error: String?) -> Unit)? = null
    ) {
        val wv = webViewHolder[0]
        if (wv == null) {
            appendNotice = AppendNotice(false, "編輯器尚未載入完成，請稍後再試", canUndo = false)
            onResult?.invoke(0, "[]", "editor_not_ready")
            return
        }
        val requestId = "edit-${System.currentTimeMillis()}"
        if (onResult != null) pendingApplyResults[requestId] = onResult
        val script = "window.inkApplyEdits&&window.inkApplyEdits(" +
            "${JSONObject.quote(editsJson)}, ${JSONObject.quote(requestId)})"
        wv.evaluateJavascript(script) { raw ->
            // 正常路徑：webui 同步回傳套用段數（JSON 數字），詳細結果另走 applyResult 通知。
            // 回傳不是數字＝`window.inkApplyEdits` 還沒定義（undefined → "null"）：
            // notifyNative 根本沒發，bridge 的 applyResult 不會來——在這裡把回呼收掉，
            // 別讓卡片永遠等，也不要靜默（使用者按了按鈕卻什麼都沒發生）。
            if (raw?.trim()?.toIntOrNull() == null) {
                Handler(Looper.getMainLooper()).post {
                    pendingApplyResults.remove(requestId)?.invoke(0, "[]", "editor_not_ready")
                    appendNotice = AppendNotice(false, "編輯器尚未載入完成，請稍後再試", canUndo = false)
                }
            }
        }
    }

    /**
     * 編輯提案改走「文件內 inline diff」預覽：webui 在 CodeMirror 掛紅刪綠增裝飾與
     * 逐段按鈕，回傳可套用段數；>0 才收抽屜、開底部審閱列，0 段就地說明原因。
     */
    fun previewAiEdits(editsJson: String) {
        val wv = webViewHolder[0]
        if (wv == null) {
            appendNotice = AppendNotice(false, "編輯器尚未載入完成，請稍後再試", canUndo = false)
            return
        }
        val script = "window.inkPreviewEdits&&window.inkPreviewEdits(" +
            JSONObject.quote(editsJson) + ")"
        wv.evaluateJavascript(script) { raw ->
            val result = decodeJsString(raw)
            if (result.isEmpty()) {
                // webui 還沒就緒（函式未定義 → undefined → null）：這不是「找不到段落」，
                // 舊版會在這裡誤報「提案無法套用」。
                appendNotice = AppendNotice(false, "編輯器尚未載入完成，請稍後再試", canUndo = false)
                return@evaluateJavascript
            }
            val planned = runCatching {
                JSONObject(result).optInt("planned", 0)
            }.getOrDefault(0)
            if (planned > 0) {
                // diff 畫在 CodeMirror（編輯模式）上；平板預設是手寫模式，編輯器整個
                // 隱藏，不切換就會「AI 改了東西但什麼都看不到」（實機回報）。
                applyMode(false)
                aiPreviewJson = editsJson
                aiReviewPlanned = planned
                aiReviewActive = true
                showAi = false
            } else {
                appendNotice = AppendNotice(
                    false,
                    "提案無法套用：在目前文件裡找不到要改的段落（文件可能已經改過）",
                    canUndo = false
                )
            }
        }
    }

    // AI 對話持久化：面板只管對話狀態，Room 只在這裡碰。

    /**
     * M6：AI 自動命名——對話的第一則回覆落庫後，發一個極小的命名請求。
     *
     * 不走 agent（多輪、讀筆記，對取標題是浪費）；失敗靜默保留暫名；
     * 只覆寫「還是暫名」的對話（renameIfUntouched 的 CAS），使用者手動改名永遠贏。
     */
    fun autoNameConversation(conversationId: Long, question: String, reply: String) {
        scope.launch {
            if (question.isBlank()) return@launch
            val fallback = aiFallbackTitle
            if (fallback.isBlank()) return@launch
            val config = apiConfig
            if (!config.ready) return@launch
            runCatching {
                val response = OpenAiAgentProvider(config).complete(
                    LlmRequest(
                        systemPrompt = "你為對話取標題。根據使用者問題的主題，輸出一個不超過 12 個字的短標題。" +
                            "直接輸出標題本身：不要引號、不要句號、不要「關於」「問題」之類的前綴。",
                        userPrompt = "使用者：" + question.take(600) +
                            "\n\nAI：" + reply.take(600),
                        maxTokens = 32,
                        temperature = 0.3
                    )
                )
                if (response.error != null) return@runCatching
                val title = response.text.lineSequence().firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?.trim('"', '\u201c', '\u201d', '「', '」', '。', '.', '，')
                    ?.take(16)
                    .orEmpty()
                if (title.isNotEmpty()) {
                    repos.flowAiConversations.renameIfUntouched(conversationId, fallback, title)
                }
            }
        }
    }

    fun persistAiMessage(message: LocalChatMessage) {
        scope.launch {
            aiPersistMutex.withLock {
                var savedId = 0L
                runCatching {
                    // M6：還沒有對話列（新對話後的第一則訊息）就先建，暫名＝第一則訊息開頭。
                    if (aiConversationId == 0L) {
                        val fallback = conversationTitleFallback(message.content)
                        val scopeKey = aiScopeKey ?: run {
                            val folderId = runCatching { repos.flowDocuments.getById(docId)?.folderId }
                                .getOrNull()
                            val rootId = runCatching { resolveProjectRootFolderId(repos, folderId) }
                                .getOrNull()
                            flowAiScopeKey(rootId, docId).also { aiScopeKey = it }
                        }
                        val newId = repos.flowAiConversations.create(scopeKey, docId, fallback)
                        // 先記已載入，再換 aiConversationId：LaunchedEffect 看到相等會跳過重載，
                        // 畫面上進行中的訊息（尤其併行跑著的 agent placeholder）才不會被洗掉。
                        loadedConversationId = newId
                        aiConversationId = newId
                        aiFallbackTitle = fallback
                        // 只有跟著使用者開新話題建立的第一輪才值得 AI 命名。
                        aiNeedsAutoName = message.role == "user"
                    }
                    savedId = repos.flowAiMessages.add(message.toEntity(docId, aiConversationId))
                }.onSuccess { id ->
                    if (aiConversationId > 0L) {
                        repos.flowAiConversations.touch(aiConversationId)
                        // 失敗的錯誤訊息（沒有正文）不值得拿來命名，留給下一次成功回覆。
                        if (message.role == "assistant" && aiNeedsAutoName &&
                            message.error == null && message.content.isNotBlank()
                        ) {
                            aiNeedsAutoName = false
                            val question = localAiMessages.lastOrNull { it.role == "user" }?.content.orEmpty()
                            autoNameConversation(aiConversationId, question, message.content)
                        }
                    }
                    val index = localAiMessages.indexOfFirst { it.id == message.id }
                    if (index >= 0 && localAiMessages[index].dbId == 0L) {
                        localAiMessages[index] = localAiMessages[index].copy(dbId = savedId)
                    }
                }.onFailure { error ->
                    // 以前 runCatching 全吞：存失敗（=回覆遺失）畫面和 log 都無聲。
                    Log.w("FlowAi", "persistAiMessage failed role=${message.role} kind=${message.kind}", error)
                }
            }
        }
    }

    fun markAiApplied(message: LocalChatMessage, applied: Boolean = true) {
        val index = localAiMessages.indexOfFirst { it.id == message.id }
        if (index < 0) return
        val current = localAiMessages[index]
        if (current.applied == applied) return
        localAiMessages[index] = current.copy(applied = applied)
        if (current.dbId > 0) {
            scope.launch {
                runCatching { repos.flowAiMessages.setApplied(current.dbId, applied) }
            }
        }
    }

    // 網頁提案覆蓋卡的文件快照（提案產生時讀一次，套用比對用）。
    LaunchedEffect(showWebProposal) {
        if (showWebProposal) {
            webProposalDoc = runCatching { readDocText() }.getOrDefault("")
        }
    }

    /** 網頁回覆抓回來：有區塊就建訊息掛提案卡，沒區塊就提示（不靜默）。 */
    fun onWebCollected(blocks: List<FlowEditBlock>, rawText: String) {
        if (blocks.isEmpty()) {
            android.widget.Toast.makeText(
                context,
                "沒有解析到可套用的編輯；請確認 AI 回了 SEARCH/REPLACE 區塊。",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        val message = LocalChatMessage(
            role = "assistant",
            content = rawText,
            kind = "edit",
            editsJson = FlowEditBlocks.encode(blocks)
        )
        localAiMessages.add(message)
        persistAiMessage(message)
        webProposalId = message.id
        webProposal = blocks
        showWebProposal = true
    }

    fun onWebProposalApply(indices: List<Int>) {
        val chosen = indices.mapNotNull { webProposal.getOrNull(it) }
        if (chosen.isEmpty()) return
        val messageId = webProposalId
        // 等真的套上才標記已套用：0 段（找不到原文）或失敗時卡片保持可再試，
        // 舊版樂觀標記會讓「其實沒套上」的提案看起來像完成了。
        applyAiEdits(FlowEditBlocks.encode(chosen)) { applied, _, error ->
            if (error == null && applied > 0) {
                localAiMessages.firstOrNull { it.id == messageId }?.let { markAiApplied(it) }
            }
        }
    }

    /**
     * 長按選單的「撤回這次套用」。
     *
     * webui 只有在「AI 套用仍是最後一次文件變更」時才會真的 undo；
     * 使用者後來又打過字就回傳 false，這裡據實提示，不假裝已撤回。
     */
    fun undoAiEdit(message: LocalChatMessage) {
        val wv = webViewHolder[0]
        if (wv == null) {
            appendNotice = AppendNotice(false, "編輯器尚未載入，無法撤回", canUndo = false)
            return
        }
        wv.evaluateJavascript("window.inkUndoAiEdit&&window.inkUndoAiEdit()") { raw ->
            if (raw?.trim()?.equals("true", ignoreCase = true) == true) {
                markAiApplied(message, false)
                appendNotice = AppendNotice(true, "已撤回這次套用", canUndo = false)
            } else {
                appendNotice = AppendNotice(
                    false,
                    "無法撤回：套用後文件已有其他變更",
                    canUndo = false
                )
            }
        }
    }

    // M6：逐字稿跟著 aiConversationId 走——初始載入與切換對話共用同一條路。
    // 但「剛建立的對話」不走這條（loadedConversationId 已先記好）：畫面上的訊息就是最新，
    // 重載會清掉進行中 run 的 placeholder，導致回覆被 index 守衛整段丟棄。
    LaunchedEffect(aiConversationId) {
        if (aiConversationId == loadedConversationId) return@LaunchedEffect
        loadedConversationId = aiConversationId
        localAiMessages.clear()
        if (aiConversationId > 0L) {
            val stored = runCatching {
                repos.flowAiMessages.list(aiConversationId)
            }.getOrDefault(emptyList())
            stored.forEach { entity ->
                val msg = entity.toChatMessage()
                if (entity.kind == "edit" && entity.docId != docId) {
                    // 共享專案對話：別份文件時期產生的編輯提案不能在目前文件預覽／套用。
                    // 只在畫面上加提示（不寫回 DB），editsJson 仍保留給手動預覽按鈕被擋時辨識。
                    val sourceTitle = runCatching { repos.flowDocuments.getById(entity.docId)?.title }
                        .getOrNull()
                    val label = if (!sourceTitle.isNullOrBlank()) "《$sourceTitle》" else "另一份文件"
                    localAiMessages.add(
                        msg.copy(
                            content = msg.content +
                                "\n\n（這是${label}時期的提案，不能在目前文件預覽／套用）"
                        )
                    )
                } else {
                    localAiMessages.add(msg)
                }
            }
        }
        // 上次 process 在 AI 執行中被系統殺掉：標記還在就補一則可重試的說明，不留孤兒。
        // 標記由面板在 run 開始時寫、結束時清；別段對話的標記先留著，等它被開啟。
        val inFlight = prefs.getString(AiRunBus.KEY_IN_FLIGHT, null)
        if (inFlight != null && !AiRunBus.active && aiConversationId > 0L) {
            val markerConversation = inFlight.toLongOrNull() ?: 0L
            if (markerConversation == aiConversationId) {
                prefs.edit().remove(AiRunBus.KEY_IN_FLIGHT).apply()
                if (localAiMessages.lastOrNull()?.role == "user") {
                    localAiMessages.add(
                        LocalChatMessage(
                            role = "assistant",
                            error = "已中斷（背景被系統停止），可以重試。"
                        )
                    )
                }
            }
        }
    }
    // 開文件時回到最近使用的那段對話已併入上面的 LaunchedEffect(docId)（v44 專案 scope）。

    val palette = remember(webSettings.paletteHex, isDarkTheme) {
        webSettings.paletteHex.ifEmpty {
            if (isDarkTheme) {
                listOf("#f0f6fc", "#ff7b72", "#79c0ff", "#e3b341")
            } else {
                listOf("#1f2328", "#cf222e", "#0969da", "#9a6700")
            }
        }
    }

    // 整屏（含頂欄）等 webui 全部 ready 才淡入：開文件只看得到一次進場。
    // 背景放在不被 alpha 影響的外層，淡入過程才不會透出視窗的灰色底。
    // 2 秒保險：webui 載入失敗（flowReady 永遠不來）也要看得到畫面。
    var revealFallback by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(2_000)
        revealFallback = true
    }
    val screenAlpha by animateFloatAsState(
        targetValue = if (flowUiState.ready || revealFallback) 1f else 0f,
        animationSpec = tween(200),
        label = "flowScreenAlpha"
    )

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .alpha(screenAlpha)
        ) {
            FlowEditorTopBar(
                title = title,
                state = flowUiState,
                isDarkTheme = isDarkTheme,
                palette = palette,
                aiOpen = showAi,
                onBack = { exitToLibrary() },
                onRename = { renameTo(it) },
                onModeChange = { applyMode(it) },
                onTool = { applyTool(it) },
                onHand = { applyHand(it) },
                onColor = { applyColor(it) },
                onWidth = { applyWidth(it) },
                onInkUndo = { evalJs("window.inkUndo&&window.inkUndo()") },
                onInkRedo = { evalJs("window.inkRedo&&window.inkRedo()") },
                onInsertBlank = {
                    evalJs("window.inkInsertBlank&&window.inkInsertBlank(160, ${flowUiState.write})")
                },
                onDocUndo = { evalJs("window.inkDocUndo&&window.inkDocUndo()") },
                onDocRedo = { evalJs("window.inkDocRedo&&window.inkDocRedo()") },
                onExport = { exportMarkdown() },
                onPrint = { printPage() },
                onAi = { showAi = !showAi },
                aiSource = aiSource,
                aiModelName = apiConfig.model,
                aiModels = apiModels,
                aiModelsLoading = apiModelsLoading,
                aiModelsError = apiModelsError,
                onPickAiModel = { chooseApiModel(it) },
                onRefreshAiModels = { loadApiModels() },
                aiWebPickMode = aiPickMode,
                onAiWebSendDoc = {
                    // 照 PDF「整頁送 AI」：只貼上不送出，在網站輸入框改好指令再自己送。
                    sendWebEdit("（寫下你想怎麼改這份文件，例如：把第二段改短）", autoSend = false)
                },
                onAiWebPickToggle = {
                    if (aiPickMode) {
                        aiPickMode = false
                        aiPickCollectId.intValue++
                    } else {
                        aiPickMode = true
                        aiPickEnterId.intValue++
                    }
                },
                onAiWebCollect = { collectAllId++ },
                onMenuRename = {
                    renameInput = title
                    showRename = true
                },
                onInputMode = { cycleInputMode() },
                onDelete = { showDelete = true }
            )

            // 內容區：WebView 吃掉頂欄以外的高度；AI 抽屜只覆蓋內容，不蓋頂欄
            // （否則「再按一次 AI 鈕關閉」會按不到）。
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // 已載入的完整 URL：載入完成前任何 URL 變動都忽略（重載＝整個畫面重置＝閃爍），
            // 只有 flowReady 之後、設定／主題真的不同時才重新載入。
            var webLoadedUrl by remember { mutableStateOf<String?>(null) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = true
                            // 沒有 useWideViewPort，WebView 會用 980px 虛擬視口把整個編輯器縮小。
                            useWideViewPort = true
                            loadWithOverviewMode = false
                            setSupportZoom(false)
                            builtInZoomControls = false
                            displayZoomControls = false
                            textZoom = 100
                            // 殼層已接管主題，關掉 WebView 自己的強制深色，避免雙重反色
                            @Suppress("DEPRECATION")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                forceDark = WebSettings.FORCE_DARK_OFF
                            }
                        }
                        overScrollMode = View.OVER_SCROLL_NEVER
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                Log.i(TAG, "page finished $loadedUrl")
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    Log.e(TAG, "main frame error ${request.url} ${error?.errorCode} ${error?.description}")
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                Log.e(TAG, "render process gone didCrash=${detail?.didCrash()}")
                                android.widget.Toast.makeText(
                                    context,
                                    "編輯器程序異常，已回到書庫，請重新開啟",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                // WebView 已死，evaluateJavascript 的回呼永遠不會來；直接離開，
                                // 不要留一個按什麼都沒反應的空畫面。
                                Handler(Looper.getMainLooper()).post { popOnce() }
                                return true
                            }
                        }
                        addJavascriptInterface(bridge, "flowBridge")
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        // tag 記的是「已載入的文件」，不是完整 URL：主題／設定變更
                        // 不該把整頁重開（重開＝工具列與內容全部重置，就是閃爍）。
                        tag = docId
                        webLoadedUrl = url
                        webViewHolder[0] = this
                        loadUrl(url)
                    }
                },
                update = { view ->
                    when {
                        view.tag != docId -> {
                            // 換文件：一定要重載。
                            Log.i(TAG, "reload for doc switch ${view.tag} -> $docId")
                            view.tag = docId
                            webLoadedUrl = url
                            view.loadUrl(url)
                        }
                        // 同一份文件、設定或主題真的變了：等這一頁 ready 再重載，
                        // 不在載入途中把它重開（那正是開文件時閃爍的來源）。
                        flowUiState.ready && webLoadedUrl != url -> {
                            Log.i(TAG, "reload for settings change")
                            webLoadedUrl = url
                            view.loadUrl(url)
                        }
                    }
                }
            )
            DisposableEffect(Unit) {
                onDispose {
                    webViewHolder[0]?.destroy()
                    webViewHolder[0] = null
                }
            }

            // 提案出現 → 自動進 inline diff 預覽。放在編輯器層（不是面板）：
            // 面板的 remember 隨抽屜開關重置，放那裡會「重開抽屜又立刻被收走」。
            // autoPreviewedJson 記住已送的提案：放棄後不自動重開，想再看走逐字稿的
            // 「預覽編輯」按鈕；換對話或新提案（editsJson 變了）才會再自動進預覽。
            val latestProposalJson = localAiMessages.lastOrNull {
                it.kind == "edit" && !it.editsJson.isNullOrBlank() && !it.applied &&
                    (it.ownerDocId == null || it.ownerDocId == docId)
            }?.editsJson
            var autoPreviewedJson by remember { mutableStateOf<String?>(null) }
            // gate 在編輯器就緒：舊版開文件自動預覽搶在 webui 載入前跑，會誤報
            // 「提案無法套用」。ready 翻 true 時這個 effect 會重跑，不會漏。
            LaunchedEffect(latestProposalJson, flowUiState.ready) {
                if (!flowUiState.ready) return@LaunchedEffect
                if (latestProposalJson != null && latestProposalJson != autoPreviewedJson) {
                    autoPreviewedJson = latestProposalJson
                    previewAiEdits(latestProposalJson)
                }
            }

            // inline diff 預覽收尾：bridge 在背景執行緒回報，等 markAiApplied 可用後在這裡處理。
            LaunchedEffect(aiPreviewDone, aiPreviewError) {
                aiPreviewError?.let { error ->
                    aiPreviewError = null
                    appendNotice = AppendNotice(false, "套用失敗：$error", canUndo = false)
                }
                val done = aiPreviewDone
                if (done != null) {
                    aiPreviewDone = null
                    val (applied, failedJson, length) = done
                    if (applied > 0) {
                        val message = localAiMessages.lastOrNull {
                            it.kind == "edit" && it.editsJson == aiPreviewJson &&
                                (it.ownerDocId == null || it.ownerDocId == docId)
                        }
                        if (message != null) markAiApplied(message)
                        // 部分套用也要講清楚：舊版 failed 清單直接丟掉，使用者以為全部套上了。
                        val failedNote = failedHint(failedJson)
                        appendNotice = AppendNotice(
                            true,
                            "已套用 $applied 段編輯（全文 $length 字，可復原）$failedNote",
                            canUndo = true
                        )
                    } else {
                        appendNotice = AppendNotice(false, "提案已結束，文件未變更", canUndo = false)
                    }
                    aiPreviewJson = null
                }
            }

            FlowAiDrawer(
                visible = showAi,
                onClose = { showAi = false },
                prefs = prefs,
                isDarkTheme = isDarkTheme,
                source = aiSource,
                onSourceChange = { aiSource = it },
                apiConfig = apiConfig,
                runState = aiRunState,
                accentHex = FlowEditorParams.argbToHex(accentArgb),
                localMessages = localAiMessages,
                readDoc = { readDocText() },
                readSelection = { readSelectionText() },
                onAppendMarkdown = { markdown ->
                    val text = markdown.trim()
                    if (text.isBlank()) {
                        appendNotice = AppendNotice(false, "沒有可寫入的內容", canUndo = false)
                    } else {
                        pendingAppend = text
                        appendPreview = text
                    }
                },
                onApplyEdits = { editsJson, _ -> applyAiEdits(editsJson) },
                onPreviewEdits = { previewAiEdits(it) },
                onPersistMessage = { persistAiMessage(it) },
                onMarkApplied = { markAiApplied(it) },
                onDeleteAssistantAfter = { id ->
                    scope.launch {
                        runCatching { repos.flowAiMessages.deleteAssistantAfter(aiConversationId, id) }
                    }
                },
                onDeleteMessages = { removed ->
                    val ids = removed.map { it.id }.toSet()
                    localAiMessages.removeAll { it.id in ids }
                    val dbIds = removed.map { it.dbId }.filter { it > 0 }
                    if (dbIds.isNotEmpty()) {
                        scope.launch { runCatching { repos.flowAiMessages.deleteByIds(dbIds) } }
                    }
                },
                onUndoApplied = { message -> undoAiEdit(message) },
                conversationId = aiConversationId,
                currentDocId = docId,
                readConversations = {
                    aiScopeKey?.let { repos.flowAiConversations.list(it) } ?: emptyList()
                },
                onSwitchConversation = { id ->
                    // 清單點選＝切換；逐字稿由 LaunchedEffect(aiConversationId) 統一重載。
                    aiConversationId = id
                },
                onRenameConversation = { id, title ->
                    scope.launch {
                        runCatching { repos.flowAiConversations.rename(id, title) }
                        if (id == aiConversationId) aiFallbackTitle = title
                    }
                },
                onDeleteConversation = { id ->
                    scope.launch {
                        runCatching { repos.flowAiConversations.delete(id) }
                        if (id == aiConversationId) aiConversationId = 0L
                    }
                },
                onNewConversation = {
                    aiConversationId = 0L
                    aiFallbackTitle = ""
                    aiNeedsAutoName = false
                },
                readSummary = {
                    if (aiConversationId > 0L) {
                        repos.flowAiSummaries.get(aiConversationId)?.summary
                    } else {
                        null
                    }
                },
                saveSummary = { summary, coveredUptoId, removedDbIds ->
                    if (aiConversationId > 0L) {
                        repos.flowAiSummaries.upsert(aiConversationId, summary, coveredUptoId)
                        if (removedDbIds.isNotEmpty()) {
                            repos.flowAiMessages.deleteByIds(removedDbIds)
                        }
                    }
                },
                projectFolderId = projectFolderId,
                projectFolderName = projectFolderName,
                readProjectBlock = { q -> buildProjectBlock(q) },
                runProjectAgent = { instruction, config, document, documentAttached, history, onProgress, onReasoningDelta ->
                    runProjectAgent(
                        instruction, config, document, documentAttached, history,
                        onProgress, onReasoningDelta
                    )
                },
                onCreateDoc = { title, markdown ->
                    // 使用者按「建立」才走到這裡；存檔結果直接回報（成功＝null）。
                    runCatching {
                        val created = repos.flowDocuments.create(title)
                        repos.flowDocuments.save(created.id, markdown)
                        val folder = docFolderId ?: repos.flowDocuments.getById(docId)?.folderId
                        if (folder != null) repos.flowDocuments.moveToFolder(created.id, folder)
                    }.exceptionOrNull()?.message
                },
                aiProvider = aiProvider,
                onCycleProvider = { cycleAiProvider() },
                aiHost = aiHost,
                aiInitialUrl = aiInitialUrl,
                // 地址落定就記在這份文件＋這個來源下（與 PDF 編輯器同一條規則）。
                onUrlChanged = { url ->
                    val owner = aiProviderForUrl(url)
                        ?: aiProvider.takeIf { it.matchesHost(url, aiHost) }
                    owner?.let { p ->
                        prefs.edit().putString(aiDocUrlKey(docId, p), url).apply()
                    }
                },
                webEditRequest = webEditRequest,
                onWebEditRequestConsumed = { webEditRequest = null },
                aiPickMode = aiPickMode,
                onAiPickModeChange = { aiPickMode = it },
                aiPickEnterId = aiPickEnterId.intValue,
                aiPickCollectId = aiPickCollectId.intValue,
                collectAllId = collectAllId,
                webProposal = webProposal,
                webProposalDoc = webProposalDoc,
                showWebProposal = showWebProposal,
                onShowWebProposalChange = { showWebProposal = it },
                onWebCollected = { blocks, rawText -> onWebCollected(blocks, rawText) },
                onWebProposalApply = { indices -> onWebProposalApply(indices) },
                onPickedJson = { json -> appendPickedJson(json) },
                aiScope = scope,
                modifier = Modifier.fillMaxSize()
            )
            }
        }

    // 返回鍵先關抽屜，不要直接離開文件。
    if (showAi) {
        BackHandler { showAi = false }
    }

    // 編輯提案審閱列：提案以 inline diff 攤在文件上（紅刪綠增＋逐段按鈕），
    // 這裡只給「全部套用／放棄」兩個動作；逐段決策完 webui 會主動回報收掉。
    if (aiReviewActive) {
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 16.dp, end = 16.dp, bottom = 72.dp)
                .fauxGlassPanel(isDarkTheme, ShapeLg)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "編輯提案 $aiReviewPlanned 處在文件上",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.width(10.dp))
            GlassTextButton(
                text = "下一處",
                onClick = { evalJs("window.inkPreviewNext&&window.inkPreviewNext()") },
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.width(2.dp))
            GlassTextButton(
                text = "全部套用",
                onClick = { evalJs("window.inkPreviewAcceptAll&&window.inkPreviewAcceptAll()") },
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(2.dp))
            GlassTextButton(
                text = "放棄",
                onClick = { evalJs("window.inkPreviewDiscard&&window.inkPreviewDiscard()") },
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // 寫入結果提示（含可見的復原）：浮在編輯區底部，6 秒後自動消失。
    appendNotice?.let { notice ->
        LaunchedEffect(notice) {
            delay(6_000)
            if (appendNotice === notice) appendNotice = null
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .fauxGlassPanel(isDarkTheme, ShapeLg)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = notice.message,
                style = MaterialTheme.typography.bodySmall,
                color = if (notice.ok) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.error
            )
            if (notice.canUndo) {
                Spacer(Modifier.width(6.dp))
                GlassTextButton(
                    text = "復原",
                    onClick = {
                        webViewHolder[0]?.evaluateJavascript(
                            "window.inkDocUndo&&window.inkDocUndo()", null
                        )
                        appendNotice = AppendNotice(true, "已復原這次寫入", canUndo = false)
                    },
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.width(4.dp))
            GlassIconButton(
                icon = Icons.Outlined.Close,
                description = "關閉提示",
                isDarkTheme = isDarkTheme,
                onClick = { appendNotice = null }
            )
        }
    }

    }

    // AI 回覆預覽／確認：先看清楚要寫入什麼，再落庫；取消就完全不動文件。
    AnimatedDialog(visible = pendingAppend != null) {
        GlassDialogCustom(
            onDismissRequest = { pendingAppend = null },
            isDark = isDarkTheme,
            title = { Text("寫入 Flow 文件") },
            text = {
                Column {
                    Text(
                        "AI 回覆會接在文件最後（空行分隔）。寫入後可用「復原」退回。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = appendPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            buttons = {
                GlassTextButton(
                    text = "取消",
                    onClick = { pendingAppend = null },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                GlassTextButton(
                    text = "寫入",
                    onClick = { confirmAppend(appendPreview) },
                    color = MaterialTheme.colorScheme.primary
                )
            }
        )
    }

    // 重新命名
    AnimatedDialog(visible = showRename) {
        GlassDialogCustom(
            onDismissRequest = { showRename = false },
            isDark = isDarkTheme,
            title = { Text("重新命名") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("文件名稱") },
                    colors = glassFieldColors(isDarkTheme),
                    shape = ShapeLg,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            buttons = {
                GlassTextButton(
                    text = "取消",
                    onClick = { showRename = false },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                GlassTextButton(
                    text = "確認",
                    onClick = {
                        val next = renameInput
                        showRename = false
                        renameTo(next)
                    },
                    enabled = renameInput.isNotBlank()
                )
            }
        )
    }


    // 刪除（墓碑軟刪除，筆跡一併清）
    AnimatedDialog(visible = showDelete) {
        GlassDialog(
            onDismissRequest = { showDelete = false },
            isDark = isDarkTheme,
            title = { Text("刪除 Flow 文件") },
            text = { Text("「${title.ifBlank { "未命名" }}」會從書庫移除，筆跡一併清除。") },
            confirmText = "刪除",
            onConfirm = {
                showDelete = false
                scope.launch {
                    runCatching {
                        repos.flowDocuments.remove(docId)
                        repos.flowStrokes.deleteForDoc(docId)
                        // v44：只清這份文件自己的 doc-scope 對話（未分類文件）；共用專案對話不動。
                        repos.flowAiConversations.deleteDocScope(docId)
                    }.onSuccess { exitToLibrary() }
                        .onFailure {
                            android.widget.Toast.makeText(
                                context, "刪除失敗：${it.message}", android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                }
            },
            confirmColor = MaterialTheme.colorScheme.error
        )
    }
}

/** AI 寫入結果（由 webui 的 `appendResult` 通知帶回）。 */
private data class AppendResult(val requestId: String, val ok: Boolean, val message: String)

/** applyResult 的失敗清單摘要；只給人看，不解析細節。 */
private fun failedHint(json: String): String = runCatching {
    val arr = JSONArray(json)
    if (arr.length() == 0) "" else "（${arr.length()} 段找不到原文或命中多處）"
}.getOrDefault("")

/** 底部提示：成功可復原；失敗顯示原因。用 class 而非 data class，重複訊息也會重計 6 秒。 */
private class AppendNotice(val ok: Boolean, val message: String, val canUndo: Boolean)

@Composable
private fun GlassIconButton(
    icon: ImageVector,
    description: String,
    isDarkTheme: Boolean,
    onClick: () -> Unit
) {    Box(
        modifier = Modifier
            .size(40.dp)
            .fauxGlassPanel(isDarkTheme, CircleShape)
            .glassClickable(onClick = onClick, shape = CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(20.dp)
        )
    }
}

private const val TAG = "FlowWeb"

/** Flow 編輯器的 AI 來源：原生本地模型（HTTP API）／原本的網頁 WebView。 */
private enum class AiMode { LOCAL, WEB }
