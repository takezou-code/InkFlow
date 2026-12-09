package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 圈選回覆 → Flow Markdown。
 *
 * 釘住的邊界：
 *  - 多塊之間要空一行（Markdown 段落），不是黏在一起；
 *  - 空白塊要丟掉（圈到空白容器不該留下空段落）；
 *  - 不是 JSON 陣列（舊殼的純文字）要原樣接住，不能整個丟失。
 */
class FlowAiImportTest {

    @Test
    fun blocksAreJoinedWithBlankLine() {
        val json = """[{"k":"t","t":"第一段"},{"k":"t","t":"第二段"}]"""
        assertEquals("第一段\n\n第二段", flowPicksToMarkdown(json))
    }

    @Test
    fun blankBlocksAreDropped() {
        val json = """[{"k":"t","t":"  "},{"k":"t","t":"內容"},{"k":"t"}]"""
        assertEquals("內容", flowPicksToMarkdown(json))
    }

    @Test
    fun plainTextFallsBackToRaw() {
        assertEquals("\$E=mc^2\$", flowPicksToMarkdown("  \$E=mc^2\$  "))
    }

    @Test
    fun emptyInputGivesEmpty() {
        assertEquals("", flowPicksToMarkdown(""))
        assertEquals("", flowPicksToMarkdown("[]"))
    }

    @Test
    fun limitIsApplied() {
        val long = "x".repeat(100)
        val json = """[{"t":"${long}"},{"t":"${long}"}]"""
        assertEquals(150, flowPicksToMarkdown(json, limit = 150).length)
    }
}
