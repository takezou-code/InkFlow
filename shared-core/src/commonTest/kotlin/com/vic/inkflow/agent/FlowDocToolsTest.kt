package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The read-only Flow-note tools: what the model sees and what it must not do. */
class FlowDocToolsTest {

    private class FakeCorpus(
        private val docList: List<FlowDocInfo> = emptyList(),
        private val hitsByQuery: Map<String, List<FlowDocPassage>> = emptyMap(),
        private val chunksByDoc: Map<String, List<FlowDocPassage>> = emptyMap(),
        private val failing: Boolean = false
    ) : FlowDocCorpus {

        val searchCalls = mutableListOf<Pair<String, Int>>()
        val readCalls = mutableListOf<Triple<String, Int, Int>>()

        override suspend fun docs(): List<FlowDocInfo> {
            if (failing) error("db closed")
            return docList
        }

        override suspend fun search(query: String, limit: Int): List<FlowDocPassage> {
            searchCalls += query to limit
            if (failing) error("db closed")
            return (hitsByQuery[query] ?: emptyList()).take(limit)
        }

        override suspend fun read(docId: String, fromChunk: Int, count: Int): List<FlowDocPassage> {
            readCalls += Triple(docId, fromChunk, count)
            if (failing) error("db closed")
            return (chunksByDoc[docId] ?: emptyList())
                .filter { it.chunkIndex >= fromChunk }
                .take(count)
        }
    }

    private val note = FlowDocPassage(
        docId = "doc-notes",
        title = "期中心得",
        chunkIndex = 2,
        heading = "第三章 電容",
        text = "  電容的電壓\n不能突變，電流可以突變。 ",
        score = 1.2
    )

    private val info = FlowDocInfo(
        id = "doc-notes",
        title = "期中心得",
        charCount = 1_234,
        updatedAt = 1_700_000_000_000
    )

    private fun input(json: String): JsonValue = assertNotNull(Json.parse(json))

    private fun JsonValue.rows(): List<Map<String, JsonValue>> =
        this.asObject!!["results"]!!.asArray!!.map { it.asObject!! }

    @Test
    fun `flowDocReadTools 回傳 list search read 三支工具`() {
        val tools = flowDocReadTools(FakeCorpus())
        assertEquals(listOf("flow_doc_list", "flow_doc_search", "flow_doc_read"), tools.map { it.name })
        assertTrue(tools[0].description.contains("唯讀"))
        assertTrue(tools[1].description.contains("project_search"))
    }

    @Test
    fun `citation 只有書名沒有頁碼`() {
        assertEquals("《期中心得》", note.citation())
        assertTrue(note.labeled().contains("doc doc-notes"))
        assertTrue(note.labeled().contains("chunk 2"))
    }

    @Test
    fun `list 空專案明說沒有其他筆記`() = runTest {
        val result = FlowDocListTool(FakeCorpus()).run(input("{}"))
        assertTrue(result.ok)
        assertTrue(result.summary.contains("沒有其他"))
        assertNull(result.data)
    }

    @Test
    fun `list 列出其他筆記的標題字數與 doc id`() = runTest {
        val result = FlowDocListTool(FakeCorpus(docList = listOf(info))).run(input("{}"))
        assertTrue(result.ok)
        assertTrue(result.summary.contains("《期中心得》"))
        assertTrue(result.summary.contains("1234"))
        assertTrue(result.summary.contains("doc-notes"))
        assertNotNull(result.data)
    }

    @Test
    fun `search 合併多個說法去重並取最高分`() = runTest {
        val corpus = FakeCorpus(
            hitsByQuery = mapOf(
                "電容" to listOf(note.copy(score = 0.9)),
                "capacitor" to listOf(
                    note.copy(score = 1.5),
                    note.copy(chunkIndex = 4, text = "另一段", score = 0.3)
                )
            )
        )
        val result = FlowDocSearchTool(corpus).run(input("""{"queries":["電容","capacitor"]}"""))
        assertTrue(result.ok)
        val rows = result.data!!.rows()
        assertEquals(2, rows.size)
        assertEquals(2.0, rows[0]["chunk"]!!.asNumber!!, 0.001)
        assertEquals(4.0, rows[1]["chunk"]!!.asNumber!!, 0.001)
        assertEquals("doc-notes", rows[0]["doc_id"]!!.asString)
    }

    @Test
    fun `search limit 被夾在 1 到 8`() = runTest {
        val corpus = FakeCorpus(hitsByQuery = mapOf("a" to listOf(note)))
        val tool = FlowDocSearchTool(corpus)
        tool.run(input("""{"query":"a","limit":50}"""))
        tool.run(input("""{"query":"a","limit":0}"""))
        tool.run(input("""{"query":"a","limit":-3}"""))
        assertEquals(listOf("a" to 8, "a" to 1, "a" to 1), corpus.searchCalls)
    }

    @Test
    fun `search 重搜已看過的段落說已看過而不是找不到`() = runTest {
        val corpus = FakeCorpus(hitsByQuery = mapOf("電容" to listOf(note), "capacitor" to listOf(note)))
        val tool = FlowDocSearchTool(corpus)
        val first = tool.run(input("""{"query":"電容"}"""))
        val second = tool.run(input("""{"query":"capacitor"}"""))
        assertTrue(first.ok)
        assertTrue(first.observation.orEmpty().contains("電容的電壓"))
        assertTrue(second.ok)
        assertTrue(second.summary.contains("已看過"), second.summary)
        assertNull(second.data)
    }

    @Test
    fun `search 找不到與空白查詢`() = runTest {
        val empty = FlowDocSearchTool(FakeCorpus()).run(input("""{"query":"量子力學"}"""))
        assertTrue(empty.ok)
        assertTrue(empty.summary.contains("找不到"))
        val blank = FlowDocSearchTool(FakeCorpus()).run(input("""{"query":"  "}"""))
        assertFalse(blank.ok)
    }

    @Test
    fun `read 接受 doc 別名並從 from_chunk 讀連續片段`() = runTest {
        val chunks = (0..4).map { i -> note.copy(chunkIndex = i, text = "第${i}段") }
        val corpus = FakeCorpus(chunksByDoc = mapOf("doc-notes" to chunks))
        val result = FlowDocReadTool(corpus).run(input("""{"doc":"doc-notes","from_chunk":2,"count":2}"""))
        assertTrue(result.ok)
        assertEquals(listOf(Triple("doc-notes", 2, 2)), corpus.readCalls)
        val rows = result.data!!.rows()
        assertEquals(listOf(2.0, 3.0), rows.map { it["chunk"]!!.asNumber!! })
    }

    @Test
    fun `read 缺少 doc_id 或讀不到內容回失敗`() = runTest {
        val missing = FlowDocReadTool(FakeCorpus()).run(input("""{"from_chunk":0}"""))
        assertFalse(missing.ok)
        val empty = FlowDocReadTool(FakeCorpus()).run(input("""{"doc_id":"gone"}"""))
        assertFalse(empty.ok)
        assertTrue(empty.summary.contains("gone"))
    }

    @Test
    fun `corpus 例外變成失敗結果而不是崩掉`() = runTest {
        val failing = FakeCorpus(failing = true)
        assertFalse(FlowDocListTool(failing).run(input("{}")).ok)
        assertFalse(FlowDocSearchTool(failing).run(input("""{"query":"a"}""")).ok)
        assertFalse(FlowDocReadTool(failing).run(input("""{"doc_id":"d"}""")).ok)
    }

    @Test
    fun `引用尾巴只列真的看過的筆記且最多五條`() {
        val seen = listOf(
            note,
            note.copy(docId = "doc-2", title = "第二篇", chunkIndex = 0),
            note.copy(docId = "doc-3", title = "第三篇", chunkIndex = 0)
        )
        val inline = compactCitedDocLines("比較《第二篇》與《期中心得》的差別。", seen)
        assertEquals(listOf("《第二篇》", "《期中心得》"), inline)
        val invented = compactCitedDocLines("根據《沒讀過的》", seen)
        assertEquals(listOf("《期中心得》", "《第二篇》", "《第三篇》"), invented)
        val many = (1..7).map { note.copy(docId = "d$it", title = "筆記$it") }
        assertEquals(5, compactCitedDocLines("", many).size)
        assertTrue(compactCitedDocLines("", emptyList()).isEmpty())
    }
}
