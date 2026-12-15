package com.vic.inkflow.agent

import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asNumber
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
        return "《$title》$pages"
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

/** `project_search(query)`: the top passages for a query. */
class ProjectSearchTool(
    private val corpus: ProjectCorpus,
    private val defaultLimit: Int = 6
) : AgentTool {

    override val name: String = "project_search"

    override val description: String =
        "搜尋這個專案裡的上傳講義，回傳最相關的片段（含書名、頁碼、source id）。" +
            "一次可給 2–3 個同義說法（queries），比只搜一種用詞更容易找到。" +
            "先搜尋再回答；找不到時換更短的詞再試。"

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
                "最多幾段（1-12，預設 $defaultLimit）。",
                required = false
            )
        )
    )

    override suspend fun run(input: JsonValue): ToolResult {
        val queries = buildList {
            input.stringField("query")?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            input.field("queries")?.asArray?.forEach { item ->
                item.asString?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            }
        }.distinct().take(MAX_QUERIES)
        if (queries.isEmpty()) {
            return ToolResult(false, "project_search 需要一個非空的 query（或 queries 陣列）")
        }
        val limit = (input.field("limit")?.asNumber?.toInt() ?: defaultLimit).coerceIn(1, 12)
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
        val summary = buildString {
            appendLine("「${queries.joinToString("／")}」找到 ${hits.size} 段：")
            hits.forEach { hit ->
                appendLine("- ${hit.labeled()}")
                appendLine("  ${hit.snippet()}")
            }
        }.trimEnd()
        return ToolResult(ok = true, summary = summary, data = passagesToJson(hits))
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
    private val maxCount: Int = 6
) : AgentTool {

    override val name: String = "project_read"

    override val description: String =
        "讀取一份講義的連續片段（從某一塊開始）。需要上下文、或引用時要找原句就用它。"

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

    override suspend fun run(input: JsonValue): ToolResult {
        val sourceId = input.field("source_id")?.asNumber?.toLong()
            ?: return ToolResult(false, "project_read 需要 source_id（整數）")
        val from = (input.field("from_chunk")?.asNumber?.toInt() ?: 0).coerceAtLeast(0)
        val count = (input.field("count")?.asNumber?.toInt() ?: defaultCount)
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
        val summary = buildString {
            appendLine("讀到 ${passages.size} 段：")
            passages.forEach { passage ->
                appendLine("- ${passage.labeled()}")
                appendLine("  ${passage.snippet(400)}")
            }
        }.trimEnd()
        return ToolResult(ok = true, summary = summary, data = passagesToJson(passages))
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
                    "- ${source.title}（source ${source.id}, ${source.kind}, " +
                        "${source.pageCount} 頁, ${source.charCount} 字）"
                )
            }
        }.trimEnd()
        val data = JsonValue.Obj(
            mapOf("sources" to JsonValue.Arr(sources.map { source ->
                JsonValue.Obj(
                    mapOf(
                        "source" to JsonValue.Num(source.id.toDouble()),
                        "title" to JsonValue.Str(source.title),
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
fun projectReadTools(corpus: ProjectCorpus): List<AgentTool> = listOf(
    ProjectListTool(corpus),
    ProjectSearchTool(corpus),
    ProjectReadTool(corpus)
)
