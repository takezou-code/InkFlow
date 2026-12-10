package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 對話自動壓縮的純邏輯：門檻、切點、素材組裝。
 *
 * 切點是這裡最容易錯的地方——把「問題」跟它的回答拆開，摘要會失去因果；
 * 邊界都釘在測試裡，改 compactionPlan 之前先看這些案例。
 * conv() 的編號：index 偶數 = user、奇數 = assistant。
 */
class FlowAiCompactionTest {

    private fun msg(role: String, chars: Int = 10, kind: String = "chat") =
        LocalChatMessage(role = role, content = "x".repeat(chars), kind = kind)

    /** pairs 輪問答（每輪 user+assistant），第 index 偶數位是 user。 */
    private fun conv(pairs: Int): List<LocalChatMessage> =
        (1..pairs).flatMap { listOf(msg("user"), msg("assistant")) }

    @Test
    fun `低於門檻不壓縮`() {
        // 4 則、40 字：則數與字數都不達標
        assertNull(compactionPlan(conv(2)))
        assertNull(compactionPlan(emptyList()))
    }

    @Test
    fun `則數達標 就算字數少也壓縮`() {
        val items = conv(6) // 12 剛好達標
        val plan = compactionPlan(items)!!
        assertEquals(4, plan.toSummarize.size) // keep=8 → 吃 4 則
        assertEquals("user", plan.toSummarize.first().role)
    }

    @Test
    fun `字數達標 就算則數少也壓縮`() {
        val items = List(10) { msg(if (it % 2 == 0) "user" else "assistant", chars = 1_500) }
        val plan = compactionPlan(items)!!
        assertEquals(2, plan.toSummarize.size) // keep=8 → 吃 2 則
    }

    @Test
    fun `keep之後吃光 老訊息為零時放棄`() {
        val items = List(8) { msg(if (it % 2 == 0) "user" else "assistant", chars = 1_500) }
        assertNull(compactionPlan(items)) // cut = 0，沒有可吃的
    }

    @Test
    fun `切點退到最近的user 不切斷問答成對`() {
        // 21 則、keep=8 → cut=13（assistant）→ 退到 12（user）
        val items = (1..21).map { msg(if (it % 2 == 1) "user" else "assistant") }
        val plan = compactionPlan(items)!!
        assertEquals(12, plan.toSummarize.size)
        // 被吃掉的最後一則是 assistant，它的問題（前一位 user）也在摘要裡；
        // 留下的第一則必須是 user，問答才不會被拆開。
        assertEquals("assistant", plan.toSummarize.last().role)
        assertEquals("user", items[12].role)
    }

    @Test
    fun `error與空白訊息不進摘要也不被吃`() {
        val items = buildList {
            addAll(conv(10))
            add(LocalChatMessage(role = "assistant", content = "", error = "斷線"))
            add(LocalChatMessage(role = "assistant", content = "ok", error = "失敗"))
        }
        val plan = compactionPlan(items)!!
        assertTrue(plan.toSummarize.none { it.error != null || it.content.isBlank() })
    }

    @Test
    fun `切不出user邊界時放棄`() {
        // 開頭一整段 assistant 獨白，往前找不到 user → 不壓
        val items = List(12) { msg("assistant", chars = 2_000) }
        assertNull(compactionPlan(items))
    }

    @Test
    fun `摘要素材含舊摘要與對話 超量從最舊的丟`() {
        val removed = List(30) { msg("user", chars = 2_000) }
        val prompt = buildCompactPrompt("舊的重點", removed)
        assertTrue(prompt.contains("舊的重點"))
        // 總量上限 12000 + 單則截斷標記
        assertTrue(prompt.contains("截斷"))
        val body = prompt.substringAfter("【將被整理的舊對話】\n")
        assertTrue(body.length <= 12_000 + 30 * 10) // 逐行前綴的寬鬆餘裕
    }
}
