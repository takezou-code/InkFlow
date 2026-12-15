package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The write tools: what they record, and what they tell the model instead. */
class WriteToolsTest {

    private class RecordingSink(
        private val rejectWith: String? = null
    ) : EditProposalSink {
        val proposals = mutableListOf<List<ProposedEdit>>()
        override suspend fun propose(edits: List<ProposedEdit>): String? {
            proposals += edits
            return rejectWith
        }
    }

    private class RecordingDocSink(private val rejectWith: String? = null) : FlowDocSink {
        val offered = mutableListOf<NewFlowDoc>()
        override suspend fun offer(doc: NewFlowDoc): String? {
            offered += doc
            return rejectWith
        }
    }

    private fun input(json: String): JsonValue = assertNotNull(Json.parse(json))

    @Test
    fun `propose_edit 記下每一處並說明尚未寫入`() = runTest {
        val sink = RecordingSink()
        val result = ProposeEditTool(sink).run(
            input(
                """{"edits":[
                    {"search":"電容儲存電荷。","replace":"電容儲存電荷（單位法拉）。"},
                    {"search":"舊段落","replace":""}
                ]}"""
            )
        )

        assertTrue(result.ok)
        assertEquals(1, sink.proposals.size)
        assertEquals(2, sink.proposals.first().size)
        assertEquals("電容儲存電荷。", sink.proposals.first()[0].search)
        assertEquals("", sink.proposals.first()[1].replace)
        assertTrue(result.summary.contains("尚未寫入"), result.summary)
    }

    @Test
    fun `propose_edit 拒絕空的 edits`() = runTest {
        val sink = RecordingSink()
        val result = ProposeEditTool(sink).run(input("""{"edits":[]}"""))

        assertFalse(result.ok)
        assertTrue(sink.proposals.isEmpty())
        assertTrue(result.summary.contains("至少要有一處"), result.summary)
    }

    @Test
    fun `propose_edit 把 sink 的拒絕原樣交回模型`() = runTest {
        val failure = "第 1 處的 SEARCH 在文件裡找不到，請逐字複製"
        val result = ProposeEditTool(RecordingSink(failure)).run(
            input("""{"edits":[{"search":"不存在","replace":"x"}]}""")
        )

        assertFalse(result.ok)
        assertEquals(failure, result.summary)
    }

    @Test
    fun `propose_edit 擋下超過上限的處數`() = runTest {
        val edits = (1..9).joinToString(",") { """{"search":"s$it","replace":"r$it"}""" }
        val result = ProposeEditTool(RecordingSink()).run(input("""{"edits":[$edits]}"""))

        assertFalse(result.ok)
        assertTrue(result.summary.contains("最多 8 處"), result.summary)
    }

    @Test
    fun `create_flow_doc 記下標題與內容並說明尚未建立`() = runTest {
        val sink = RecordingDocSink()
        val result = CreateFlowDocTool(sink).run(
            input("""{"title":" 電容重點 ","markdown":"# 電容\n\n- 電壓不能突變"}""")
        )

        assertTrue(result.ok)
        assertEquals(1, sink.offered.size)
        assertEquals("電容重點", sink.offered.first().title)
        assertTrue(sink.offered.first().markdown.contains("# 電容"))
        assertTrue(result.summary.contains("尚未建立"), result.summary)
    }

    @Test
    fun `create_flow_doc 拒絕空白標題或內容`() = runTest {
        val sink = RecordingDocSink()
        val tool = CreateFlowDocTool(sink)

        assertFalse(tool.run(input("""{"title":"  ","markdown":"x"}""")).ok)
        assertFalse(tool.run(input("""{"title":"t","markdown":"  "}""")).ok)
        assertTrue(sink.offered.isEmpty())
    }

    @Test
    fun `create_flow_doc 摘要說明尚未建立`() = runTest {
        val result = CreateFlowDocTool(RecordingDocSink()).run(
            input("""{"title":"大綱","markdown":"# 大綱"}""")
        )
        assertTrue(result.ok)
        // 沒有 data：迴圈只送 summary 或 data 其中一份，寫入工具必須把「還沒寫」放在 summary。
        assertTrue(result.summary.contains("尚未建立"), result.summary)
        assertNull(result.data)
    }
}
