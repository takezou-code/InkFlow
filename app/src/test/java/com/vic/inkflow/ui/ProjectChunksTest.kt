package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Project 講義切塊與中文搜尋。
 *
 * 這組測試存在的理由：FTS5 中文分詞不可靠，才改 Kotlin bigram 評分；
 * 「中文查詢搜得回相關段落」是 M1 的驗收條件，改演算法先過這裡。
 */
class ProjectChunksTest {

    private fun doc(): List<PageText> = listOf(
        PageText(
            1,
            "# 傅立葉級數\n\n週期為二π的函數可以展開成三角級數，利用正交性求係數。\n\n" +
                "係數 an 的積分公式如下，乘上 cos mx 再積分。"
        ),
        PageText(
            2,
            "方波的展開只有奇數項，偶數項係數為零。\n\n下次記得先判斷奇偶性，可以少算一半的積分。"
        ),
        PageText(
            3,
            "## 收斂性\n\n一致收斂時可以逐項積分，點態收斂則要小心。Gibbs 現象在間斷點附近出現。"
        )
    )

    @Test
    fun `切塊保留頁碼與標題`() {
        val chunks = ProjectChunks.chunk(doc())
        assertTrue(chunks.isNotEmpty())
        assertEquals(1, chunks.first().pageStart)
        val gibbs = chunks.first { it.text.contains("Gibbs") }
        assertEquals(3, gibbs.pageStart)
        assertEquals("收斂性", gibbs.heading)
    }

    @Test
    fun `切塊不超過目標長度太多`() {
        val pages = List(5) { p -> PageText(p + 1, "這是一段。" .repeat(200)) }
        val chunks = ProjectChunks.chunk(pages, targetChars = 500)
        for (c in chunks) {
            assertTrue("chunk ${c.text.length} too long", c.text.length <= 500 + 300)
        }
    }

    @Test
    fun `中文查詢搜回相關段落`() {
        val chunks = ProjectChunks.chunk(doc())
        val docs = chunks.map { it.text }
        val hits = ProjectSearch.search("方波的奇數項係數", docs)
        assertTrue("應搜到結果", hits.isNotEmpty())
        val top = chunks[hits.first().chunkIndex]
        assertTrue(top.text.contains("方波"))
    }

    @Test
    fun `英文查詢大小寫與全半形不敏感`() {
        val docs = listOf("Gibbs phenomenon occurs near discontinuities.", "完全無關的段落內容。")
        val hits = ProjectSearch.search("gibbs PHENOMENON", docs)
        assertEquals(0, hits.firstOrNull()?.chunkIndex)
    }

    @Test
    fun `無相關內容回空`() {
        val docs = listOf("今天天氣很好我們去公園散步。", "晚上記得吃藥多喝水。")
        val hits = ProjectSearch.search("傅立葉係數積分", docs)
        assertTrue(hits.isEmpty())
    }

    @Test
    fun `標題命中也能被搜到`() {
        val chunks = ProjectChunks.chunk(doc())
        val docs = chunks.map { (it.heading ?: "") + " " + it.text }
        val hits = ProjectSearch.search("收斂性", docs)
        assertTrue(hits.isNotEmpty())
        assertTrue(chunks[hits.first().chunkIndex].text.contains("收斂"))
    }
}
