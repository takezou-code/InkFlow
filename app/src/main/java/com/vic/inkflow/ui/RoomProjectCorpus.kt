package com.vic.inkflow.ui

import android.util.Log
import com.vic.inkflow.agent.AgentStep
import com.vic.inkflow.agent.NewFlowDoc
import com.vic.inkflow.agent.compactCitedSourceLines
import com.vic.inkflow.agent.ProjectCorpus
import com.vic.inkflow.agent.ProjectPassage
import com.vic.inkflow.agent.ProjectSourceInfo
import com.vic.inkflow.agent.ProposedEdit
import com.vic.inkflow.data.ProjectChunkEntity
import com.vic.inkflow.data.ProjectSourceEntity
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.asString
import com.vic.inkflow.json.field
import com.vic.inkflow.json.stringField

/**
 * 一次 agent 讀筆記的結果（app 端給面板看的形狀）。
 *
 * @property markdown 回答本體（還沒正規化 LaTeX，面板顯示前處理）。
 * @property citations 來源清單 — 以 corpus 實際讀到的段落為準，不是模型自己寫的。
 * @property edits 這一輪提出的編輯提案（M5b-2；已對過文件原文、可直接進 diff 卡）。
 * @property newDoc 這一輪提出的新文件草稿（M5b-2；使用者確認後才建立）。
 * @property failure 失敗原因（給使用者看的一句話）；null 代表成功。
 */
data class ProjectAgentResult(
    val markdown: String = "",
    val citations: List<String> = emptyList(),
    val edits: List<ProposedEdit> = emptyList(),
    val newDoc: NewFlowDoc? = null,
    val failure: String? = null,
    /** M6b：這輪 agent 的過程紀錄 JSON（`buildAgentTraceJson`），存進訊息列供回查。 */
    val traceJson: String? = null
)

/**
 * Corpus 埋點 tag（agent workflow 診斷）：搜尋命中、讀取範圍、引用集合各一行。
 *
 * 為什麼每個工具呼叫都記一行：agent 答錯時最常見的不是模型不會答，
 * 是「根本沒搜到／讀錯段落／引用對不上」。provider 的 HTTP log 只看得到
 * 「有呼叫」，看不到「這次搜尋實際回了什麼」——這三行把工具層變成可查的。
 * 用 `ink agent-log` 彙整（LocalAiAgent＋AgentCorpus＋InkFlowDiag）。
 */
private const val AGENT_CORPUS_TAG = "AgentCorpus"

/**
 * [ProjectCorpus] 的 Room 實作（M5b）：資料夾（= Project，含子資料夾）裡的 ready 講義。
 *
 * 與 M3 的差別在「誰決定讀什麼」：M3 是 app 先用使用者原句搜一次塞進 system；
 * 這裡把搜尋/閱讀交給模型自己用工具決定（list → search → read），app 只負責執行與記錄。
 * 記錄 [seenPassages] 是為了引用驗證 — 回答尾巴列的來源只列真的讀到的段落，
 * 模型編造的引用不會出現在清單裡（與 M3「只列實際搜尋到」同一條規則）。
 *
 * 一次迴圈一個實例（folderIds 快取、seen 只累積這一輪）。
 */
class RoomProjectCorpus(
    private val repos: InkFlowRepositories,
    private val folderId: String
) : ProjectCorpus {

    private var folderIdsCache: List<String>? = null

    private val seen = ArrayList<ProjectPassage>()

    /** 這一輪實際交給模型看過的段落（保序、可能重複）。 */
    val seenPassages: List<ProjectPassage>
        get() = synchronized(seen) { seen.toList() }

    /** 實際讀到的來源引用（去重保序），形如 `《電子學》 p.3-4`。 */
    fun seenCitations(): List<String> {
        val citations = seenPassages.map { it.citation() }.distinct()
        Log.i(
            AGENT_CORPUS_TAG,
            "citations seen=${seenPassages.size} distinct=${citations.size} " +
                citations.joinToString(";", prefix = "[", postfix = "]") { it.take(40) }
        )
        return citations
    }

    /**
     * 回答尾巴要列的來源：只列回答實際引用、且真的出現在讀過段落裡的來源，
     * 依書名合併頁碼（最多 5 個來源）。舊版把 seen 全部列出，一次回答尾巴可達
     * 60 多行、全是檔名與頁碼，使用者反映「一直講來源」。
     */
    fun citedSourceLines(answerMarkdown: String, modelCitations: List<String> = emptyList()): List<String> {
        val lines = compactCitedSourceLines(answerMarkdown, seenPassages, modelCitations)
        Log.i(
            AGENT_CORPUS_TAG,
            "citations seen=${seenPassages.size} shown=${lines.size} " +
                lines.joinToString(";", prefix = "[", postfix = "]") { it.take(60) }
        )
        return lines
    }

    private suspend fun folderIds(): List<String> {
        folderIdsCache?.let { return it }
        val ids = (repos.folders.getFolderAndDescendantIds(folderId) + folderId).distinct()
        folderIdsCache = ids
        return ids
    }

    private suspend fun readySources(): List<ProjectSourceEntity> =
        repos.projectSources.listForFolders(folderIds())
            .filter { it.status == ProjectSourceEntity.STATUS_READY }

    override suspend fun sources(): List<ProjectSourceInfo> {
        val ready = readySources()
        Log.i(
            AGENT_CORPUS_TAG,
            "sources ready=${ready.size} " +
                ready.joinToString(";", prefix = "[", postfix = "]") { it.title.take(24) }
        )
        return ready.map { source ->
            ProjectSourceInfo(
                id = source.id,
                title = source.title,
                kind = source.kind,
                pageCount = source.pageCount,
                charCount = source.charCount
            )
        }
    }

    override suspend fun search(query: String, limit: Int): List<ProjectPassage> {
        val started = System.nanoTime()
        val sources = readySources()
        if (sources.isEmpty()) {
            Log.i(AGENT_CORPUS_TAG, "search q=\"${query.take(60)}\" hits=0 (no ready sources)")
            return emptyList()
        }
        val titleById = sources.associate { it.id to it.title }
        val chunks = repos.projectSources.chunksForFolders(folderIds())
            .filter { it.sourceId in titleById }
        if (chunks.isEmpty()) {
            Log.i(AGENT_CORPUS_TAG, "search q=\"${query.take(60)}\" hits=0 (no chunks)")
            return emptyList()
        }

        // 與 M3 同一條搜尋路（bigram BM25）；差別只在 query 由模型決定、可多輪。
        val hits = ProjectSearch.search(
            query,
            chunks.map { (it.heading ?: "") + " " + it.text },
            topK = limit.coerceAtLeast(1)
        )
        val passages = hits.mapNotNull { hit ->
            // Hit.chunkIndex 是 docs 的清單位置；回給模型的 chunk 是 entity 的欄位（read 用）。
            chunks.getOrNull(hit.chunkIndex)?.let { chunk ->
                chunk.toPassage(titleById[chunk.sourceId] ?: "講義", score = hit.score)
            }
        }
        // 全部命中都回傳：跨輪去重改在工具層（ProjectSearchTool），因為那裡才能
        // 對模型說「這些都看過了、別換說法重搜」而不是誤報「找不到」。
        synchronized(seen) { seen.addAll(passages) }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            AGENT_CORPUS_TAG,
            "search q=\"${query.take(60)}\" limit=$limit hits=${passages.size} ms=$ms top=" +
                passages.take(3).joinToString(";", prefix = "[", postfix = "]") {
                    "《${it.title.take(20)}》c${it.chunkIndex}@${"%.2f".format(it.score)}"
                }
        )
        return passages
    }

    override suspend fun read(sourceId: Long, fromChunk: Int, count: Int): List<ProjectPassage> {
        val source = readySources().firstOrNull { it.id == sourceId } ?: run {
            Log.i(AGENT_CORPUS_TAG, "read sourceId=$sourceId not-ready (from=$fromChunk count=$count)")
            return emptyList()
        }
        // chunksForSource 已依 chunk_index 排序；fromChunk 是 entity 的 chunk_index 欄位
        // （搜尋結果 labeled() 給模型的就是這個欄位），必須以欄位過濾起點，
        // 不能用清單位置 drop() — 欄位不從 0 起編號或有缺口時會讀錯段落。
        val passages = repos.projectSources.chunksForSource(sourceId)
            .filter { it.chunkIndex >= fromChunk.coerceAtLeast(0) }
            .take(count.coerceAtLeast(1))
            .map { it.toPassage(source.title) }
        synchronized(seen) { seen.addAll(passages) }
        Log.i(
            AGENT_CORPUS_TAG,
            "read 《${source.title.take(24)}》 from=$fromChunk count=$count got=${passages.size} " +
                "chunks=" + passages.joinToString(",", prefix = "[", postfix = "]") { "${it.chunkIndex}" }
        )
        return passages
    }

    private fun ProjectChunkEntity.toPassage(title: String, score: Double = 0.0): ProjectPassage =
        ProjectPassage(
            sourceId = sourceId,
            title = title,
            chunkIndex = chunkIndex,
            pageStart = pageStart,
            pageEnd = pageEnd,
            heading = heading,
            text = text,
            score = score
        )
}

/**
 * Agent 步驟 → 逐字稿步驟列文字（▸ 呼叫／✓✗ 結果／⚠ 警告；webui 依前綴分行渲染）。
 *
 * 使用者在逐字稿裡直接看到每一步工具呼叫與結果（照 OpenCode 的呈現），
 * 不再只靠頂上一行狀態小字「讀筆記中…」。AnswerProduced 回空字串（整理中不是動作）。
 */
internal fun agentStepLabel(step: AgentStep): String = when (step) {
    // 模型自身的思考：整段原樣進逐字稿（webui 活動卡摺疊顯示），不截斷——
    // 使用者要看的就是思考過程；太長由卡片自己收合。
    is AgentStep.Thought -> step.text.trim()
    // 串流中的思考片段：由面板直接接去 append（不是一步動作），不進步驟列。
    is AgentStep.ThoughtDelta -> ""
    is AgentStep.ToolCall -> when (step.tool) {
        "project_list" -> "▸ 查看講義清單"
        "project_search" -> {
            val queries = buildList {
                step.input.stringField("query")?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                step.input.field("queries")?.asArray?.forEach { item ->
                    item.asString?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
            "▸ 搜尋「${queries.joinToString("／").take(48)}」"
        }
        "project_read" -> {
            val sourceId = step.input.field("source_id")?.asNumber?.toInt()
            val from = step.input.field("from_chunk")?.asNumber?.toInt() ?: 0
            "▸ 讀取來源 #${sourceId ?: "?"}（第 $from 段起）"
        }
        "read_current_document" -> {
            val offset = step.input.field("offset")?.asNumber?.toInt() ?: 0
            "▸ 翻閱目前文件（第 $offset 字起）"
        }
        "propose_edit" -> {
            val count = step.input.field("edits")?.asArray?.size
            if (count != null) "▸ 提出修改（$count 處）" else "▸ 提出修改"
        }
        "create_flow_doc" ->
            "▸ 草擬新文件《${step.input.stringField("title")?.trim()?.take(20).orEmpty()}》"
        else -> "▸ 使用 ${step.tool}"
    }
    is AgentStep.ToolOutcome -> {
        val first = step.summary.lineSequence().firstOrNull()?.take(90).orEmpty()
        if (step.ok) "✓ $first" else "✗ $first"
    }
    is AgentStep.Warning -> "⚠ ${step.message.take(90)}"
    is AgentStep.AnswerProduced -> ""
    is AgentStep.NoteProduced -> ""
}
