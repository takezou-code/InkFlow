package com.vic.inkflow.agent

import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.field
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp

/**
 * The document the user is writing, as something the agent can page through.
 *
 * Why a separate surface instead of putting the whole document in the goal:
 * a long document does not fit in a local model's context, and silently
 * truncating it means the agent quotes from text it never saw. The goal
 * carries an excerpt with the omission marked; this tool is how the agent
 * reads the rest, one range at a time, before proposing an edit there.
 */
class OpenDocument(
    val title: String,
    val length: Int,
    /** Returns at most [length] characters starting at [offset]. */
    val read: suspend (offset: Int, length: Int) -> String
)

/**
 * `read_current_document(offset, length)`: read a slice of the open document.
 *
 * It deliberately returns its text in the summary only (no structured copy):
 * the loop feeds either the summary or the data to the model, and sending both
 * would put the same page in the prompt twice.
 */
class ReadCurrentDocumentTool(
    private val document: OpenDocument,
    private val defaultLength: Int = 4_000,
    private val maxLength: Int = 8_000
) : AgentTool {

    override val name: String = "read_current_document"

    override val description: String =
        "讀取使用者正在編輯的這份文件的一段（依字元位移）。附上的文件節錄若標示「中間省略」，就用它讀被省略的部分；" +
            "要改某一處之前，先用它確認原文，SEARCH 才能逐字正確。"

    override val inputSchema: SchemaNode = SchemaNode.Obj(
        listOf(
            SchemaProp("offset", SchemaNode.Num(integer = true), "從第幾個字元開始（0 起算）。"),
            SchemaProp(
                "length",
                SchemaNode.Num(integer = true),
                "讀幾個字元（預設 $defaultLength，上限 $maxLength）。",
                required = false
            )
        )
    )

    /** start / from / count 這些別名收斂到 offset／length。 */
    override fun normalizeInput(input: JsonValue): JsonValue = normalizeArgs(
        input,
        mapOf(
            "offset" to listOf("start", "from", "position", "at"),
            "length" to listOf("count", "size", "limit", "chars", "len")
        )
    )

    override suspend fun run(input: JsonValue): ToolResult {
        if (document.length <= 0) {
            return ToolResult(false, "目前文件是空的（沒有內容可讀）")
        }
        val args = normalizeInput(input)
        val offset = (args.field("offset")?.asNumber?.toInt() ?: 0)
            .coerceIn(0, document.length)
        if (offset >= document.length) {
            return ToolResult(
                false,
                "offset $offset 超出文件長度 ${document.length}；最後一個字元在 ${document.length - 1}"
            )
        }
        val length = (args.field("length")?.asNumber?.toInt() ?: defaultLength)
            .coerceIn(1, maxLength)
        val text = try {
            document.read(offset, length)
        } catch (e: Throwable) {
            return ToolResult(false, "讀取文件失敗：${e.message ?: e::class.simpleName}")
        }
        if (text.isEmpty()) {
            return ToolResult(false, "offset $offset 之後沒有內容")
        }
        val end = offset + text.length
        return ToolResult(
            ok = true,
            summary = "《${document.title}》第 $offset–$end 字（全長 ${document.length}）：\n$text"
        )
    }
}
