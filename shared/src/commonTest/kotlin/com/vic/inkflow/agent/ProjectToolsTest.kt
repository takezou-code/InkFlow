package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The project tools: what the model sees, and what it is told when it asks wrong. */
class ProjectToolsTest {

    private class FakeCorpus(
        private val sourceList: List<ProjectSourceInfo> = emptyList(),
        private val hits: List<ProjectPassage> = emptyList(),
        private val chunks: List<ProjectPassage> = emptyList(),
        private val failing: Boolean = false
    ) : ProjectCorpus {

        val searchCalls = mutableListOf<Pair<String, Int>>()
        val readCalls = mutableListOf<Triple<Long, Int, Int>>()

        override suspend fun sources(): List<ProjectSourceInfo> {
            if (failing) error("db closed")
            return sourceList
        }

        override suspend fun search(query: String, limit: Int): List<ProjectPassage> {
            searchCalls += query to limit
            if (failing) error("db closed")
            return hits.take(limit)
        }

        override suspend fun read(sourceId: Long, fromChunk: Int, count: Int): List<ProjectPassage> {
            readCalls += Triple(sourceId, fromChunk, count)
            if (failing) error("db closed")
            return chunks.filter { it.sourceId == sourceId }.drop(fromChunk).take(count)
        }
    }

    private val capacitance = ProjectPassage(
        sourceId = 7,
        title = "電子學",
        chunkIndex = 3,
        pageStart = 12,
        pageEnd = 13,
        heading = "第三章 電容",
        text = "  電容的電壓\n不能突變，電流可以突變。 ",
        score = 1.2
    )

    private fun input(json: String): JsonValue = assertNotNull(Json.parse(json))

    @Test
    fun `citation 使用書名與頁碼`() {
        assertEquals("《電子學》 p.12-13", capacitance.citation())
        assertEquals(
            "《講義》 p.5",
            capacitance.copy(title = "講義", pageStart = 5, pageEnd = 5).citation()
        )
    }

    @Test
    fun `citation 沒有頁碼時不加 p`() {
        assertEquals(
            "《未標頁》",
            capacitance.copy(title = "未標頁", pageStart = 0, pageEnd = 0).citation()
        )
    }

    @Test
    fun `snippet 壓掉空白並截斷`() {
        assertEquals(
            "電容的電壓 不能突變，電流可以突變。",
            capacitance.snippet()
        )
        val long = capacitance.copy(text = "字".repeat(300))
        val snippet = long.snippet(50)
        assertEquals(51, snippet.length) // 50 字 + 省略號
        assertTrue(snippet.endsWith("…"))
    }

    @Test
    fun `search 摘要帶書名頁碼與 ids`() = runTest {
        val corpus = FakeCorpus(hits = listOf(capacitance))
        val result = ProjectSearchTool(corpus).run(input("""{"query":"電容"}"""))

        assertTrue(result.ok)
        assertTrue(result.summary.contains("電子學"), result.summary)
        assertTrue(result.summary.contains("p.12-13"), result.summary)
        assertTrue(result.summary.contains("source 7"), result.summary)
        assertTrue(result.summary.contains("chunk 3"), result.summary)
        assertNotNull(result.data)
    }

    @Test
    fun `search limit 被夾在 1 到 12`() = runTest {
        val corpus = FakeCorpus(hits = listOf(capacitance))
        val tool = ProjectSearchTool(corpus)

        tool.run(input("""{"query":"a","limit":50}"""))
        tool.run(input("""{"query":"a","limit":0}"""))
        tool.run(input("""{"query":"a","limit":-3}"""))

        assertEquals(listOf("a" to 12, "a" to 1, "a" to 1), corpus.searchCalls)
    }

    @Test
    fun `search 空 query 不打 corpus`() = runTest {
        val corpus = FakeCorpus(hits = listOf(capacitance))
        val result = ProjectSearchTool(corpus).run(input("""{"query":"   "}"""))

        assertFalse(result.ok)
        assertTrue(corpus.searchCalls.isEmpty())
    }

    @Test
    fun `search 找不到時 ok 但明說`() = runTest {
        val result = ProjectSearchTool(FakeCorpus()).run(input("""{"query":"量子力學"}"""))

        assertTrue(result.ok)
        assertTrue(result.summary.contains("找不到"), result.summary)
    }

    @Test
    fun `corpus 例外變成失敗結果而不是崩掉`() = runTest {
        val failing = FakeCorpus(failing = true)

        val search = ProjectSearchTool(failing).run(input("""{"query":"a"}"""))
        val read = ProjectReadTool(failing).run(input("""{"source_id":7}"""))
        val list = ProjectListTool(failing).run(input("{}"))

        assertFalse(search.ok)
        assertFalse(read.ok)
        assertFalse(list.ok)
        assertTrue(search.summary.contains("搜尋失敗"), search.summary)
        assertTrue(read.summary.contains("讀取失敗"), read.summary)
        assertTrue(list.summary.contains("清單失敗"), list.summary)
    }

    @Test
    fun `read 依 from_chunk 與 count 取片段`() = runTest {
        val chunks = List(5) { capacitance.copy(chunkIndex = it) }
        val corpus = FakeCorpus(chunks = chunks)
        val result = ProjectReadTool(corpus).run(
            input("""{"source_id":7,"from_chunk":1,"count":2}""")
        )

        assertTrue(result.ok)
        assertEquals(listOf(Triple(7L, 1, 2)), corpus.readCalls)
        assertTrue(result.summary.contains("chunk 1"), result.summary)
        assertTrue(result.summary.contains("chunk 2"), result.summary)
        assertFalse(result.summary.contains("chunk 3"), result.summary)
    }

    @Test
    fun `read count 上限生效`() = runTest {
        val corpus = FakeCorpus(chunks = List(10) { capacitance.copy(chunkIndex = it) })
        ProjectReadTool(corpus).run(input("""{"source_id":7,"count":99}"""))
        assertEquals(listOf(Triple(7L, 0, 6)), corpus.readCalls)
    }

    @Test
    fun `read 找不到來源時說明原因`() = runTest {
        val result = ProjectReadTool(FakeCorpus()).run(input("""{"source_id":99}"""))

        assertFalse(result.ok)
        assertTrue(result.summary.contains("99"), result.summary)
    }

    @Test
    fun `read 缺 source_id 直接失敗`() = runTest {
        val corpus = FakeCorpus()
        val result = ProjectReadTool(corpus).run(input("""{"count":2}"""))
        assertFalse(result.ok)
        assertTrue(corpus.readCalls.isEmpty())
    }

    @Test
    fun `list 列出書名頁數字數`() = runTest {
        val corpus = FakeCorpus(
            sourceList = listOf(
                ProjectSourceInfo(1, "電子學", "pdf", 120, 45_000),
                ProjectSourceInfo(2, "微積分", "md", 1, 3_200)
            )
        )
        val result = ProjectListTool(corpus).run(input("{}"))

        assertTrue(result.ok)
        assertTrue(result.summary.contains("2 份"), result.summary)
        assertTrue(result.summary.contains("電子學"), result.summary)
        assertTrue(result.summary.contains("120 頁"), result.summary)
        assertTrue(result.summary.contains("45 000 字") || result.summary.contains("45000 字"), result.summary)
    }

    @Test
    fun `空專案的 list 不當成失敗`() = runTest {
        val result = ProjectListTool(FakeCorpus()).run(input("{}"))
        assertTrue(result.ok)
        assertTrue(result.summary.contains("還沒有上傳"), result.summary)
    }

    @Test
    fun `projectReadTools 提供三個工具`() {
        val names = projectReadTools(FakeCorpus()).map { it.name }
        assertEquals(listOf("project_list", "project_search", "project_read"), names)
    }
}
