package com.vic.inkflow.agent

import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.asObject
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
    fun `search limit 被夾在 1 到 8`() = runTest {
        val corpus = FakeCorpus(hits = listOf(capacitance))
        val tool = ProjectSearchTool(corpus)

        tool.run(input("""{"query":"a","limit":50}"""))
        tool.run(input("""{"query":"a","limit":0}"""))
        tool.run(input("""{"query":"a","limit":-3}"""))

        assertEquals(listOf("a" to 8, "a" to 1, "a" to 1), corpus.searchCalls)
    }

    @Test
    fun `search 多個說法合併去重並取最高分`() = runTest {
        val corpus = object : ProjectCorpus {
            override suspend fun sources(): List<ProjectSourceInfo> = emptyList()
            override suspend fun search(query: String, limit: Int): List<ProjectPassage> = when (query) {
                "電容" -> listOf(capacitance.copy(score = 0.9))
                "capacitor" -> listOf(
                    capacitance.copy(score = 1.5),
                    capacitance.copy(chunkIndex = 4, pageStart = 14, pageEnd = 14, score = 0.3)
                )
                else -> emptyList()
            }
            override suspend fun read(sourceId: Long, fromChunk: Int, count: Int): List<ProjectPassage> =
                emptyList()
        }
        val result = ProjectSearchTool(corpus).run(input("""{"queries":["電容","capacitor"]}"""))

        assertTrue(result.ok)
        val rows = result.data!!.asObject!!["results"]!!.asArray!!
        assertEquals(2, rows.size, "chunk 3 只留一次，chunk 4 是新的")
        // 同一段（chunk 3）在兩個說法都出現，只留一次，且依最高分排序在最前。
        assertEquals(3.0, rows[0].asObject!!["chunk"]!!.asNumber!!, 0.001)
        assertEquals(4.0, rows[1].asObject!!["chunk"]!!.asNumber!!, 0.001)
        assertEquals(1, rows.count { it.asObject!!["chunk"]!!.asNumber == 3.0 })
    }

    @Test
    fun `search 完全沒有說法時失敗`() = runTest {
        val result = ProjectSearchTool(FakeCorpus()).run(input("""{"queries":["  "]}"""))
        assertFalse(result.ok)
    }

    @Test
    fun `search 空白 query 不打 corpus`() = runTest {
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
    fun `search 第二次重搜同批段落會說已看過而不是找不到`() = runTest {
        // 實測模型換說法重搜：舊版去重回空 → 工具說「找不到，換說法再試」→ 再搜，
        // 把 10 次工具額度燒光。現在要明說已看過、不要重搜。
        val corpus = FakeCorpus(hits = listOf(capacitance))
        val tool = ProjectSearchTool(corpus)
        val first = tool.run(input("""{"query":"電容"}"""))
        val second = tool.run(input("""{"queries":["capacitor","電容器"]}"""))

        assertTrue(first.ok)
        assertNotNull(first.data)
        assertTrue(first.observation.orEmpty().contains("電容的電壓"))
        assertTrue(second.ok)
        assertTrue(second.summary.contains("已看過"), second.summary)
        assertTrue(second.summary.contains("重搜"), second.summary)
        assertEquals(null, second.data)
        // 第一次 1 個 query，第二次 2 個 query（每個都真的搜過，才知道都命中已看過的段落）。
        assertEquals(3, corpus.searchCalls.size)
    }

    @Test
    fun `search 觀察包含整批段落而不是被截成半個 JSON`() = runTest {
        val hits = List(6) { i ->
            capacitance.copy(
                chunkIndex = i,
                pageStart = 10 + i,
                pageEnd = 10 + i,
                text = "第${i}段：" + "內容".repeat(40)
            )
        }
        val result = ProjectSearchTool(FakeCorpus(hits = hits))
            .run(input("""{"query":"內容","limit":6}"""))

        val observation = result.observation.orEmpty()
        for (i in 0 until 6) {
            assertTrue(observation.contains("第${i}段："), "passage $i must be present: $observation")
        }
        assertFalse(observation.contains("\"results\""), "observation must be plain text, not JSON")
    }

    @Test
    fun `觀察超過預算時標明未列出的段數`() {
        val many = List(20) { i ->
            capacitance.copy(chunkIndex = i, text = "字".repeat(500))
        }
        val observation = passagesObservation(many)

        assertTrue(observation.contains("未列出"), observation.takeLast(120))
        assertTrue(observation.length < 4_400, "observation budget respected: ${observation.length}")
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

    @Test
    fun `search 接受 q keyword 與字串形式的 queries`() = runTest {
        val corpus = FakeCorpus(hits = listOf(capacitance))
        val tool = ProjectSearchTool(corpus)

        tool.run(input("""{"q":"電容"}"""))
        tool.run(input("""{"keyword":"電容"}"""))
        tool.run(input("""{"queries":"電容"}"""))
        tool.run(input("""{"query":["電容","capacitor"]}"""))

        assertEquals(listOf("電容" to 6, "電容" to 6, "電容" to 6), corpus.searchCalls.take(3))
        assertEquals(listOf("電容" to 6, "capacitor" to 6), corpus.searchCalls.drop(3))
    }

    @Test
    fun `read 接受 source start 這些別名`() = runTest {
        val corpus = FakeCorpus(chunks = listOf(capacitance))
        val tool = ProjectReadTool(corpus)

        val result = tool.run(input("""{"source":7,"start":0,"count":2}"""))

        assertTrue(result.ok, result.summary)
        assertEquals(listOf(Triple(7L, 0, 2)), corpus.readCalls)
    }

    @Test
    fun `cleanProjectTitle 去掉檔名尾巴的 hash 與 unlocked`() {
        assertEquals("115_3.1", cleanProjectTitle("115_3.1_b49a4aea0f3d9ebe09e5db5001670adb"))
        assertEquals(
            "chapter_1_2019",
            cleanProjectTitle("chapter_1_2019_773ab94fe76737d450a2b000c37f851a_unlocked")
        )
        assertEquals("1.7 intrinsic semiconductor", cleanProjectTitle("1.7 intrinsic semiconductor"))
        assertEquals(
            "《115_3.1》 p.4",
            capacitance.copy(title = "115_3.1_b49a4aea0f3d9ebe09e5db5001670adb", pageStart = 4, pageEnd = 4)
                .citation()
        )
    }

    @Test
    fun `compactCitedSourceLines 只列回答實際引用並合併頁碼`() {
        val seen = listOf(
            capacitance.copy(title = "115_3.1_abcdef0123456789abcdef01234567", pageStart = 4, pageEnd = 4),
            capacitance.copy(title = "115_3.1_abcdef0123456789abcdef01234567", pageStart = 6, pageEnd = 7),
            capacitance.copy(title = "115_5.1_MOSFET", pageStart = 10, pageEnd = 10)
        )
        val answer = "電流可以突變。（《115_3.1》 p.4）\n\n細節見《115_3.1》 p.6-7。"
        val lines = compactCitedSourceLines(answer, seen)
        assertEquals(listOf("《115_3.1》 p.4、p.6-7"), lines)
    }

    @Test
    fun `compactCitedSourceLines 不接受模型自己編的來源`() {
        val seen = listOf(capacitance.copy(pageStart = 12, pageEnd = 13))
        val answer = "電壓不能突變。（《不存在的書》 p.99）"
        val lines = compactCitedSourceLines(answer, seen, modelCitations = listOf("《電子學》 p.12-13"))
        assertEquals(listOf("《電子學》 p.12-13"), lines)
    }

    @Test
    fun `compactCitedSourceLines 沒有內文引用時退回看過的段落且限量`() {
        val seen = (0..8).map {
            capacitance.copy(title = "講義$it", pageStart = it + 1, pageEnd = it + 1)
        }
        val lines = compactCitedSourceLines("直接回答，沒有標出處。", seen)
        assertEquals(5, lines.size)
        assertEquals("《講義0》 p.1", lines.first())
    }
}
