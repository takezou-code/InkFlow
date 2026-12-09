package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 本地模型（OpenAI 相容 API）的純函式。
 *
 * 位址正規化與 LaTeX 分隔符是「錯了不會報錯、只會連不上或渲染成一堆反斜線」
 * 的那種錯，所以用單測釘住；網路與 UI 留給實機驗收。
 */
class LocalAiTest {

    @Test
    fun `位址會補上v1並去掉尾斜線`() {
        assertEquals(
            "http://100.71.34.84:1234/v1",
            normalizeLocalAiBaseUrl("http://100.71.34.84:1234")
        )
        assertEquals(
            "https://gigabyte-vic.tail766876.ts.net:8443/v1",
            normalizeLocalAiBaseUrl("https://gigabyte-vic.tail766876.ts.net:8443/v1/")
        )
    }

    @Test
    fun `貼完整endpoint會退回API根`() {
        assertEquals(
            "https://host:8443/v1",
            normalizeLocalAiBaseUrl("https://host:8443/v1/chat/completions")
        )
        assertEquals(
            "https://host:8443/v1",
            normalizeLocalAiBaseUrl("https://host:8443/v1/models")
        )
    }

    @Test
    fun `沒寫scheme時預設https`() {
        assertEquals("https://host:1234/v1", normalizeLocalAiBaseUrl("host:1234"))
    }

    @Test
    fun `空白位址回null`() {
        assertNull(normalizeLocalAiBaseUrl(null))
        assertNull(normalizeLocalAiBaseUrl(""))
        assertNull(normalizeLocalAiBaseUrl("   "))
    }

    @Test
    fun `反斜線數學式會換成dollar分隔符`() {
        assertEquals("行內 \$x^2\$ 結束", normalizeLatexDelimiters("行內 \\(x^2\\) 結束"))
        assertEquals("\$\$a+b\$\$", normalizeLatexDelimiters("\\[a+b\\]"))
    }

    @Test
    fun `已經是dollar的公式不動`() {
        assertEquals("行內 \$y\$ 與 \$\$z\$\$", normalizeLatexDelimiters("行內 \$y\$ 與 \$\$z\$\$"))
    }

    // ── 自動讀文件（對話模式自動附內容）────────────────────────────────

    @Test
    fun `空白文件不附context`() {
        assertNull(buildAutoDocContext(""))
        assertNull(buildAutoDocContext("   \n  "))
    }

    @Test
    fun `上限內附全文`() {
        val doc = "a".repeat(AUTO_DOC_MAX_CHARS)
        val context = buildAutoDocContext(doc)!!
        assertEquals("目前文件內容：\n$doc", context)
    }

    @Test
    fun `超上限附前後段並標示省略`() {
        val doc = "H".repeat(AUTO_DOC_HEAD) + "M".repeat(20_000) + "T".repeat(AUTO_DOC_TAIL)
        val context = buildAutoDocContext(doc)!!
        assertEquals(
            "目前文件內容（文件很長，中間省略 20000 字）：\n" +
                "H".repeat(AUTO_DOC_HEAD) + "\n\n…（中間省略）…\n\n" + "T".repeat(AUTO_DOC_TAIL),
            context
        )
    }

    // ── 歷史只送最近幾則，且不切斷問答成對 ─────────────────────────────

    private fun msg(role: String) = LocalChatMessage(role = role, content = role)

    @Test
    fun `上限內歷史原樣通過`() {
        val items = listOf(msg("user"), msg("assistant"), msg("user"))
        assertEquals(items, recentChatHistory(items, keep = 12))
    }

    @Test
    fun `超上限只留最近幾則`() {
        val items = (1..20).map { msg(if (it % 2 == 1) "user" else "assistant") }
        val kept = recentChatHistory(items, keep = 12)
        assertEquals(12, kept.size)
        assertEquals(items.drop(8), kept)
    }

    @Test
    fun `切點剛好落在user訊息時不後退`() {
        // 20 則、keep=12 → 從 index 8 開始；index 8 正好是 user（奇數），不用退。
        val items = (1..20).map { msg(if (it % 2 == 1) "user" else "assistant") }
        val kept = recentChatHistory(items, keep = 12)
        assertEquals("user", kept.first().role)
        assertEquals(items.drop(8), kept)
    }

    @Test
    fun `切點落在assistant時退到最近的user`() {
        // 21 則、keep=12 → 從 index 9 開始（user 的下一個是 assistant？index 9 = it=10 = assistant）
        val items = (1..21).map { msg(if (it % 2 == 1) "user" else "assistant") }
        val kept = recentChatHistory(items, keep = 12)
        assertEquals("user", kept.first().role)
        assertEquals(items.drop(8), kept)
    }
}
