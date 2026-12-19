package com.vic.inkflow.agent

import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import com.vic.inkflow.json.field
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp

/**
 * Read-only tools for *other Flow documents* in the same project.
 *
 * A project is the top-level folder plus all of its descendant folders. The
 * agent may read and compare other Flow notes there, but it can never edit
 * them: writes stay limited to [ProposeEditTool] (the open document) and
 * [CreateFlowDocTool] (a new document in the project).
 *
 * Like [ProjectTools] everything here is pure Kotlin over a small interface so
 * the tablet and the desktop share the exact same behaviour and tests can use a
 * fake corpus.
 */

/** One other Flow document, as the agent sees it in `flow_doc_list`. */
data class FlowDocInfo(
    val id: String,
    val title: String,
    val charCount: Int,
    val updatedAt: Long
)

/**
 * One quote-able passage of another Flow document.
 *
 * @property chunkIndex position in the document, starting at 0. Passed back to
 *   `flow_doc_read` to continue reading around a hit.
 * @property score search relevance; 0 for passages read directly.
 */
data class FlowDocPassage(
    val docId: String,
    val title: String,
    val chunkIndex: Int,
    val heading: String? = null,
    val text: String,
    val score: Double = 0.0
) {

    /** Human citation for a Flow note: `《title》` (no page number). */
    fun citation(): String = "《${cleanProjectTitle(title)}》"

    /** Citation plus the ids the model needs for more: `《title》（doc id, chunk 3）. */
    fun labeled(): String = "${citation()}（doc $docId, chunk $chunkIndex）"

    /** First [max] characters with whitespace collapsed, for step summaries. */
    fun snippet(max: Int = 240): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= max) return flat
        val cut = flat.take(max).trimEnd()
        val safe = if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        return "$safe…"
    }
}

/**
 * Read-only access to the other Flow documents of one project.
 *
 * Implementations must not throw for ordinary failures; the tools turn those
 * into failed [ToolResult]s so the model can react.
 */
interface FlowDocCorpus {

    /** Every non-empty alive Flow document in the project except the open one. */
    suspend fun docs(): List<FlowDocInfo>

    /** Up to [limit] passages relevant to [query], best first. */
    suspend fun search(query: String, limit: Int): List<FlowDocPassage>

    /** Up to [count] consecutive passages of [docId], starting at [fromChunk]. */
    suspend fun read(docId: String, fromChunk: Int, count: Int): List<FlowDocPassage>
}

/**
 * The compact cited-document footer for a finished answer that read Flow notes.
 *
 * Only notes the answer mentions (or, when it wrote no inline citations, notes
 * that were really shown to the model) are listed, as `《title》` without page
 * numbers. Never invents titles that were not in [seen].
 */
fun compactCitedDocLines(
    answerMarkdown: String,
    seen: List<FlowDocPassage>,
    modelCitations: List<String> = emptyList(),
    maxSources: Int = 5
): List<String> {
    if (seen.isEmpty()) return emptyList()
    val seenTitles = LinkedHashMap<String, String>()
    for (p in seen) {
        val title = cleanProjectTitle(p.title)
        if (title.isNotEmpty() && title !in seenTitles) seenTitles[title] = title
    }
    if (seenTitles.isEmpty()) return emptyList()
    val inline = Regex("《([^》\\n]{1,140})》")
    val grouped = LinkedHashSet<String>()
    fun collect(text: String) {
        for (match in inline.findAll(text)) {
            val title = cleanProjectTitle(match.groupValues[1].trim())
            if (title in seenTitles) grouped += title
            if (grouped.size >= maxSources) return
        }
    }
    collect(answerMarkdown)
    if (grouped.isEmpty()) modelCitations.forEach { collect(it) }
    if (grouped.isEmpty()) {
        for (title in seenTitles.keys) {
            grouped += title
            if (grouped.size >= maxSources) break
        }
    }
    return grouped.take(maxSources).map { "《$it》" }
}

private const val DOC_OBSERVATION_PASSAGE_TEXT_CHARS = 600

private const val DOC_OBSERVATION_PASSAGES_BUDGET = 4_200

/** One Flow-doc passage as the compact block the model reads. */
internal fun flowDocObservationBlock(passage: FlowDocPassage): String {
    val flat = passage.text.replace(Regex("\\s+"), " ").trim()
    val text = if (flat.length <= DOC_OBSERVATION_PASSAGE_TEXT_CHARS) {
        flat
    } else {
        flat.take(DOC_OBSERVATION_PASSAGE_TEXT_CHARS).trimEnd() + "…"
    }
    val heading = passage.heading?.takeIf { it.isNotBlank() }?.let { "【$it】 " }.orEmpty()
    return "- ${passage.labeled()}\n  $heading$text\n"
}

internal fun flowDocPassagesThatFit(
    passages: List<FlowDocPassage>,
    maxChars: Int = DOC_OBSERVATION_PASSAGES_BUDGET
): List<FlowDocPassage> {
    val included = ArrayList<FlowDocPassage>()
    var used = 0
    for (passage in passages) {
        val block = flowDocObservationBlock(passage)
        if (included.isNotEmpty() && used + block.length > maxChars) break
        included += passage
        used += block.length
    }
    return included
}

internal fun flowDocPassagesObservation(
    passages: List<FlowDocPassage>,
    maxChars: Int = DOC_OBSERVATION_PASSAGES_BUDGET
): String {
    val included = flowDocPassagesThatFit(passages, maxChars)
    val sb = StringBuilder()
    included.forEach { sb.append(flowDocObservationBlock(it)) }
    val omitted = passages.size - included.size
    if (omitted > 0) {
        sb.append("（另有 $omitted 段未列出；可縮小範圍再讀）\n")
    }
    return sb.toString().trimEnd()
}

private fun flowDocPassagesToJson(passages: List<FlowDocPassage>): JsonValue = JsonValue.Obj(
    mapOf("results" to JsonValue.Arr(passages.map { p ->
        JsonValue.Obj(
            mapOf(
                "doc_id" to JsonValue.Str(p.docId),
                "title" to JsonValue.Str(p.title),
                "chunk" to JsonValue.Num(p.chunkIndex.toDouble()),
                "heading" to (p.heading?.let { JsonValue.Str(it) } ?: JsonValue.Null),
                "text" to JsonValue.Str(p.text)
            )
        )
    }))
)

/** `flow_doc_list()`: list other Flow notes in this project. */
class FlowDocListTool(private val corpus: FlowDocCorpus) : AgentTool {

    override val name: String = "flow_doc_list"

    override val description: String =
        "列出同一個專案（同資料夾含子資料夾）裡的其他 Flow 筆記（標題、字數、更新時間、doc id）。" +
            "唯讀：可以查閱／引用它們來回答或比較目前文件，但不能修改其他筆記。" +
            "要改目前這份文件用 propose_edit；要新建文件用 create_flow_doc。不包含目前這份文件。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(emptyList())

    override suspend fun run(input: JsonValue): ToolResult {
        val docs = try {
            corpus.docs()
        } catch (e: Throwable) {
            return ToolResult(false, "讀取其他筆記清單失敗：${e.message ?: e::class.simpleName}")
        }
        if (docs.isEmpty()) {
            return ToolResult(true, "這個專案裡沒有其他可讀的 Flow 筆記")
        }
        val summary = buildString {
            appendLine("專案裡有 ${docs.size} 份其他 Flow 筆記（唯讀）：")
            docs.forEach { doc ->
                appendLine(
                    "- 《${cleanProjectTitle(doc.title)}》（${doc.charCount} 字, doc ${doc.id}）"
                )
            }
        }.trimEnd()
        val data = JsonValue.Obj(
            mapOf("docs" to JsonValue.Arr(docs.map { doc ->
                JsonValue.Obj(
                    mapOf(
                        "doc_id" to JsonValue.Str(doc.id),
                        "title" to JsonValue.Str(cleanProjectTitle(doc.title)),
                        "chars" to JsonValue.Num(doc.charCount.toDouble()),
                        "updated_at" to JsonValue.Num(doc.updatedAt.toDouble())
                    )
                )
            }))
        )
        return ToolResult(ok = true, summary = summary, data = data)
    }
}

/** `flow_doc_search(query)`: search the other Flow documents in the project. */
class FlowDocSearchTool(
    private val corpus: FlowDocCorpus,
    private val defaultLimit: Int = 6,
    /** Shared across the search/read tools of one run: passages already shown to the model. */
    private val seenKeys: MutableSet<Pair<String, Int>> = mutableSetOf()
) : AgentTool {

    override val name: String = "flow_doc_search"

    override val description: String =
        "搜尋同一個專案裡的其他 Flow 筆記（不含目前這份文件），回傳最相關的片段（含標題、doc id、chunk、原文）。" +
            "一次可給 2–3 個同義說法（queries）；回傳的段落已含原文，可直接引用、比較或整理。" +
            "這是唯讀工具，不能改其他筆記；改目前文件用 propose_edit。查上傳講義用 project_search，不是這支。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp(
                "query",
                SchemaNode.Str(),
                "要搜尋的關鍵字。與 queries 至少給一個。",
                required = false
            ),
            SchemaProp(
                "queries",
                SchemaNode.Arr(SchemaNode.Str()),
                "同一個問題的 2–3 種說法（同義詞、英文原名、縮寫）；會合併去重。",
                required = false
            ),
            SchemaProp(
                "limit",
                SchemaNode.Num(integer = true),
                "最多幾段（1-8，預設 $defaultLimit）。",
                required = false
            )
        )
    )

    override fun normalizeInput(input: JsonValue): JsonValue {
        val obj = input.asObject ?: return input
        val query = obj["query"] ?: obj["q"] ?: obj["keyword"] ?: obj["keywords"] ?:
            obj["search"] ?: obj["text"] ?: obj["term"]
        val queries = obj["queries"] ?: obj["terms"] ?: obj["alternatives"] ?: obj["variants"]
        val out = LinkedHashMap<String, JsonValue>()
        if (query is JsonValue.Arr) {
            out["queries"] = query
        } else if (query != null) {
            out["query"] = query
        }
        when (queries) {
            is JsonValue.Str -> out["queries"] = JsonValue.Arr(listOf(queries))
            is JsonValue.Arr -> out["queries"] = queries
            is JsonValue.Obj -> out["queries"] = JsonValue.Arr(listOf(queries))
            else -> Unit
        }
        val limit = obj["limit"] ?: obj["count"] ?: obj["top_k"] ?: obj["n"]
        if (limit != null) out["limit"] = limit
        return JsonValue.Obj(out)
    }

    override suspend fun run(input: JsonValue): ToolResult {
        val args = normalizeInput(input)
        val queries = buildList {
            args.field("query")?.firstStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            args.field("queries")?.asArray?.forEach { item ->
                item.asString?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }.distinct().take(MAX_QUERIES)
        if (queries.isEmpty()) {
            return ToolResult(false, "flow_doc_search 需要一個非空的 query（或 queries 陣列）")
        }
        val limit = (args.field("limit")?.asNumber?.toInt() ?: defaultLimit).coerceIn(1, 8)
        val merged = LinkedHashMap<Pair<String, Int>, FlowDocPassage>()
        for (query in queries) {
            val hits = try {
                corpus.search(query, limit)
            } catch (e: Throwable) {
                return ToolResult(false, "搜尋筆記失敗：${e.message ?: e::class.simpleName}")
            }
            for (hit in hits) {
                val key = hit.docId to hit.chunkIndex
                val existing = merged[key]
                if (existing == null || hit.score > existing.score) merged[key] = hit
            }
        }
        val hits = merged.values.sortedByDescending { it.score }.take(limit)
        if (hits.isEmpty()) {
            return ToolResult(
                true,
                "「${queries.joinToString("／")}」在專案的其他 Flow 筆記裡找不到內容；換個說法或換關鍵字再試"
            )
        }
        val fresh = hits.filter { (it.docId to it.chunkIndex) !in seenKeys }
        if (fresh.isEmpty()) {
            return ToolResult(
                ok = true,
                summary = "「${queries.joinToString("／")}」找到的 ${hits.size} 段都是前面已看過的段落，" +
                    "沒有新內容；不要換說法重搜，直接用已讀過的段落回答，或改讀別的筆記/講義",
                data = null
            )
        }
        val included = flowDocPassagesThatFit(fresh)
        included.forEach { seenKeys.add(it.docId to it.chunkIndex) }
        val skipped = hits.size - included.size
        val header = if (skipped > 0) {
            "「${queries.joinToString("／")}」找到 ${hits.size} 段，列出其中 ${included.size} 段新的："
        } else {
            "「${queries.joinToString("／")}」找到 ${included.size} 段："
        }
        val summary = buildString {
            appendLine(header)
            included.forEach { hit ->
                appendLine("- ${hit.labeled()}")
                appendLine("  ${hit.snippet()}")
            }
        }.trimEnd()
        val observation = buildString {
            appendLine(header)
            append(flowDocPassagesObservation(included))
        }.trimEnd()
        return ToolResult(
            ok = true,
            summary = summary,
            data = flowDocPassagesToJson(included),
            observation = observation
        )
    }

    private companion object {
        const val MAX_QUERIES = 3
    }
}

/** `flow_doc_read(doc_id, from_chunk)`: consecutive chunks of one other Flow note. */
class FlowDocReadTool(
    private val corpus: FlowDocCorpus,
    private val defaultCount: Int = 3,
    private val maxCount: Int = 6,
    private val seenKeys: MutableSet<Pair<String, Int>> = mutableSetOf()
) : AgentTool {

    override val name: String = "flow_doc_read"

    override val description: String =
        "讀取同專案一份 Flow 筆記的連續片段（從某一塊開始，唯讀）。搜尋結果已含片段全文；" +
            "只在結果被截斷、或需要同一份筆記的前後文時才用它。不能修改其他筆記。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp(
                "doc_id",
                SchemaNode.Str(),
                "筆記的 doc id（flow_doc_list／flow_doc_search 的結果裡會標）。"
            ),
            SchemaProp(
                "from_chunk",
                SchemaNode.Num(integer = true),
                "從第幾塊開始（0 起算，預設 0）。",
                required = false
            ),
            SchemaProp(
                "count",
                SchemaNode.Num(integer = true),
                "讀幾塊（1-$maxCount，預設 $defaultCount）。",
                required = false
            )
        )
    )

    override fun normalizeInput(input: JsonValue): JsonValue = normalizeArgs(
        input,
        mapOf(
            "doc_id" to listOf("doc", "id", "docId", "document_id"),
            "from_chunk" to listOf("from", "start", "start_chunk", "chunk", "offset"),
            "count" to listOf("n", "chunks", "num_chunks", "how_many")
        )
    )

    override suspend fun run(input: JsonValue): ToolResult {
        val args = normalizeInput(input)
        val docId = args.field("doc_id")?.firstStringOrNull()?.trim().orEmpty()
        if (docId.isEmpty()) {
            return ToolResult(false, "flow_doc_read 需要 doc_id（從 flow_doc_list 或 flow_doc_search 結果取得）")
        }
        val from = (args.field("from_chunk")?.asNumber?.toInt() ?: 0).coerceAtLeast(0)
        val count = (args.field("count")?.asNumber?.toInt() ?: defaultCount)
            .coerceIn(1, maxCount)
        val passages = try {
            corpus.read(docId, from, count)
        } catch (e: Throwable) {
            return ToolResult(false, "讀取筆記失敗：${e.message ?: e::class.simpleName}")
        }
        if (passages.isEmpty()) {
            return ToolResult(
                false,
                "doc $docId 找不到內容（可能已刪除，或 from_chunk=$from 超出範圍）"
            )
        }
        val header = "讀到 ${passages.size} 段："
        val summary = buildString {
            appendLine(header)
            passages.forEach { passage ->
                appendLine("- ${passage.labeled()}")
                appendLine("  ${passage.snippet(400)}")
            }
        }.trimEnd()
        val included = flowDocPassagesThatFit(passages)
        included.forEach { seenKeys.add(it.docId to it.chunkIndex) }
        val observation = buildString {
            appendLine(header)
            append(flowDocPassagesObservation(passages))
        }.trimEnd()
        return ToolResult(
            ok = true,
            summary = summary,
            data = flowDocPassagesToJson(passages),
            observation = observation
        )
    }
}

/**
 * The read-only tool set for other Flow documents in the project.
 *
 * Order matters only for the prompt: list, then search, then read.
 */
fun flowDocReadTools(corpus: FlowDocCorpus): List<AgentTool> {
    val seenKeys = mutableSetOf<Pair<String, Int>>()
    return listOf(
        FlowDocListTool(corpus),
        FlowDocSearchTool(corpus, seenKeys = seenKeys),
        FlowDocReadTool(corpus, seenKeys = seenKeys)
    )
}
