package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Flow AI 的純邏輯：編輯 prompt 組裝、文件指紋、訊息 id。
 *
 * 不在 JVM 測 org.json 映射：`app` 的單測開了 `isReturnDefaultValues`，
 * JSONArray/JSONObject 是回傳預設值的 stub（同 [FlowAiImportTest] 的理由），
 * 那部分留給裝置驗收。
 */
class FlowAiTest {

    @Test
    fun editPromptContainsWholeDocumentWithoutTruncation() {
        val longDoc = (1..3000).joinToString("\n") { "第 $it 行內容" }
        val prompt = buildEditPrompt(longDoc, "把標題改短")
        assertTrue(prompt.contains(longDoc))
        assertTrue(prompt.contains("把標題改短"))
        assertTrue(prompt.contains("SEARCH"))
        assertTrue(prompt.length > longDoc.length)
    }

    @Test
    fun webEditPromptIncludesFormatRules() {
        val prompt = buildWebEditPrompt("原始內容", "改成兩段")
        assertTrue(prompt.contains("<<<<<<< SEARCH"))
        assertTrue(prompt.contains(">>>>>>> REPLACE"))
        assertTrue(prompt.contains("原始內容"))
        assertTrue(prompt.contains("改成兩段"))
    }

    @Test
    fun docHashIsStableAndSensitiveToContent() {
        val a = flowDocHash("hello")
        assertEquals(a, flowDocHash("hello"))
        assertNotEquals(a, flowDocHash("hello "))
        assertNotEquals(a, flowDocHash("Hello"))
    }

    @Test
    fun chatIdPrefersDatabaseId() {
        val tmp = LocalChatMessage(role = "user", content = "hi", id = 42)
        assertEquals("tmp-42", tmp.chatId())
        assertEquals("db-7", tmp.copy(dbId = 7).chatId())
    }

    @Test
    fun systemPromptForbidsWholeDocumentRewrite() {
        // 提示詞刻意短（8B 模型規則多會打架），但「只輸出區塊」這條底線必須在。
        assertTrue(LOCAL_AI_EDIT_SYSTEM_PROMPT.contains("只輸出取代區塊"))
        assertTrue(LOCAL_AI_EDIT_SYSTEM_PROMPT.contains("<<<<<<< SEARCH"))
        assertTrue(LOCAL_AI_EDIT_SYSTEM_PROMPT.contains(">>>>>>> REPLACE"))
        assertTrue(LOCAL_AI_SYSTEM_PROMPT.contains("不要重貼整份文件"))
    }
}
