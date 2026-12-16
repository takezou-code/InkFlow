package com.vic.inkflow.agent

import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import com.vic.inkflow.json.field
import com.vic.inkflow.json.stringField
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp

/**
 * The project tools: the agent's read-only hands on one project (a folder with
 * imported lectures).
 *
 * Why these live in `:shared` and not in the app
 * ----------------------------------------------
 * The tools are the part of the agent that decides *what the model sees*, and
 * that decision is the same on the tablet and on the desktop. Only the corpus
 * behind them differs (Room on Android, the desktop's own store on Windows), so
 * the corpus is an interface the platform implements — the same seam as
 * [AgentProvider].
 *
 * Everything here is testable with a fake corpus: no Android, no model.
 */

/** One imported source, as the agent sees it. */
data class ProjectSourceInfo(
    val id: Long,
    val title: String,
    val kind: String,
    val pageCount: Int,
    val charCount: Int
)

/**
 * One quote-able passage: a chunk of a source, with the page range it came
 * from.
 *
 * @property chunkIndex position inside the source, in reading order. Used by
 *   [ProjectReadTool] to walk a document without re-searching.
 * @property score search relevance; 0 for passages read directly.
 */
data class ProjectPassage(
    val sourceId: Long,
    val title: String,
    val chunkIndex: Int,
    val pageStart: Int,
    val pageEnd: Int,
    val heading: String?,
    val text: String,
    val score: Double = 0.0
) {

    /** Human citation, the one shape every answer uses: `《title》 p.3-4`. */
    fun citation(): String {
        val pages = when {
            pageStart <= 0 -> ""
            pageEnd > pageStart -> " p.$pageStart-$pageEnd"
            else -> " p.$pageStart"
        }
        return "《${cleanProjectTitle(title)}》$pages"
    }

    /** Citation plus the ids the model needs to ask for more: `…（source 12, chunk 5）`. */
    fun labeled(): String = "${citation()}（source $sourceId, chunk $chunkIndex）"

    /** First [max] characters with whitespace collapsed, for step summaries. */
    fun snippet(max: Int = 240): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= max) return flat
        val cut = flat.take(max).trimEnd()
        // Do not split a surrogate pair (rare, but it shows up as a broken glyph).
        val safe = if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        return "$safe…"
    }
}

/**
 * What the agent may do with a project.
 *
 * Implementations must not throw for ordinary failures (an empty project, a
 * source that was deleted while the run was going); the tools turn those into
 * failed [ToolResult]s so the model can react.
 */
interface ProjectCorpus {

    /** Every source currently in the project, in reading order. */
    suspend fun sources(): List<ProjectSourceInfo>

    /** Up to [limit] passages relevant to [query], best first. */
    suspend fun search(query: String, limit: Int): List<ProjectPassage>

    /** Up to [count] passages of one source, starting at [fromChunk]. */
    suspend fun read(sourceId: Long, fromChunk: Int, count: Int): List<ProjectPassage>
}

/**
 * A source title as a reader should see it: uploaded/downloaded files often carry
 * a trailing content hash (`_aa441716b4b45b844e145eeefa05016a`) or `_unlocked`.
 * Those are noise in every citation and prompt ("too much talk about sources").
 */
fun cleanProjectTitle(raw: String): String {
    var title = raw.trim()
    if (title.isEmpty()) return raw
    val suffix = Regex("[_\\-](?:[0-9a-fA-F]{16,}|unlocked)$")
    while (true) {
        val next = title.replace(suffix, "").trim()
        if (next == title || next.isEmpty()) break
        title = next
    }
    return title.ifBlank { raw.trim() }
}

/**
 * The compact source footer for a finished answer.
 *
 * Only sources the answer actually cites (matched against what the corpus really
 * showed, never invented ones) are listed, grouped one line per source with its
 * pages. Falls back to the first few seen passages when the model wrote no inline
 * citations, so short answers still point at their evidence without dumping every
 * passage that was ever searched.
 */
fun compactCitedSourceLines(
    answerMarkdown: String,
    seen: List<ProjectPassage>,
    modelCitations: List<String> = emptyList(),
    maxSources: Int = 5,
    maxPagesPerSource: Int = 6
): List<String> {
    val inline = Regex("《([^》\\n]{1,140})》\\s*p\\.\\s*(\\d+)(?:\\s*[-–~]\\s*(\\d+))?")
    val byTitle = seen.groupBy { cleanProjectTitle(it.title) }
    fun isSeen(title: String, start: Int, end: Int): Boolean {
        val passages = byTitle[title] ?: return false
        return passages.any { p ->
            if (p.pageStart <= 0) return@any true
            val pEnd = maxOf(p.pageEnd, p.pageStart)
            start <= pEnd && end >= p.pageStart
        }
    }
    fun collect(text: String, into: LinkedHashMap<String, LinkedHashSet<String>>) {
        for (match in inline.findAll(text)) {
            val title = cleanProjectTitle(match.groupValues[1].trim())
            val start = match.groupValues[2].toIntOrNull() ?: continue
            val end = match.groupValues[3].toIntOrNull()?.takeIf { it > start } ?: start
            if (!isSeen(title, start, end)) continue
            val pages = into.getOrPut(title) { linkedSetOf() }
            if (pages.size < maxPagesPerSource) {
                pages += if (end > start) "$start-$end" else "$start"
            }
        }
    }
    val grouped = LinkedHashMap<String, LinkedHashSet<String>>()
    collect(answerMarkdown, grouped)
    if (grouped.isEmpty()) modelCitations.forEach { collect(it, grouped) }
    if (grouped.isEmpty()) {
        for (p in seen) {
            if (p.pageStart <= 0) continue
            val title = cleanProjectTitle(p.title)
            val pages = grouped.getOrPut(title) { linkedSetOf() }
            if (pages.size < maxPagesPerSource) {
                val end = maxOf(p.pageEnd, p.pageStart)
                pages += if (end > p.pageStart) "${p.pageStart}-$end" else "${p.pageStart}"
            }
            if (grouped.size >= maxSources) break
        }
    }
    return grouped.entries.take(maxSources).mapNotNull { (title, pages) ->
        if (pages.isEmpty()) return@mapNotNull null
        "《$title》 " + pages.joinToString("、") { "p.$it" }
    }
}

/** Turns a passage list into the structured half of a tool result. */
private fun passagesToJson(passages: List<ProjectPassage>): JsonValue = JsonValue.Obj(
    mapOf("results" to JsonValue.Arr(passages.map { p ->
        JsonValue.Obj(
            mapOf(
                "source" to JsonValue.Num(p.sourceId.toDouble()),
                "title" to JsonValue.Str(p.title),
                "chunk" to JsonValue.Num(p.chunkIndex.toDouble()),
                "page_start" to JsonValue.Num(p.pageStart.toDouble()),
                "page_end" to JsonValue.Num(p.pageEnd.toDouble()),
                "text" to JsonValue.Str(p.text)
            )
        )
    }))
)

/** Max characters of one passage's text shown to the model in an observation. */
private const val OBSERVATION_PASSAGE_TEXT_CHARS = 600

/** Soft budget for one passage list in an observation (not counting the header). */
private const val OBSERVATION_PASSAGES_BUDGET = 4_200

/** One passage as the compact block the model reads (whole text up to the cap, no JSON escaping). */
internal fun passageObservationBlock(passage: ProjectPassage): String {
    val flat = passage.text.replace(Regex("\\s+"), " ").trim()
    val text = if (flat.length <= OBSERVATION_PASSAGE_TEXT_CHARS) {
        flat
    } else {
        flat.take(OBSERVATION_PASSAGE_TEXT_CHARS).trimEnd() + "…"
    }
    return "- ${passage.labeled()}\n  $text\n"
}

/**
 * The leading passages that fit the observation budget as whole blocks.
 *
 * Cutting the serialized JSON at a fixed character count leaves half an object
 * in the prompt and hides later hits from the model (measured: 8 passages ≈
 * 4–5k chars, the old 1.5k cap showed the first two and a broken tail). Keep
 * whole blocks and report the rest as omitted instead.
 */
internal fun passagesThatFit(
    passages: List<ProjectPassage>,
    maxChars: Int = OBSERVATION_PASSAGES_BUDGET
): List<ProjectPassage> {
    val included = ArrayList<ProjectPassage>()
    var used = 0
    for (passage in passages) {
        val block = passageObservationBlock(passage)
        if (included.isNotEmpty() && used + block.length > maxChars) break
        included += passage
        used += block.length
    }
    return included
}

/** Compact text handed to the model for a passage list; says how many did not fit. */
internal fun passagesObservation(
    passages: List<ProjectPassage>,
    maxChars: Int = OBSERVATION_PASSAGES_BUDGET
): String {
    val included = passagesThatFit(passages, maxChars)
    val sb = StringBuilder()
    included.forEach { sb.append(passageObservationBlock(it)) }
    val omitted = passages.size - included.size
    if (omitted > 0) {
        sb.append("（另有 $omitted 段未列出；可縮小範圍再讀）\n")
    }
    return sb.toString().trimEnd()
}

/** `project_search(query)`: the top passages for a query. */
class ProjectSearchTool(
    private val corpus: ProjectCorpus,
    private val defaultLimit: Int = 6,
    /** Shared across the search/read tools of one run: passages already handed to the model. */
    private val seenKeys: MutableSet<Pair<Long, Int>> = mutableSetOf()
) : AgentTool {

    override val name: String = "project_search"

    override val description: String =
        "搜尋這個專案裡的上傳講義，回傳最相關的片段（含書名、頁碼、source id、原文）。" +
            "一次可給 2–3 個同義說法（queries），回傳的段落已含原文，可直接引用、作答或寫進 propose_edit；" +
            "不要為了同一問題反覆換關鍵字重搜，只有完全找不到時才換更短的詞再試一次。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp(
                "query",
                SchemaNode.Str(),
                "要搜尋的關鍵字，用講義裡的用語。與 queries 至少給一個。",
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

    /** 模型常把 query 叫成 q／keyword／text，或把多個說法塞成陣列；都收斂到同一組欄位。 */
    override fun normalizeInput(input: JsonValue): JsonValue {
        val obj = input.asObject ?: return input
        val query = obj["query"] ?: obj["q"] ?: obj["keyword"] ?: obj["keywords"] ?:
            obj["search"] ?: obj["text"] ?: obj["term"]
        val queries = obj["queries"] ?: obj["terms"] ?: obj["alternatives"] ?: obj["variants"]
        val out = LinkedHashMap<String, JsonValue>()
        // query 送成陣列 → 改成 queries（單一說法）。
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
            return ToolResult(false, "project_search 需要一個非空的 query（或 queries 陣列）")
        }
        val limit = (args.field("limit")?.asNumber?.toInt() ?: defaultLimit).coerceIn(1, 8)
        // 多個說法各自搜尋，再依 (source, chunk) 合併；同一段只留最高分。
        val merged = LinkedHashMap<Pair<Long, Int>, ProjectPassage>()
        for (query in queries) {
            val hits = try {
                corpus.search(query, limit)
            } catch (e: Throwable) {
                return ToolResult(false, "搜尋失敗：${e.message ?: e::class.simpleName}")
            }
            for (hit in hits) {
                val key = hit.sourceId to hit.chunkIndex
                val existing = merged[key]
                if (existing == null || hit.score > existing.score) merged[key] = hit
            }
        }
        val hits = merged.values.sortedByDescending { it.score }.take(limit)
        if (hits.isEmpty()) {
            return ToolResult(
                true,
                "「${queries.joinToString("／")}」在專案講義裡找不到內容；換個說法或換關鍵字再試"
            )
        }
        // 跨輪去重留在工具層：模型換說法重搜時，已看過的段落要回「看過了、別重搜」，
        // 不能回「找不到」（那會叫它再換一個說法，實測就是這樣燒完 10 次工具額度）。
        val fresh = hits.filter { (it.sourceId to it.chunkIndex) !in seenKeys }
        if (fresh.isEmpty()) {
            return ToolResult(
                ok = true,
                summary = "「${queries.joinToString("／")}」找到的 ${hits.size} 段都是前面已看過的段落，" +
                    "沒有新內容；不要換說法重搜，直接用已讀過的段落回答，或改讀別的來源",
                data = null
            )
        }
        // 只有真的放進 observation 的段落才記成已看過：被預算擠掉的段落下次還搜得到。
        val included = passagesThatFit(fresh)
        included.forEach { seenKeys.add(it.sourceId to it.chunkIndex) }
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
        // 完整文字以整段為單位送給模型，不把 JSON 從中間截斷。
        val observation = buildString {
            appendLine(header)
            append(passagesObservation(included))
        }.trimEnd()
        return ToolResult(
            ok = true,
            summary = summary,
            data = passagesToJson(included),
            observation = observation
        )
    }

    private companion object {
        /** More phrasings than this is one search spread too thin. */
        const val MAX_QUERIES = 3
    }
}

/** `project_read(source, from_chunk)`: consecutive chunks of one source. */
class ProjectReadTool(
    private val corpus: ProjectCorpus,
    private val defaultCount: Int = 3,
    private val maxCount: Int = 6,
    /** Shared with [ProjectSearchTool]: chunks shown here count as seen for later searches. */
    private val seenKeys: MutableSet<Pair<Long, Int>> = mutableSetOf()
) : AgentTool {

    override val name: String = "project_read"

    override val description: String =
        "讀取一份講義的連續片段（從某一塊開始）。搜尋結果已含片段全文；" +
            "只在結果被截斷、或需要緊鄰的前後文時才用它。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp(
                "source_id",
                SchemaNode.Num(integer = true),
                "講義的 source id，搜尋結果裡會標。"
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

    /** source / id / start / count 這些常見別名都收斂到 schema 的欄位名。 */
    override fun normalizeInput(input: JsonValue): JsonValue = normalizeArgs(
        input,
        mapOf(
            "source_id" to listOf("source", "id", "sourceId", "source_id"),
            "from_chunk" to listOf("from", "start", "start_chunk", "chunk", "offset"),
            "count" to listOf("n", "chunks", "num_chunks", "how_many")
        )
    )

    override suspend fun run(input: JsonValue): ToolResult {
        val args = normalizeInput(input)
        val sourceId = args.field("source_id")?.asNumber?.toLong()
            ?: return ToolResult(false, "project_read 需要 source_id（整數）")
        val from = (args.field("from_chunk")?.asNumber?.toInt() ?: 0).coerceAtLeast(0)
        val count = (args.field("count")?.asNumber?.toInt() ?: defaultCount)
            .coerceIn(1, maxCount)
        val passages = try {
            corpus.read(sourceId, from, count)
        } catch (e: Throwable) {
            return ToolResult(false, "讀取失敗：${e.message ?: e::class.simpleName}")
        }
        if (passages.isEmpty()) {
            return ToolResult(
                false,
                "source $sourceId 找不到內容（可能已刪除，或 from_chunk=$from 超出範圍）"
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
        val included = passagesThatFit(passages)
        included.forEach { seenKeys.add(it.sourceId to it.chunkIndex) }
        val observation = buildString {
            appendLine(header)
            append(passagesObservation(passages))
        }.trimEnd()
        return ToolResult(
            ok = true,
            summary = summary,
            data = passagesToJson(passages),
            observation = observation
        )
    }
}

/** `project_list()`: what is in this project, so the model can plan before searching. */
class ProjectListTool(private val corpus: ProjectCorpus) : AgentTool {

    override val name: String = "project_list"

    override val description: String = "列出這個專案裡有哪些講義（書名、頁數、字數、source id）。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(emptyList())

    override suspend fun run(input: JsonValue): ToolResult {
        val sources = try {
            corpus.sources()
        } catch (e: Throwable) {
            return ToolResult(false, "讀取講義清單失敗：${e.message ?: e::class.simpleName}")
        }
        if (sources.isEmpty()) {
            return ToolResult(true, "這個專案還沒有上傳任何講義")
        }
        val summary = buildString {
            appendLine("專案裡有 ${sources.size} 份講義：")
            sources.forEach { source ->
                appendLine(
                    "- ${cleanProjectTitle(source.title)}（source ${source.id}, ${source.kind}, " +
                        "${source.pageCount} 頁, ${source.charCount} 字）"
                )
            }
        }.trimEnd()
        val data = JsonValue.Obj(
            mapOf("sources" to JsonValue.Arr(sources.map { source ->
                JsonValue.Obj(
                    mapOf(
                        "source" to JsonValue.Num(source.id.toDouble()),
                        "title" to JsonValue.Str(cleanProjectTitle(source.title)),
                        "kind" to JsonValue.Str(source.kind),
                        "pages" to JsonValue.Num(source.pageCount.toDouble()),
                        "chars" to JsonValue.Num(source.charCount.toDouble())
                    )
                )
            }))
        )
        return ToolResult(ok = true, summary = summary, data = data)
    }
}

/**
 * The standard read-only tool set for a project.
 *
 * Order matters only for the prompt: list, then search, then read.
 */
fun projectReadTools(corpus: ProjectCorpus): List<AgentTool> {
    // 搜尋與讀取共用同一份已看過的段落鍵：讀過的片段，之後搜尋不再當新發現重送。
    val seenKeys = mutableSetOf<Pair<Long, Int>>()
    return listOf(
        ProjectListTool(corpus),
        ProjectSearchTool(corpus, seenKeys = seenKeys),
        ProjectReadTool(corpus, seenKeys = seenKeys)
    )
}
