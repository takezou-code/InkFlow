package com.vic.inkflow.ui

import com.vic.inkflow.agent.AgentRunTrace
import com.vic.inkflow.data.FlowAiMessageEntity
import com.vic.inkflow.data.flowAiDocScope
import com.vic.inkflow.data.flowAiFolderScope
import com.vic.inkflow.data.flowAiScopeKey
import com.vic.inkflow.data.resolveProjectRootFolderId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M6 對話 session 化的純函式：暫名規則、trace JSON 的建立與解析、mapper 帶新欄位。
 * （Room 的 DAO／migration 靠平板實測；這裡只釘會被 UI 直接消費的規則。）
 */
class FlowAiConversationsTest {

    // ── 暫名 ──────────────────────────────────────────────────────────────

    @Test
    fun `暫名取第一則訊息第一行的前 24 字`() {
        val title = conversationTitleFallback("電容與電感的差別在哪裡？\n順便問 Q 值")
        assertEquals("電容與電感的差別在哪裡？", title.take(12))
        assertTrue("≤24 字", title.length <= 24)
        assertTrue("不含換行", !title.contains("\n"))
    }

    @Test
    fun `開頭是空行的訊息跳過空行取標題`() {
        assertEquals("實際內容 …", conversationTitleFallback("\n\n 實際內容 …"))
    }

    @Test
    fun `空白或空字串用預設名`() {
        assertEquals("新的對話", conversationTitleFallback(""))
        assertEquals("新的對話", conversationTitleFallback("   \n  "))
    }

    // ── trace JSON ────────────────────────────────────────────────────────

    private val trace = AgentRunTrace(
        steps = 3,
        toolCalls = 2,
        promptChars = 12_345,
        answerChars = 678,
        promptTokens = 12_400,
        completionTokens = 1_250,
        durationMs = 8_234,
        failure = null
    )

    @Test
    fun `trace 一行小字含步驟工具tokens與秒數`() {
        val line = agentTraceLine(buildAgentTraceJson("Qwen4-35B-A3B", trace))
        assertEquals("3 步 · 2 工具 · 12.4k→1.3k tokens · 8.2s", line)
    }

    @Test
    fun `端點沒回 usage 時 tokens 段整段略過`() {
        val line = agentTraceLine(
            buildAgentTraceJson("m", trace.copy(promptTokens = null, completionTokens = null))
        )
        assertEquals("3 步 · 2 工具 · 8.2s", line)
    }

    @Test
    fun `失敗附加在行尾`() {
        val line = agentTraceLine(
            buildAgentTraceJson("m", trace.copy(promptTokens = null, completionTokens = null, failure = "HTTP 429"))
        )
        assertTrue("行尾含失敗", line!!.endsWith("失敗：HTTP 429"))
    }

    @Test
    fun `null與壞JSON與空物件都回null而不是炸`() {
        assertNull(agentTraceLine(null))
        assertNull(agentTraceLine(""))
        assertNull(agentTraceLine("not json"))
        assertNull(agentTraceLine("{}"))
    }

    // ── mapper 帶新欄位 ───────────────────────────────────────────────────

    @Test
    fun `entity與message往返保留conversationId與agentTrace`() {
        val entity = FlowAiMessageEntity(
            id = 7,
            docId = "doc-1",
            role = "assistant",
            content = "回答",
            kind = "chat",
            conversationId = 42,
            agentTrace = """{"steps":3}"""
        )
        val message = entity.toChatMessage()
        assertEquals(7L, message.dbId)
        assertEquals("""{"steps":3}""", message.agentTrace)
        assertEquals("doc-1", message.ownerDocId)

        val back = message.toEntity(docId = "doc-1", conversationId = 42)
        assertEquals(42L, back.conversationId)
        assertEquals("""{"steps":3}""", back.agentTrace)
    }

    // ── 失敗訊息中文化 ────────────────────────────────────────────────────

    @Test
    fun `shape 錯誤翻成白話不貼英文`() {
        assertEquals(
            "AI 的回覆格式不正確（資料已收集好，換個模型或再試一次）",
            userFacingAgentFailure("the model did not answer in the expected shape (the answer was not valid JSON)")
        )
        assertEquals("AI 沒有產生可用回答", userFacingAgentFailure("the model did not return a usable answer"))
        assertEquals("伺服器壞了", userFacingAgentFailure("伺服器壞了"))
    }

    @Test
    fun `預設欄位是0與null（相容舊路徑）`() {
        val back = LocalChatMessage(role = "user", content = "hi")
            .toEntity(docId = "doc-1", conversationId = 9L)
        assertEquals(9L, back.conversationId)
        assertNull(back.agentTrace)
    }

    // ── v44 專案 scope ────────────────────────────────────────────────────

    @Test
    fun `scope key 有專案根就用folder否則退回doc`() {
        assertEquals("folder:A", flowAiFolderScope("A"))
        assertEquals("doc:d1", flowAiDocScope("d1"))
        assertEquals("folder:A", flowAiScopeKey("A", "d1"))
        assertEquals("doc:d1", flowAiScopeKey(null, "d1"))
    }

    @Test
    fun `專案根是一直往上走到最上層資料夾`() {
        val parents = mapOf("A" to null, "B" to "A", "C" to "B", "X" to null)
        assertEquals("A", resolveProjectRootFolderId("A", parents))
        assertEquals("A", resolveProjectRootFolderId("C", parents))
        assertEquals("X", resolveProjectRootFolderId("X", parents))
        assertNull(resolveProjectRootFolderId(null, parents))
        assertNull(resolveProjectRootFolderId("失蹤", parents))
    }

    @Test
    fun `父層失蹤停在目前這層且循環資料不會無限跑`() {
        assertEquals("B", resolveProjectRootFolderId("B", mapOf("B" to "不存在")))
        val cycle = mapOf("A" to "B", "B" to "A")
        assertTrue(resolveProjectRootFolderId("A", cycle) in setOf("A", "B"))
    }
}
