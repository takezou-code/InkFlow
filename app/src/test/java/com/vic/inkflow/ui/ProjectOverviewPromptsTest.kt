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
}
