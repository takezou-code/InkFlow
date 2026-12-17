package com.vic.inkflow.ui

import com.vic.inkflow.agent.ProposedEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一輪 agent 內累積編輯提案的規則。
 *
 * 實測事故：空文件時模型分 5 輪重複呼叫 propose_edit（只微調引言），舊版全部累積成
 * 5 個 search="" 區塊，套用後整份文件被插入 5 次。這裡釘住「整份新增只收一份」與
 * 「同段重提取代不疊加」。
 */
class FlowEditMergeTest {

    @Test
    fun blankDocRepeatedWholeDocProposalsKeepOnlyTheFirst() {
        var state = ProposedEditsState()
        val first = mergeProposedEdits(
            document = "",
            state = state,
            incoming = listOf(ProposedEdit("", "# 練習題\n版本 1"))
        )
        assertNull(first.error)
        state = first.state
        assertEquals(1, state.edits.size)
        assertTrue(state.wholeDocProposed)

        val second = mergeProposedEdits(
            document = "",
            state = state,
            incoming = listOf(ProposedEdit("", "# 練習題\n版本 2"))
        )
        assertNotNull(second.error)
        assertTrue(second.error!!.contains("整份文件的提案本輪已提出過"))
        assertEquals(1, second.state.edits.size)
        assertEquals("# 練習題\n版本 1", second.state.edits[0].replace)
    }

    @Test
    fun multipleWholeDocBlocksInOneCallAreRejected() {
        val merged = mergeProposedEdits(
            document = "",
            state = ProposedEditsState(),
            incoming = listOf(
                ProposedEdit("", "# 版本 1"),
                ProposedEdit("", "# 版本 2")
            )
        )
        assertNotNull(merged.error)
        assertTrue(merged.state.edits.isEmpty())
    }

    @Test
    fun repeatedSearchReplacesInsteadOfAccumulating() {
        val doc = "第一段\n\n第二段"
        val first = mergeProposedEdits(
            document = doc,
            state = ProposedEditsState(),
            incoming = listOf(ProposedEdit("第一段", "第一段改一次"))
        )
        assertNull(first.error)
        val second = mergeProposedEdits(
            document = doc,
            state = first.state,
            incoming = listOf(ProposedEdit("第一段", "第一段改兩次"))
        )
        assertNull(second.error)
        assertEquals(1, second.state.edits.size)
        assertEquals("第一段改兩次", second.state.edits[0].replace)
    }

    @Test
    fun disjointProposalsAccumulateAndInvalidOneLeavesStateUntouched() {
        val doc = "第一段\n\n第二段"
        val first = mergeProposedEdits(
            document = doc,
            state = ProposedEditsState(),
            incoming = listOf(ProposedEdit("第一段", "A"))
        )
        val second = mergeProposedEdits(
            document = doc,
            state = first.state,
            incoming = listOf(ProposedEdit("第二段", "B"))
        )
        assertEquals(2, second.state.edits.size)

        val bad = mergeProposedEdits(
            document = doc,
            state = second.state,
            incoming = listOf(ProposedEdit("不存在", "C"))
        )
        assertNotNull(bad.error)
        assertEquals(2, bad.state.edits.size)
    }
}
