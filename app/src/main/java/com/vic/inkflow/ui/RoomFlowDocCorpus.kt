package com.vic.inkflow.ui

import android.util.Log
import com.vic.inkflow.agent.FlowDocCorpus
import com.vic.inkflow.agent.FlowDocInfo
import com.vic.inkflow.agent.FlowDocPassage
import com.vic.inkflow.agent.compactCitedDocLines
import com.vic.inkflow.data.FlowDocumentEntity
import com.vic.inkflow.data.repository.InkFlowRepositories

private const val FLOW_DOC_CORPUS_TAG = "AgentCorpus"

/**
 * [FlowDocCorpus] 的 Room 實作（v44）：同專案（最上層資料夾含所有子孫）裡
 * **其他**未刪除、非空的 Flow 筆記，唯讀。
 *
 * 與 [RoomProjectCorpus] 同一套紀律：一次 agent run 一個實例；chunk 只載一次；
 * 搜尋沿用 [ProjectSearch]（app 端的 bigram BM25，`java.text.Normalizer` 不搬進 shared-core）；
 * `seen` 記錄真的給模型看過的段落，回答尾巴引用只列真的讀過的筆記。
 */
class RoomFlowDocCorpus(
    private val repos: InkFlowRepositories,
    private val projectRootFolderId: String,
    private val excludeDocId: String
) : FlowDocCorpus {

    private var loaded = false
    private val docsList = ArrayList<FlowDocInfo>()
    private val passages = ArrayList<FlowDocPassage>()
    private val seen = ArrayList<FlowDocPassage>()

    /** 這一輪實際交給模型看過的段落（保序）。 */
    val seenPassages: List<FlowDocPassage>
        get() = synchronized(seen) { seen.toList() }

    /**
     * 回答尾巴要列的筆記引用（`《筆記名》`，最多 5 條）：
     * 只列回答實際提到、且真的在讀過的段落裡的筆記。
     */
    fun citedDocLines(answerMarkdown: String, modelCitations: List<String> = emptyList()): List<String> {
        val lines = compactCitedDocLines(answerMarkdown, seenPassages, modelCitations)
        Log.i(
            FLOW_DOC_CORPUS_TAG,
            "doc citations seen=${seenPassages.size} shown=${lines.size} " +
                lines.joinToString(";", prefix = "[", postfix = "]") { it.take(60) }
        )
        return lines
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        val folderIds = runCatching {
            (repos.folders.getFolderAndDescendantIds(projectRootFolderId) + projectRootFolderId).distinct()
        }.getOrDefault(listOf(projectRootFolderId))
        val alive = repos.flowDocuments.getAliveSync()
            .filter { it.folderId in folderIds && it.id != excludeDocId && it.markdown.isNotBlank() }
            .sortedByDescending { it.updatedAt }
        for (doc in alive) {
            docsList += FlowDocInfo(
                id = doc.id,
                title = doc.title,
                charCount = doc.markdown.length,
                updatedAt = doc.updatedAt
            )
            passages += chunkDoc(doc)
        }
        loaded = true
        Log.i(
            FLOW_DOC_CORPUS_TAG,
            "flow docs loaded=${docsList.size} chunks=${passages.size} root=$projectRootFolderId exclude=$excludeDocId"
        )
    }

    private fun chunkDoc(doc: FlowDocumentEntity): List<FlowDocPassage> {
        val drafts = ProjectChunks.chunkMarkdown(doc.markdown)
        return drafts.mapIndexed { index, draft ->
            FlowDocPassage(
                docId = doc.id,
                title = doc.title,
                chunkIndex = index,
                heading = draft.heading,
                text = draft.text
            )
        }
    }

    override suspend fun docs(): List<FlowDocInfo> {
        ensureLoaded()
        return docsList.toList()
    }

    override suspend fun search(query: String, limit: Int): List<FlowDocPassage> {
        ensureLoaded()
        if (passages.isEmpty()) return emptyList()
        val started = System.nanoTime()
        val hits = ProjectSearch.search(
            query,
            passages.map { (it.heading ?: "") + " " + it.text },
            topK = limit.coerceAtLeast(1)
        )
        val found = hits.mapNotNull { hit ->
            passages.getOrNull(hit.chunkIndex)?.copy(score = hit.score)
        }
        synchronized(seen) { seen.addAll(found) }
        val ms = (System.nanoTime() - started) / 1_000_000
        Log.i(
            FLOW_DOC_CORPUS_TAG,
            "flowDoc search q=\"${query.take(60)}\" limit=$limit hits=${found.size} ms=$ms top=" +
                found.take(3).joinToString(";", prefix = "[", postfix = "]") {
                    "《${it.title.take(20)}》c${it.chunkIndex}@${"%.2f".format(it.score)}"
                }
        )
        return found
    }

    override suspend fun read(docId: String, fromChunk: Int, count: Int): List<FlowDocPassage> {
        ensureLoaded()
        if (docsList.none { it.id == docId }) {
            Log.i(FLOW_DOC_CORPUS_TAG, "flowDoc read doc=$docId not-found (from=$fromChunk count=$count)")
            return emptyList()
        }
        val start = fromChunk.coerceAtLeast(0)
        val found = passages
            .filter { it.docId == docId && it.chunkIndex >= start }
            .take(count.coerceAtLeast(1))
        synchronized(seen) { seen.addAll(found) }
        Log.i(
            FLOW_DOC_CORPUS_TAG,
            "flowDoc read doc=$docId from=$fromChunk count=$count got=${found.size} " +
                "chunks=" + found.joinToString(",", prefix = "[", postfix = "]") { "${it.chunkIndex}" }
        )
        return found
    }
}
