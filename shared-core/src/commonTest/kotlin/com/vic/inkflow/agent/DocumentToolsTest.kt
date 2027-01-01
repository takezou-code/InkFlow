package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** `read_current_document`: the agent paging through the file the user is writing. */
class DocumentToolsTest {

    private val text = (1..200).joinToString("") { it.toString().padStart(3, '0') + "," }

    private fun document(title: String = "我的筆記") = OpenDocument(title, text.length) { offset, length ->
        text.substring(offset, (offset + length).coerceAtMost(text.length))
    }

    private fun input(json: String): JsonValue = assertNotNull(Json.parse(json))

    @Test
    fun `reads the requested slice and reports the range`() = runTest {
        val tool = ReadCurrentDocumentTool(document())
        val result = tool.run(input("""{"offset":10,"length":20}"""))

        assertTrue(result.ok, result.summary)
        assertTrue(result.summary.contains(text.substring(10, 30)), result.summary)
        assertTrue(result.summary.contains("10–30"), result.summary)
        assertTrue(result.summary.contains("全長 ${text.length}"), result.summary)
    }

    @Test
    fun `length is clamped to the tool maximum`() = runTest {
        val seen = mutableListOf<Pair<Int, Int>>()
        val tool = ReadCurrentDocumentTool(
            OpenDocument("t", text.length) { offset, length ->
                seen += offset to length
                text.substring(offset, (offset + length).coerceAtMost(text.length))
            },
            defaultLength = 100,
            maxLength = 50
        )
        tool.run(input("""{"offset":0,"length":9999}"""))
        tool.run(input("""{"offset":0,"length":0}"""))
        tool.run(input("""{"offset":0}"""))

        assertEquals(listOf(0 to 50, 0 to 1, 0 to 50), seen)
    }

    @Test
    fun `offset past the end is a clear failure`() = runTest {
        val result = ReadCurrentDocumentTool(document()).run(
            input("""{"offset":${text.length + 5}}""")
        )

        assertFalse(result.ok)
        assertTrue(result.summary.contains("超出"), result.summary)
    }

    @Test
    fun `empty document says so instead of returning nothing`() = runTest {
        val tool = ReadCurrentDocumentTool(OpenDocument("空", 0) { _, _ -> "" })
        val result = tool.run(input("""{"offset":0}"""))

        assertFalse(result.ok)
        assertTrue(result.summary.contains("空的"), result.summary)
    }

    @Test
    fun `no structured copy is returned`() = runTest {
        val result = ReadCurrentDocumentTool(document()).run(input("""{"offset":0,"length":10}"""))

        // The loop sends either summary or data; sending both would duplicate the text.
        assertTrue(result.ok)
        assertEquals(null, result.data)
    }

    @Test
    fun `write tools gain paging only when a document is supplied`() {
        val sink = EditProposalSink { null }
        val docs = FlowDocSink { null }

        val without = projectWriteTools(sink, docs)
        val with = projectWriteTools(sink, docs, document())

        assertEquals(listOf("propose_edit", "create_flow_doc"), without.map { it.name })
        assertEquals(
            listOf("propose_edit", "create_flow_doc", "read_current_document"),
            with.map { it.name }
        )
    }
}
