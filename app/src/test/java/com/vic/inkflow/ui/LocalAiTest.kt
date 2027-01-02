package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
            "http://192.168.1.50:1234/v1",
            normalizeLocalAiBaseUrl("http://192.168.1.50:1234")
        )
        assertEquals(
            "https://ai-host:8443/v1",
            normalizeLocalAiBaseUrl("https://ai-host:8443/v1/")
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
    fun `區網與Tailscale位址沒寫scheme時預設http`() {
        assertEquals(
            "http://192.168.1.10:1234/v1",
            normalizeLocalAiBaseUrl("192.168.1.10:1234")
        )
        assertEquals(
            "http://100.101.102.103:1234/v1",
            normalizeLocalAiBaseUrl("100.101.102.103:1234")
        )
        assertEquals(
            "http://10.0.0.5:1234/v1",
            normalizeLocalAiBaseUrl("10.0.0.5:1234")
        )
    }

    @Test
    fun `舊版明文AI金鑰可相容讀取且空值回空字串`() {
        assertEquals("", AiSecretCrypto.decrypt(null))
        assertEquals("", AiSecretCrypto.decrypt(""))
        assertEquals("nvapi-legacy", AiSecretCrypto.decrypt("nvapi-legacy"))
        assertTrue(AiSecretCrypto.isEncrypted("enc1:abc"))
        assertFalse(AiSecretCrypto.isEncrypted("nvapi-legacy"))
    }

    @Test
    fun `空白位址回null`() {
        assertNull(normalizeLocalAiBaseUrl(null))
        assertNull(normalizeLocalAiBaseUrl(""))
        assertNull(normalizeLocalAiBaseUrl("   "))
    }

    @Test
    fun `本地模型端點預設留空且預設模型集中在AiDefaults`() {
        assertEquals("", AiDefaults.LOCAL_BASE_URL)
        assertEquals("Qwen4-35B-A3B", AiDefaults.LOCAL_MODEL)
        assertEquals("https://integrate.api.nvidia.com/v1", AiDefaults.NVIDIA_BASE_URL)
        assertEquals("qwen/qwen4-35b-a3b", AiDefaults.NVIDIA_MODEL)
    }

    @Test
    fun `測試連線成功且模型在清單中`() {
        val result = interpretModelsResponse(
            200,
            """{"data":[{"id":"m1"},{"id":"m2"},{"id":"text-embedding-x"}]}""",
            expectedModel = "m1"
        )
        val status = result.toStatus()
        assertEquals(AiConnectionStatusKind.OK, status.kind)
        assertTrue(status.text.contains("2 個可用模型"))
    }

    @Test
    fun `模型 ID 不在清單中只警告不當失敗`() {
        val result = interpretModelsResponse(
            200,
            """{"data":[{"id":"m1"}]}""",
            expectedModel = "missing-model"
        )
        val status = result.toStatus()
        assertEquals(AiConnectionStatusKind.WARNING, status.kind)
        assertTrue(status.text.contains("missing-model"))
        assertTrue(status.text.contains("仍可儲存"))
    }

    @Test
    fun `401 分辨為認證失敗並提示檢查 key`() {
        val status = interpretModelsResponse(
            401,
            """{"error":{"message":"invalid api key"}}""",
            expectedModel = "m1"
        ).toStatus()
        assertEquals(AiConnectionStatusKind.ERROR, status.kind)
        assertTrue(status.text.contains("API Key"))
        assertTrue(status.text.contains("401"))
    }

    @Test
    fun `連不上端點提示檢查 IP 與防火牆`() {
        val refused = classifyConnectionThrowable(java.net.ConnectException("Connection refused")).toStatus()
        assertTrue(refused.text.contains("IP"))
        assertTrue(refused.text.contains("防火牆"))
        assertTrue(refused.text.contains("localhost"))
        val timeout = classifyConnectionThrowable(java.net.SocketTimeoutException("timeout")).toStatus()
        assertEquals(AiConnectionStatusKind.ERROR, timeout.kind)
        assertTrue(timeout.text.contains("逾時"))
        assertTrue(timeout.text.contains("防火牆"))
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

    // ── M5b-2：agent 的文件節錄與歷史 ──────────────────────────────────

    @Test
    fun `agent文件節錄上限內原樣`() {
        val doc = "內容".repeat(10)
        assertEquals(doc, agentDocExcerpt(doc))
        assertEquals("", agentDocExcerpt("  \n "))
    }

    @Test
    fun `agent文件節錄超上限留前後並標示省略`() {
        val doc = "H".repeat(AGENT_DOC_HEAD) + "M".repeat(20_000) + "T".repeat(AGENT_DOC_TAIL)
        val excerpt = agentDocExcerpt(doc)
        assertTrue(excerpt.startsWith("H".repeat(AGENT_DOC_HEAD)))
        assertTrue(excerpt.endsWith("T".repeat(AGENT_DOC_TAIL)))
        assertTrue(excerpt.take(200), excerpt.contains("中間省略 20000 字"))
    }

    @Test
    fun `agent歷史標上角色且舊到新`() {
        val items = listOf(
            LocalChatMessage(role = "user", content = "第一問"),
            LocalChatMessage(role = "assistant", content = "第一答"),
            LocalChatMessage(role = "user", content = "第二問")
        )
        assertEquals(
            "使用者：第一問\n助理：第一答\n使用者：第二問",
            agentHistoryText(items)
        )
    }

    @Test
    fun `agent歷史超過上限時丟掉最舊的`() {
        val items = (1..8).map {
            LocalChatMessage(
                role = if (it % 2 == 1) "user" else "assistant",
                content = "第${it}則".repeat(100)
            )
        }
        val text = agentHistoryText(items, cap = 1_000)
        assertTrue("長度 ${text.length}", text.length <= 1_000 + AGENT_HISTORY_MSG_CAP)
        assertTrue("最新一則必須在", text.endsWith("第8則".repeat(100)))
        assertTrue("最舊的應該被丟掉", !text.contains("第1則"))
    }

    @Test
    fun `agent歷史忽略錯誤與空白訊息`() {
        val items = listOf(
            LocalChatMessage(role = "user", content = "問題"),
            LocalChatMessage(role = "assistant", content = "", error = "壞了"),
            LocalChatMessage(role = "assistant", content = "答案")
        )
        assertEquals("使用者：問題\n助理：答案", agentHistoryText(items))
    }

    // ── M5b-2：新文件提案卡 ─────────────────────────────────────────────

    @Test
    fun `新文件草稿解析標題與內容`() {
        val draft = parseNewDocDraft("""{"title":" 電容 ","markdown":"# 電容"}""")
        assertEquals(NewDocDraft("電容", "# 電容"), draft)
    }

    @Test
    fun `壞掉或空白的新文件草稿回null`() {
        assertNull(parseNewDocDraft(null))
        assertNull(parseNewDocDraft("not json"))
        assertNull(parseNewDocDraft("""{"title":"  ","markdown":"x"}"""))
        assertNull(parseNewDocDraft("""{"title":"t","markdown":" "}"""))
    }

    @Test
    fun `新文件預覽太長時截斷並標省略`() {
        val short = newDocPreview("# 標題\n\n內容")
        assertEquals("# 標題\n\n內容", short)
        val long = newDocPreview("行\n".repeat(300))
        assertTrue(long.endsWith("…"))
        assertTrue(long.length <= 241)
    }

    @Test
    fun `模型自己附的參考來源清單會被剪掉`() {
        val raw = "電壓不能突變，電流可以。\n\n---\n## 參考來源\n- 《115_3.1》 p.4\n- 《115_5.1》 p.10"
        assertEquals("電壓不能突變，電流可以。", stripSourceAppendix(raw))
    }

    @Test
    fun `內文順口提到的來源不會被誤切`() {
        val raw = "根據來源：一般電子學課本，電壓是連續的。\n\n**來源：** 課堂講義 p.12\n下一步是推導。"
        assertEquals(raw, stripSourceAppendix(raw).trimEnd())
    }

    @Test
    fun `沒有來源清單時原樣保留`() {
        val raw = "電容電壓不能突變。"
        assertEquals(raw, stripSourceAppendix(raw))
        assertEquals("", stripSourceAppendix("   "))
    }

    @Test
    fun `來源清單前面沒有分隔線也能剪掉`() {
        val raw = "答案第一行。\n\n來源：\n- 《電子學》 p.3"
        assertEquals("答案第一行。", stripSourceAppendix(raw))
    }

    @Test
    fun `最後一則助理回覆帶完整內容給 agent 追問`() {
        // 「整理到文件中」這種追問要拿到上一則回覆的原文；舊上限 800 字會讓模型重搜。
        val long = "題目\n".repeat(2_000)
        val history = agentHistoryText(
            listOf(
                LocalChatMessage(role = "user", content = "給我題目"),
                LocalChatMessage(role = "assistant", content = long)
            )
        )
        assertTrue(history.contains("題目\n題目"))
        assertTrue("上一則回覆不該被截成 800 字：${history.length}", history.length > 3_000)
    }

    @Test
    fun `更早的回覆仍然只帶短摘要`() {
        val history = agentHistoryText(
            listOf(
                LocalChatMessage(role = "assistant", content = "舊內容".repeat(500)),
                LocalChatMessage(role = "user", content = "繼續"),
                LocalChatMessage(role = "assistant", content = "最新內容")
            )
        )
        assertTrue(history.contains("最新內容"))
        assertTrue("舊回覆不該整份帶進去：${history.length}", history.length < 3_000)
    }

    @Test
    fun `沒有真的提案時不讓模型說請確認`() {
        val claimed = "文件目前是空的，建議寫入。請在下方確認這項修改。"
        val fixed = flagFalseProposalClaim(claimed, hasProposal = false)
        assertTrue(fixed.contains("沒有成功建立"))
        val honest = flagFalseProposalClaim("這題用課本 p.3 的公式。", hasProposal = false)
        assertEquals(honest, flagFalseProposalClaim(honest, hasProposal = false))
    }
}
