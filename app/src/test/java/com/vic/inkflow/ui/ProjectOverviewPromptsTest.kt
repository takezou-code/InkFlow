package com.vic.inkflow.ui

import com.vic.inkflow.data.ProjectSourceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 概覽合成的純邏輯：裝包、輸入上限、hash 敏感性。 */
class ProjectOverviewPromptsTest {

    @Test
    fun `packTexts 依上限分包且保序`() {
        val texts = List(5) { "x".repeat(3_000) }
        val packs = ProjectOverviewPrompts.packTexts(texts)
        assertEquals(3, packs.size) // 2+2+1
        assertTrue(packs.all { it.length <= ProjectOverviewPrompts.PACK_MAX_CHARS })
    }

    @Test
    fun `packTexts 單塊超長自成一包`() {
        val packs = ProjectOverviewPrompts.packTexts(listOf("a".repeat(10_000), "短"))
        assertEquals(2, packs.size)
        assertEquals(10_000, packs[0].length)
    }

    @Test
    fun `overview prompt 含標題與摘要且不超上限`() {
        val entries = List(30) { "文件$it" to "摘要".repeat(500) }
        val prompt = ProjectOverviewPrompts.buildOverviewPrompt("電子學", entries)
        assertTrue(prompt.contains("電子學"))
        assertTrue(prompt.contains("《文件0》"))
        assertTrue(prompt.length <= ProjectOverviewPrompts.OVERVIEW_INPUT_CAP + 100)
    }

    @Test
    fun `sourceHash 對摘要變化敏感`() {
        val gen = ProjectOverviewGenerator(
            repos = io.mockk.mockk(relaxed = true),
            prefs = io.mockk.mockk(relaxed = true)
        )
        val base = ProjectSourceEntity(id = 1, folderId = "f", title = "t", kind = "pdf")
        val a = gen.sourceHash(listOf(base))
        val b = gen.sourceHash(listOf(base.copy(summaryMd = "新摘要")))
        assertTrue(a != b)
        assertEquals(a, gen.sourceHash(listOf(base.copy())))
    }

    // ── 長講義抽樣（掃描 PDF 是「一頁一塊」，不抽樣要等十幾分鐘）────────────

    @Test
    fun `samplePacks 超過上限時均勻抽樣且保序`() {
        val packs = List(71) { "p$it" }
        val sampled = ProjectOverviewPrompts.samplePacks(packs, max = 8)
        assertEquals(8, sampled.size)
        assertEquals("p0", sampled.first())
        assertEquals("p70", sampled.last())
        val idx = sampled.map { it.removePrefix("p").toInt() }
        assertEquals(idx.sorted(), idx) // 保序
        assertEquals(idx.distinct(), idx) // 不重複
    }

    @Test
    fun `samplePacks 未超過上限時原樣返回`() {
        val packs = List(5) { "p$it" }
        assertEquals(packs, ProjectOverviewPrompts.samplePacks(packs, max = 8))
    }

    @Test
    fun `samplePacks 上限為一取第一包`() {
        val packs = List(10) { "p$it" }
        assertEquals(listOf("p0"), ProjectOverviewPrompts.samplePacks(packs, max = 1))
    }

    @Test
    fun `samplePacks 預設上限就是 MAX_SUMMARY_PACKS`() {
        val sampled = ProjectOverviewPrompts.samplePacks(List(100) { "x" })
        assertEquals(ProjectOverviewPrompts.MAX_SUMMARY_PACKS, sampled.size)
    }
}
