package com.vic.inkflow.ui

import com.vic.inkflow.agent.ProposedEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 編輯提案的解析器。
 *
 * 邊界都釘在這裡：模型自由生成，標記大小寫、CRLF、前後空行、缺一半的區塊
 * 都會出現；寧可少解析一段，也不要把半截內容當成可套用的編輯。
 */
class FlowEditBlocksTest {

    @Test
    fun parsesSingleBlockAndIgnoresSurroundingText() {
        val raw = """
            好的，我改了這段：
            <<<<<<< SEARCH
            Hello world
            =======
            Hi world
            >>>>>>> REPLACE
            這樣可以嗎？
        """.trimIndent()
        val blocks = FlowEditBlocks.parse(raw)
        assertEquals(1, blocks.size)
        assertEquals("Hello world", blocks[0].search)
        assertEquals("Hi world", blocks[0].replace)
    }

    @Test
    fun parsesMultipleBlocks() {
        val raw = """
            <<<<<<< SEARCH
            A
            =======
            A2
            >>>>>>> REPLACE
            <<<<<<< SEARCH
            B
            =======
            B2
            >>>>>>> REPLACE
        """.trimIndent()
        val blocks = FlowEditBlocks.parse(raw)
        assertEquals(2, blocks.size)
        assertEquals("A", blocks[0].search)
        assertEquals("B2", blocks[1].replace)
    }

    @Test
    fun handlesCrlfAndCaseInsensitiveMarkers() {
        val raw = "\r\n<<<<<<< search\r\n第一行\r\n第二行\r\n=======\r\n新內容\r\n>>>>>>> replace\r\n"
        val blocks = FlowEditBlocks.parse(raw)
        assertEquals(1, blocks.size)
        assertEquals("第一行\n第二行", blocks[0].search)
        assertEquals("新內容", blocks[0].replace)
    }

    @Test
    fun trimsBlankLinesAroundBlockButKeepsInnerBlankLines() {
        val raw = """
            <<<<<<< SEARCH

            line 1

            line 2

            =======
            new
            >>>>>>> REPLACE
        """.trimIndent()
        val blocks = FlowEditBlocks.parse(raw)
        assertEquals(1, blocks.size)
        assertEquals("line 1\n\nline 2", blocks[0].search)
    }

    @Test
    fun incompleteBlockIsIgnored() {
        val missingEnd = """
            <<<<<<< SEARCH
            A
            =======
            B
        """.trimIndent()
        assertTrue(FlowEditBlocks.parse(missingEnd).isEmpty())

        val missingMid = """
            <<<<<<< SEARCH
            A
            >>>>>>> REPLACE
        """.trimIndent()
        assertTrue(FlowEditBlocks.parse(missingMid).isEmpty())
    }

    @Test
    fun emptySearchIsKeptForWholeDocumentInsert() {
        val raw = """
            <<<<<<< SEARCH
            =======
            # 新文件
            >>>>>>> REPLACE
        """.trimIndent()
        val blocks = FlowEditBlocks.parse(raw)
        assertEquals(1, blocks.size)
        assertEquals("", blocks[0].search)
        assertEquals("# 新文件", blocks[0].replace)
    }

    @Test
    fun countsNonOverlappingOccurrences() {
        assertEquals(0, FlowEditBlocks.findOccurrences("abc", "x"))
        assertEquals(1, FlowEditBlocks.findOccurrences("abc def", "def"))
        assertEquals(2, FlowEditBlocks.findOccurrences("aaaa", "aa"))
        assertEquals(1, FlowEditBlocks.findOccurrences("aaa", "aa"))
        assertEquals(0, FlowEditBlocks.findOccurrences("abc", ""))
    }

    @Test
    fun longSearchKeepsLeadingWhitespace() {
        val raw = "```\n<<<<<<< SEARCH\n    indented\n=======\n    still indented\n>>>>>>> REPLACE\n```"
        val blocks = FlowEditBlocks.parse(raw)
        assertEquals(1, blocks.size)
        assertEquals("    indented", blocks[0].search)
        assertEquals("    still indented", blocks[0].replace)
    }

    // ── resolveMatch 三層比對（與 webui/test/editMatch.test.ts 同一組釘子）────

    private val doc = listOf(
        "# 傅立葉級數筆記",
        "",
        "這裡記住兩個值：\$\\cos(0) = 1\$，而 \$\\cos(n\\pi) = (-1)^n\$。代進去變成：",
        "",
        "\$\$b_n = \\frac{1-(-1)^n}{n\\pi}\$\$",
        "",
        "下次要記得：先確認函數是不是奇函數，可以少算一半的積分。",
    ).joinToString("\n")

    @Test
    fun exactUniqueHits() {
        val m = FlowEditBlocks.resolveMatch(doc, "下次要記得：先確認函數是不是奇函數")
        assertEquals(FlowEditBlocks.MatchKind.MATCH, m.kind)
        assertEquals(FlowEditBlocks.MatchTier.EXACT, m.tier)
    }

    @Test
    fun exactMultipleIsAmbiguous() {
        val m = FlowEditBlocks.resolveMatch("甲乙甲", "甲")
        assertEquals(FlowEditBlocks.MatchKind.AMBIGUOUS, m.kind)
    }

    @Test
    fun normalizedSurvivesBlankLineAndFullWidth() {
        val source = "第一行\n\n\n第二行   \n第三行"
        val m = FlowEditBlocks.resolveMatch(source, "第一行\n\n第二行\n第三行")
        assertEquals(FlowEditBlocks.MatchKind.MATCH, m.kind)
        assertEquals(FlowEditBlocks.MatchTier.NORMALIZED, m.tier)
        if (m.kind == FlowEditBlocks.MatchKind.MATCH) {
            assertEquals(source, source.substring(m.from, m.to))
        }

        val fw = FlowEditBlocks.resolveMatch("值：ＡＢＣ（全形）", "值:ABC(全形)")
        assertEquals(FlowEditBlocks.MatchKind.MATCH, fw.kind)
        assertEquals(FlowEditBlocks.MatchTier.NORMALIZED, fw.tier)
    }

    @Test
    fun normalizedMultipleIsAmbiguous() {
        val m = FlowEditBlocks.resolveMatch("a  b\na  b", "a b")
        assertEquals(FlowEditBlocks.MatchKind.AMBIGUOUS, m.kind)
    }

    @Test
    fun fuzzySurvivesInventedBulletAndParaphrase() {
        val bullet = FlowEditBlocks.resolveMatch(doc, "- 下次要記得：先確認函數是不是奇函數，可以少算一半的積分。")
        assertEquals(FlowEditBlocks.MatchKind.MATCH, bullet.kind)
        assertEquals(FlowEditBlocks.MatchTier.FUZZY, bullet.tier)
        if (bullet.kind == FlowEditBlocks.MatchKind.MATCH) {
            assertEquals("下次要記得：先確認函數是不是奇函數，可以少算一半的積分。", doc.substring(bullet.from, bullet.to))
        }

        val paraphrase = FlowEditBlocks.resolveMatch(
            doc,
            "此處記住兩個值：\$\\cos(0) = 1\$，而 \$\\cos(n\\pi) = (-1)^n\$。代進去變成："
        )
        assertEquals(FlowEditBlocks.MatchKind.MATCH, paraphrase.kind)
        assertEquals(FlowEditBlocks.MatchTier.FUZZY, paraphrase.tier)
    }

    @Test
    fun fuzzyNeedsMinimumLengthAndUniqueness() {
        assertEquals(
            FlowEditBlocks.MatchKind.MISSING,
            FlowEditBlocks.resolveMatch(doc, "記得兩個值").kind
        )
        val twoSimilar = "先把溫度加熱到一百度的步驟很重要\n先把溫度加熱到一百度的步驟很重要吧"
        assertEquals(
            FlowEditBlocks.MatchKind.AMBIGUOUS,
            FlowEditBlocks.resolveMatch(twoSimilar, "先把溫度加熱到一百度的步驟很重").kind
        )
        assertEquals(
            FlowEditBlocks.MatchKind.MISSING,
            FlowEditBlocks.resolveMatch(doc, "這是一段完全不存在文件裡的任意文字內容").kind
        )
    }

    // ── validateSuggestedEdits（agent 提案進卡片前的把關）────────────────────

    @Test
    fun emptyDocumentAcceptsWholeDocInsert() {
        val edits = listOf(ProposedEdit(search = "", replace = "# 電子學練習題\n\n**1.** …"))
        assertNull(validateSuggestedEdits("", edits))
        assertNull(validateSuggestedEdits("  \n ", edits))
    }

    @Test
    fun emptySearchIsRejectedWhenDocumentHasText() {
        val edits = listOf(ProposedEdit(search = "", replace = "新內容"))
        val problem = validateSuggestedEdits("# 既有內容", edits)
        assertNotNull(problem)
        assertTrue(problem!!.contains("文件不是空的"))
    }

    @Test
    fun nonEmptyDocumentChecksSearchExactMatchAndUniqueness() {
        val doc = "# 電容\n電壓不能突變。\n電流可以突變。"
        assertNull(validateSuggestedEdits(doc, listOf(ProposedEdit("電壓不能突變", "電壓必須連續"))))
        val missing = validateSuggestedEdits(doc, listOf(ProposedEdit("整段不存在", "x")))
        assertTrue(missing!!.contains("找不到"))
        val ambiguous = validateSuggestedEdits("甲甲", listOf(ProposedEdit("甲", "乙")))
        assertTrue(ambiguous!!.contains("出現多次"))
    }

    @Test
    fun duplicateOrDoubleWholeDocInsertIsRejected() {
        val twice = listOf(ProposedEdit("", "A"), ProposedEdit("", "B"))
        val problem = validateSuggestedEdits("", twice)
        assertTrue(problem!!.contains("只能放一處"))
        val dupSearch = listOf(ProposedEdit("同句", "A"), ProposedEdit("同句", "B"))
        val dup = validateSuggestedEdits("同句", dupSearch)
        assertTrue(dup!!.contains("兩次"))
    }
}
