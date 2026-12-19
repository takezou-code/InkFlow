package com.vic.inkflow.ui

import com.vic.inkflow.agent.ProposedEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 編輯套用的**整條鏈**回歸網：模型回覆文字 → `FlowEditBlocks.parse` →
 * `validateSuggestedEdits` → `mergeProposedEdits` → 規劃 → 套用後的文件。
 *
 * 套用語意的唯一真相在 webui（`webui/src/core/editPlan.ts` 的 `planEdits`：
 * 對**原文件**逐段解析、要求唯一命中、重疊擋下、整份新增只一次、座標以原文件為準
 * 一次套用）。Kotlin 端沒有套用器，這裡用同一套規則的測試鏡像把鏈釘住——
 * 兩端任何一邊改了規則，這份測試就會抓到契約飄移。
 */
class FlowEditPipelineTest {

    // ── webui planEdits 的 Kotlin 鏡像（測試用；規則見 editPlan.ts:35-78）────────

    private data class Change(val from: Int, val to: Int, val insert: String)

    private fun planEdits(
        doc: String,
        blocks: List<FlowEditBlock>
    ): Pair<List<Change>, List<Pair<String, String>>> {
        val failed = ArrayList<Pair<String, String>>()
        val accepted = ArrayList<Change>()
        var wholeDocPlanned = false
        for (block in blocks) {
            val search = block.search
            val replace = block.replace
            if (search.isEmpty()) {
                if (doc.trim().isNotEmpty()) {
                    failed += search to "空文件才能用空白 SEARCH 整份新增"
                    continue
                }
                if (wholeDocPlanned) {
                    failed += search to "整份新增只能有一處（已略過重複的整份新增）"
                    continue
                }
                wholeDocPlanned = true
                accepted += Change(0, doc.length, replace)
                continue
            }
            val match = FlowEditBlocks.resolveMatch(doc, search)
            when (match.kind) {
                FlowEditBlocks.MatchKind.MISSING -> {
                    failed += search to "找不到原文（含近似比對）"
                    continue
                }
                FlowEditBlocks.MatchKind.AMBIGUOUS -> {
                    failed += search to "原文出現多次或比對不明確"
                    continue
                }
                FlowEditBlocks.MatchKind.MATCH -> Unit
            }
            val overlaps = accepted.any { match.from < it.to && match.to > it.from }
            if (overlaps) {
                failed += search to "與另一段編輯重疊"
                continue
            }
            accepted += Change(match.from, match.to, replace)
        }
        return accepted.sortedBy { it.from } to failed
    }

    /** CodeMirror 一次多段 change 的等價套用：座標以原文件為準，由後往前替換。 */
    private fun applyPlan(doc: String, accepted: List<Change>): String {
        var out = doc
        for (change in accepted.sortedByDescending { it.from }) {
            out = out.substring(0, change.from) + change.insert + out.substring(change.to)
        }
        return out
    }

    private fun propose(
        document: String,
        raw: String,
        state: ProposedEditsState = ProposedEditsState()
    ): Pair<ProposedEditsState, String?> {
        val blocks = FlowEditBlocks.parse(raw)
        val edits = blocks.map { ProposedEdit(it.search, it.replace) }
        val merged = mergeProposedEdits(document, state, edits)
        return merged.state to merged.error
    }

    @Test
    fun `整條鏈 - 模型回覆到套用後的文件`() {
        val doc = """
            # 電子學筆記

            電容儲存電場能量。

            電感儲存磁場能量。

            ## 總結
        """.trimIndent()
        val reply = """
            我來修正這兩段。

            這段是不完整的區塊，會被解析器忽略：
            <<<<<<< SEARCH
            沒有結尾的區塊

            <<<<<<< SEARCH
            電容儲存電場能量。
            =======
            電容以電場形式儲存能量（E = ½CV²）。
            >>>>>>> REPLACE

            <<<<<<< SEARCH
            電感儲存磁場能量。
            =======
            電感以磁場形式儲存能量（E = ½LI²）。
            >>>>>>> REPLACE
        """.trimIndent()

        // ① parse：忽略夾帶的說明文字與半截區塊。
        val blocks = FlowEditBlocks.parse(reply)
        assertEquals(2, blocks.size)
        // ② validate：兩段都能在原文件唯一命中。
        val edits = blocks.map { ProposedEdit(it.search, it.replace) }
        assertEquals(null, validateSuggestedEdits(doc, edits))
        // ③ merge：第一輪乾淨狀態直接收下。
        val (state, error) = propose(doc, reply)
        assertEquals(null, error)
        assertEquals(2, state.edits.size)
        // ④ plan + apply：座標以原文件為準一次套用。
        val (accepted, failed) = planEdits(doc, state.edits.map { FlowEditBlock(it.search, it.replace) })
        assertTrue(failed.isEmpty())
        assertEquals(2, accepted.size)
        val applied = applyPlan(doc, accepted)

        assertTrue("電容替換生效", applied.contains("E = ½CV²"))
        assertTrue("電感替換生效", applied.contains("E = ½LI²"))
        assertTrue("舊句被換掉", !applied.contains("電容儲存電場能量。"))
        assertTrue("標題與結構保留", applied.contains("# 電子學筆記") && applied.contains("## 總結"))
    }

    @Test
    fun `套用規劃層逐段取捨 - 找不到的段落失敗 - 其他段落照樣套上`() {
        val doc = "第一段。\n第二段。\n第三段。"
        // 逐字稿卡／預覽層允許「部分套用」：規劃層對每段獨立取捨（editPlan.ts 的 failed 清單）。
        val (accepted, failed) = planEdits(
            doc,
            listOf(
                FlowEditBlock("第二段。", "第二段（改）。"),
                FlowEditBlock("這段文件裡沒有。", "不該出現。")
            )
        )
        assertEquals(1, accepted.size)
        assertEquals(1, failed.size)
        assertEquals("找不到原文（含近似比對）", failed[0].second)
        val applied = applyPlan(doc, accepted)
        assertEquals("第一段。\n第二段（改）。\n第三段。", applied)
    }

    @Test
    fun `validate 擋下找不到的SEARCH - merge 不收進提案`() {
        val doc = "第一段。\n第二段。"
        val reply = """
            <<<<<<< SEARCH
            文件裡沒有的句子。
            =======
            X
            >>>>>>> REPLACE
        """.trimIndent()
        val blocks = FlowEditBlocks.parse(reply)
        val edits = blocks.map { ProposedEdit(it.search, it.replace) }
        val problem = validateSuggestedEdits(doc, edits)
        assertTrue(problem != null && problem.contains("找不到"))
        val merged = mergeProposedEdits(doc, ProposedEditsState(), edits)
        assertTrue(merged.error != null)
        assertTrue("提案狀態維持乾淨", merged.state.edits.isEmpty())
    }

    @Test
    fun `正規化層救回全形半形差異與換行差異 - 模糊層救回措辭微調`() {
        // 正規化層（NFKC＋摺疊空白）：全形冒號 vs 半形、換行 vs 空格。
        val doc = "電容：以電場\n儲存能量。\n電感以磁場方式儲存能量。"
        val normalized = FlowEditBlocks.resolveMatch(doc, "電容:以電場 儲存能量。")
        assertEquals(FlowEditBlocks.MatchKind.MATCH, normalized.kind)
        assertEquals(FlowEditBlocks.MatchTier.NORMALIZED, normalized.tier)
        // 模糊層：模型把「方式」寫不見（行窗格 bigram 相似度）。
        val fuzzy = FlowEditBlocks.resolveMatch(doc, "電感以磁場儲存能量。")
        assertEquals(FlowEditBlocks.MatchKind.MATCH, fuzzy.kind)
        assertEquals(FlowEditBlocks.MatchTier.FUZZY, fuzzy.tier)
    }

    @Test
    fun `空文件整份新增 - 重複提案只套一份`() {
        val doc = ""
        val draft = "# 新文件\n\n內容。"
        // 注意：不能把多行內容插進有縮排的 trimIndent 模板——插值行的縮排會讓
        // trimIndent 的共同縮排計算失效。這裡用串接。
        val reply = "<<<<<<< SEARCH\n=======\n$draft\n>>>>>>> REPLACE"

        val (state1, error1) = propose(doc, reply)
        assertEquals(null, error1)
        // 模型實測會再提一次（微調後重提）：
        val (state2, error2) = propose(doc, reply, state1)
        assertTrue(error2 != null) // 整份新增只收第一次
        assertEquals(1, state2.edits.size)

        val (accepted, failed) = planEdits(doc, state2.edits.map { FlowEditBlock(it.search, it.replace) })
        assertTrue(failed.isEmpty())
        assertEquals(draft, applyPlan(doc, accepted))
    }

    @Test
    fun `非空文件用空白SEARCH整份新增會被規劃層擋下`() {
        val doc = "有內容。"
        val (accepted, failed) = planEdits(
            doc,
            listOf(FlowEditBlock(search = "", replace = "覆蓋整份"))
        )
        assertTrue(accepted.isEmpty())
        assertEquals(1, failed.size)
    }
}
