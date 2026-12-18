package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import com.vic.inkflow.json.field
import com.vic.inkflow.json.stringField
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp

/** Field names models use for the text to find (the first match wins). */
private val SEARCH_KEYS = listOf("search", "old", "old_text", "original", "find", "原文")

/** Field names models use for the new text (the first match wins). */
private val REPLACE_KEYS = listOf("replace", "new", "new_text", "content", "replacement", "新內容", "內容")

/**
 * The project tools that change something: propose an edit to the open
 * document, or draft a new Flow document in the project folder.
 *
 * Why they only *propose*
 * -----------------------
 * A model that writes straight into the user's document is a model whose
 * mistakes the user only sees afterwards. These two tools hand the app a
 * finished proposal; the app shows the same confirm cards it already shows
 * for a chat reply (per-block diff for edits, title + preview for a new
 * document), and the write happens only when the user taps.
 *
 * The agent still gets told what it proposed, so it can answer "I proposed
 * three changes" truthfully. What it cannot claim is that the change landed —
 * the tool result says the user has to confirm.
 *
 * Everything here is pure Kotlin with a sink interface, so both the tablet and
 * the desktop can implement the recording side and the tests use a fake.
 */

/** One search/replace block, exactly what the diff card works with. */
data class ProposedEdit(val search: String, val replace: String)

/** A new document the agent wants created in the project folder. */
data class NewFlowDoc(val title: String, val markdown: String)

/**
 * Records proposed edits for the current run.
 *
 * Returns `null` when the proposal was accepted, or a message for the model
 * when it was not (the quote does not occur in the document, the same place
 * was proposed twice, …). A rejected proposal must not be shown to the user.
 */
fun interface EditProposalSink {
    suspend fun propose(edits: List<ProposedEdit>): String?
}

/** Records a new-document draft. Same contract as [EditProposalSink]. */
fun interface FlowDocSink {
    suspend fun offer(doc: NewFlowDoc): String?
}

/**
 * `propose_edit(edits)`: the agent's way to change the open document.
 *
 * The description spends its words on the one thing that makes or breaks the
 * feature: SEARCH has to be copied from the document text, character for
 * character. A model that paraphrases the quote gets a precise error back and
 * one more turn to fix it, which is cheaper than a fuzzy match on the wrong
 * paragraph.
 */
class ProposeEditTool(
    private val sink: EditProposalSink,
    private val maxEdits: Int = 8,
    private val maxReplaceChars: Int = 40_000
) : AgentTool {

    override val name: String = "propose_edit"

    override val description: String =
        "提出修改目前這份文件（畫面左邊的文件）的提案。每一處用一段 SEARCH（逐字複製文件原文，只出現一次）" +
            "與 REPLACE（新內容，留空代表刪除）表示。提案不會立刻寫入，使用者會在對話下方逐段確認。" +
            "要新增內容時，SEARCH 放相鄰原文，REPLACE 保留原文再接新內容。文件目前是空的時，用單一處 search 留空字串、" +
            "replace 放整份 Markdown。一次最多 $maxEdits 處；所有修改放在同一個呼叫裡，整輪只呼叫一次，成功後不要再重提。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp(
                "edits",
                SchemaNode.Arr(
                    SchemaNode.Obj(
                        listOf(
                            SchemaProp("search", SchemaNode.Str(), "逐字複製的文件原文，只出現一次。"),
                            SchemaProp("replace", SchemaNode.Str(), "取代後的新內容；空字串代表刪除。")
                        )
                    )
                ),
                "要改的每一處，依文件順序排列。"
            )
        )
    )

    /**
     * The call shape, spelled out. A model that gets the wrapper wrong gets
     * this exact line instead of "value.edits: missing required field".
     */
    override val argumentHint: String =
        "呼叫格式：{\"edits\":[{\"search\":\"文件原文（逐字複製）\",\"replace\":\"新內容\"}]}；" +
            "文件是空的時 search 用空字串 \"\"。"

    /**
     * Accepts the shapes models actually send.
     *
     * Observed in the wild: a bare `{"search":…,"replace":…}` (no wrapper),
     * `{"edits":{…}}` (object instead of array), and `old`/`new` instead of
     * `search`/`replace`. All of those are one keystroke away from the
     * canonical shape, so they are repaired instead of rejected; a rejected
     * call costs the model a whole turn and, with a strict schema, produced
     * a message it could not act on.
     */
    override fun normalizeInput(input: JsonValue): JsonValue {
        val obj = input.asObject ?: return input
        val rawEdits: List<JsonValue> = when (val edits = obj["edits"]) {
            is JsonValue.Arr -> edits.asArray.orEmpty()
            is JsonValue.Obj -> listOf(edits)
            is JsonValue.Str -> {
                val parsed = runCatching { Json.parse(edits.asString.orEmpty()) }.getOrNull()
                when (parsed) {
                    is JsonValue.Arr -> parsed.asArray.orEmpty()
                    is JsonValue.Obj -> listOf(parsed)
                    else -> emptyList()
                }
            }
            else -> emptyList()
        }
        val candidates = if (rawEdits.isEmpty()) {
            val single = obj["edit"] ?: obj["change"]
            when {
                single is JsonValue.Obj -> listOf(single)
                obj.keys.any { it in SEARCH_KEYS || it in REPLACE_KEYS } -> listOf(JsonValue.Obj(obj))
                else -> emptyList()
            }
        } else {
            rawEdits
        }
        val normalized = candidates.mapNotNull { item ->
            val fields = item.asObject ?: return@mapNotNull null
            val search = SEARCH_KEYS.firstNotNullOfOrNull { key -> fields[key]?.asString }
            val replace = REPLACE_KEYS.firstNotNullOfOrNull { key -> fields[key]?.asString }
            if (search == null && replace == null) {
                null
            } else {
                JsonValue.Obj(
                    mapOf(
                        "search" to JsonValue.Str(search.orEmpty()),
                        "replace" to JsonValue.Str(replace.orEmpty())
                    )
                )
            }
        }
        if (normalized.isEmpty()) return input
        return JsonValue.Obj(mapOf("edits" to JsonValue.Arr(normalized)))
    }

    override suspend fun run(input: JsonValue): ToolResult {
        val args = normalizeInput(input)
        val raw = args.field("edits")?.asArray
            ?: return ToolResult(false, "propose_edit 需要 edits 陣列（呼叫格式：{\"edits\":[{\"search\":…,\"replace\":…}]}）")
        val edits = raw.mapNotNull { item ->
            val obj = item.asObject ?: return@mapNotNull null
            val search = obj["search"]?.asString.orEmpty()
            val replace = obj["replace"]?.asString.orEmpty()
            if (search.isBlank() && replace.isBlank()) null else ProposedEdit(search, replace)
        }
        if (edits.isEmpty()) {
            return ToolResult(false, "propose_edit 的 edits 是空的：至少要有一處 search／replace")
        }
        if (edits.size > maxEdits) {
            return ToolResult(false, "一次最多 $maxEdits 處（收到 ${edits.size} 處）；請挑最重要的先改")
        }
        val replaceChars = edits.sumOf { it.replace.length }
        if (replaceChars > maxReplaceChars) {
            return ToolResult(
                false,
                "取代內容共 $replaceChars 字，超過單次上限 $maxReplaceChars 字；請分成幾次"
            )
        }
        val failure = try {
            sink.propose(edits)
        } catch (e: Throwable) {
            "記錄提案失敗：${e.message ?: e::class.simpleName}"
        }
        if (failure != null) return ToolResult(false, failure)
        return ToolResult(
            ok = true,
            summary = "已提出 ${edits.size} 處修改，等使用者在對話下方確認後才會寫入（尚未寫入）。"
        )
    }
}

/**
 * `create_flow_doc(title, markdown)`: draft a new Flow document.
 *
 * Same rule as [ProposeEditTool]: the tool only offers the draft. Creating a
 * document is a visible action in the user's library, so it waits for a tap.
 */
class CreateFlowDocTool(
    private val sink: FlowDocSink,
    private val maxTitleChars: Int = 80,
    private val maxMarkdownChars: Int = 60_000
) : AgentTool {

    override val name: String = "create_flow_doc"

    override val description: String =
        "在這個專案資料夾裡建立一份新的 Flow 文件（Markdown）。用於把整理好的內容變成獨立文件；" +
            "不要在只是回答問題時使用。新文件不會立刻建立，使用者會在對話下方確認。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp("title", SchemaNode.Str(), "文件名稱，短而具體。"),
            SchemaProp("markdown", SchemaNode.Str(), "文件內容（Markdown，繁體中文）。")
        )
    )

    /** name / content / text 這些別名收斂到 title／markdown。 */
    override fun normalizeInput(input: JsonValue): JsonValue = normalizeArgs(
        input,
        mapOf(
            "title" to listOf("name", "document_title", "doc_title"),
            "markdown" to listOf("content", "text", "body", "md")
        )
    )

    override suspend fun run(input: JsonValue): ToolResult {
        val args = normalizeInput(input)
        val title = args.stringField("title")?.trim().orEmpty()
        val markdown = args.stringField("markdown").orEmpty()
        if (title.isEmpty()) return ToolResult(false, "create_flow_doc 需要非空的 title")
        if (title.length > maxTitleChars) {
            return ToolResult(false, "title 太長（${title.length} 字，上限 $maxTitleChars）")
        }
        if (markdown.isBlank()) return ToolResult(false, "create_flow_doc 需要非空的 markdown 內容")
        if (markdown.length > maxMarkdownChars) {
            return ToolResult(
                false,
                "內容 ${markdown.length} 字超過單次上限 $maxMarkdownChars 字；請先建立大綱再分段"
            )
        }
        val failure = try {
            sink.offer(NewFlowDoc(title, markdown))
        } catch (e: Throwable) {
            "記錄新文件失敗：${e.message ?: e::class.simpleName}"
        }
        if (failure != null) return ToolResult(false, failure)
        return ToolResult(
            ok = true,
            summary = "已提出新文件《$title》，等使用者確認後才會建立（尚未建立）。"
        )
    }
}

/**
 * The tools that act on the open document and its project.
 *
 * Callers add these only when a document is open, because both write tools act
 * on that document or on its folder. When [openDocument] is supplied the set
 * also gains paging read access, so the agent can check text the excerpt left
 * out instead of guessing at a quote.
 */
fun projectWriteTools(
    editSink: EditProposalSink,
    docSink: FlowDocSink,
    openDocument: OpenDocument? = null
): List<AgentTool> = buildList {
    add(ProposeEditTool(editSink))
    add(CreateFlowDocTool(docSink))
    if (openDocument != null) add(ReadCurrentDocumentTool(openDocument))
}
