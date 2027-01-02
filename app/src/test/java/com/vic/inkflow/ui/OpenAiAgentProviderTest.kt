package com.vic.inkflow.ui

import android.content.SharedPreferences
import com.google.gson.JsonParser
import com.vic.inkflow.agent.LlmErrorKind
import com.vic.inkflow.agent.LlmRequest
import com.vic.inkflow.agent.LlmSchema
import com.vic.inkflow.agent.LlmToolSpec
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OpenAiAgentProvider 的純函式部分：請求組裝與回應解析。
 * （HTTP 與取消路徑靠平板實測，見 plan-m5b spike。）
 */
class OpenAiAgentProviderTest {

    private val localTestBase = "http://192.168.1.10:1234/v1"

    private val config = LocalAiConfig(
        baseUrl = "https://example.ts.net:8080/v1",
        model = "Qwen4-35B-A3B"
    )

    private fun bodyOf(request: LlmRequest) =
        JsonParser.parseString(buildAgentRequestBody(config, request)).asJsonObject

    @Test
    fun `帶 tools 時送 tools 與 tool_choice 且不送 response_format`() {
        val body = bodyOf(
            LlmRequest(
                systemPrompt = "sys",
                userPrompt = "搜尋傅立葉",
                tools = listOf(
                    LlmToolSpec(
                        name = "project_search",
                        description = "搜尋講義",
                        parametersJson = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
                    )
                )
            )
        )
        assertTrue(body.get("stream").asBoolean)
        assertFalse(body.has("response_format"))
        assertEquals("auto", body.get("tool_choice").asString)
        val fn = body.getAsJsonArray("tools")[0].asJsonObject.getAsJsonObject("function")
        assertEquals("project_search", fn.get("name").asString)
        assertTrue(
            fn.getAsJsonObject("parameters").getAsJsonObject("properties").has("query")
        )
    }

    @Test
    fun `帶 tools 的 gather 請求預設給足夠額度放整段 propose_edit`() {
        // 實測（2026-12-17）：1600 會把 propose_edit 的 arguments 截斷（finish=length），
        // 模型每輪重送同樣的半截 JSON，永遠建不出提案。
        val body = bodyOf(
            LlmRequest(
                systemPrompt = "sys",
                userPrompt = "整理到文件中",
                tools = listOf(LlmToolSpec("propose_edit", "改文件", "{}"))
            )
        )
        assertEquals(AGENT_TOOL_MAX_TOKENS, body.get("max_tokens").asInt)
        assertEquals(8192, AGENT_TOOL_MAX_TOKENS)

        val explicit = bodyOf(
            LlmRequest(
                systemPrompt = "sys",
                userPrompt = "x",
                tools = listOf(LlmToolSpec("t", "d", "{}")),
                maxTokens = 2048
            )
        )
        assertEquals(2048, explicit.get("max_tokens").asInt)
    }

    @Test
    fun `finishReasonOf 讀出截斷原因`() {
        assertEquals(
            "length",
            finishReasonOf(
                """{"choices":[{"message":{"content":null},"finish_reason":"length"}]}"""
            )
        )
        assertEquals(
            "tool_calls",
            finishReasonOf(
                """{"choices":[{"message":{"content":null},"finish_reason":"tool_calls"}]}"""
            )
        )
        assertEquals(null, finishReasonOf("not json"))
    }

    @Test
    fun `帶 schema 時送 strict json_schema 且不送 tools`() {
        val body = bodyOf(
            LlmRequest(
                systemPrompt = "sys",
                userPrompt = "回答",
                responseSchema = LlmSchema(
                    "agent_answer",
                    """{"type":"object","properties":{"answer_md":{"type":"string"}}}"""
                ),
                maxTokens = 900
            )
        )
        assertFalse(body.has("tools"))
        assertEquals(900, body.get("max_tokens").asInt)
        val format = body.getAsJsonObject("response_format")
        assertEquals("json_schema", format.get("type").asString)
        val schema = format.getAsJsonObject("json_schema")
        assertEquals("agent_answer", schema.get("name").asString)
        assertTrue(schema.get("strict").asBoolean)
        assertTrue(
            schema.getAsJsonObject("schema").getAsJsonObject("properties").has("answer_md")
        )
    }

    @Test
    fun `tools 的 parameters 不是合法 JSON 時送空物件不炸`() {
        val body = bodyOf(
            LlmRequest(
                systemPrompt = "sys",
                userPrompt = "x",
                tools = listOf(LlmToolSpec("t", "d", "not json"))
            )
        )
        val fn = body.getAsJsonArray("tools")[0].asJsonObject.getAsJsonObject("function")
        assertTrue(fn.getAsJsonObject("parameters").entrySet().isEmpty())
    }

    @Test
    fun `解析 tool_calls 回應（content 為 null）`() {
        val text = """{"choices":[{"message":{"content":null,"tool_calls":[
            {"id":"call_1","type":"function","function":{"name":"project_search","arguments":"{\"query\":\"傅立葉\"}"}}
            ]}}],"usage":{"prompt_tokens":10,"completion_tokens":5}}"""
        val response = parseAgentResponse(text)
        assertEquals("", response.text)
        assertEquals(1, response.toolCalls.size)
        assertEquals("project_search", response.toolCalls[0].name)
        assertEquals("call_1", response.toolCalls[0].id)
        assertTrue(response.toolCalls[0].argumentsJson.contains("傅立葉"))
        assertEquals(10, response.usage?.promptTokens)
        assertEquals(5, response.usage?.completionTokens)
        assertEquals(null, response.error)
    }

    @Test
    fun `解析純文字回應`() {
        val text = """{"choices":[{"message":{"content":"2+2=4"}}]}"""
        val response = parseAgentResponse(text)
        assertEquals("2+2=4", response.text)
        assertTrue(response.toolCalls.isEmpty())
        assertEquals(null, response.error)
    }

    @Test
    fun `arguments 回物件（非字串）時轉回 JSON 字串`() {
        val text = """{"choices":[{"message":{"content":null,"tool_calls":[
            {"id":"c","function":{"name":"project_read","arguments":{"source_id":3}}}
            ]}}]}"""
        val response = parseAgentResponse(text)
        assertEquals(1, response.toolCalls.size)
        assertTrue(response.toolCalls[0].argumentsJson.contains("3"))
    }

    @Test
    fun `不是 JSON 時回 MalformedResponse`() {
        val response = parseAgentResponse("not json at all")
        assertNotNull(response.error)
        assertEquals(LlmErrorKind.MalformedResponse, response.error?.kind)
    }

    @Test
    fun `缺少 choices 時回 MalformedResponse`() {
        val response = parseAgentResponse("""{"error":{"message":"boom"}}""")
        assertEquals(LlmErrorKind.MalformedResponse, response.error?.kind)
    }

    // ── NVIDIA 站 ──────────────────────────────────────────────────────────

    @Test
    fun `NVIDIA 設定組裝不送 reasoning_effort 並帶 Authorization 用的 key`() {
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(KEY_NVIDIA_MODEL, any()) } returns AiDefaults.NVIDIA_MODEL
        every { prefs.getString(KEY_NVIDIA_API_KEY, any()) } returns " nvapi-test "
        every { prefs.getString(KEY_NVIDIA_EFFORT, any()) } returns null
        val cfg = nvidiaLocalAiConfig(prefs)
        assertEquals(AiDefaults.NVIDIA_BASE_URL, cfg.baseUrl)
        assertEquals(AiDefaults.NVIDIA_MODEL, cfg.model)
        assertEquals("nvapi-test", cfg.apiKey)
        assertEquals("", cfg.reasoningEffort)
        assertTrue(cfg.ready)
        assertTrue(nvidiaStationConfigured(prefs))

        val body = JsonParser.parseString(
            buildAgentRequestBody(cfg, LlmRequest(systemPrompt = "s", userPrompt = "hi"))
        ).asJsonObject
        assertFalse(body.has("reasoning_effort"))
        assertEquals(AiDefaults.NVIDIA_MODEL, body.get("model").asString)
    }

    @Test
    fun `NVIDIA 思考強度可調 - 選了才送 reasoning_effort`() {
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(KEY_NVIDIA_MODEL, any()) } returns AiDefaults.NVIDIA_MODEL
        every { prefs.getString(KEY_NVIDIA_API_KEY, any()) } returns "nvapi-test"
        every { prefs.getString(KEY_NVIDIA_EFFORT, any()) } returns "low"
        val cfg = nvidiaLocalAiConfig(prefs)
        assertEquals("low", cfg.reasoningEffort)
        val body = JsonParser.parseString(
            buildAgentRequestBody(cfg, LlmRequest(systemPrompt = "s", userPrompt = "hi"))
        ).asJsonObject
        assertEquals("low", body.get("reasoning_effort").asString)
    }

    @Test
    fun `NVIDIA 舊預設模型（已下架）自動升級成新預設`() {
        // meta/llama-3.3-70b-instruct 已被 NVIDIA 410 Gone（EOL 2026-08-26）。
        // 使用者沒自己選過模型（存的是舊預設）→ 讀設定時自動升級，不再踩死模型。
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(KEY_NVIDIA_MODEL, any()) } returns "meta/llama-3.3-70b-instruct"
        every { prefs.getString(KEY_NVIDIA_API_KEY, any()) } returns "nvapi-test"
        every { prefs.getString(KEY_NVIDIA_EFFORT, any()) } returns null
        val cfg = nvidiaLocalAiConfig(prefs)
        assertEquals(AiDefaults.NVIDIA_MODEL, cfg.model)
        assertFalse(cfg.model.contains("llama-3.3-70b"))
        // 自己選過的模型（非舊預設）不能被動到：
        val picked = mockk<SharedPreferences>()
        every { picked.getString(KEY_NVIDIA_MODEL, any()) } returns "meta/llama-3.1-8b-instruct"
        every { picked.getString(KEY_NVIDIA_API_KEY, any()) } returns "nvapi-test"
        every { picked.getString(KEY_NVIDIA_EFFORT, any()) } returns null
        assertEquals("meta/llama-3.1-8b-instruct", nvidiaLocalAiConfig(picked).model)
    }

    @Test
    fun `錯誤狀態碼依類型給可行動訊息`() {
        assertTrue(LocalAiClient.httpErrorMessage(410, "：Gone").contains("換一顆可用模型"))
        assertTrue(LocalAiClient.httpErrorMessage(404, "").contains("換一顆可用模型"))
        assertTrue(LocalAiClient.httpErrorMessage(401, "").contains("API Key"))
        assertTrue(LocalAiClient.httpErrorMessage(429, "：slow down").contains("額度或速率限制"))
        assertTrue(LocalAiClient.httpErrorMessage(400, "：model foo not found").contains("模型不存在"))
    }

    @Test
    fun `parseAgentResponse 帶回 reasoning_content 供思考卡顯示`() {
        val body = """
            {"choices":[{"message":{
                "role":"assistant",
                "content":"好的",
                "reasoning_content":"先看講義，再決定怎麼改。"
            }}]}
        """.trimIndent()
        val response = parseAgentResponse(body)
        assertEquals("先看講義，再決定怎麼改。", response.reasoning)
        assertEquals("好的", response.text)
    }

    @Test
    fun `parseAgentResponse 沒有思考時 reasoning 為 null`() {
        val body = """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""
        val response = parseAgentResponse(body)
        assertNull(response.reasoning)
    }

    @Test
    fun `NVIDIA key 留白時這一站不存在`() {
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(KEY_NVIDIA_API_KEY, any()) } returns "  "
        assertFalse(nvidiaStationConfigured(prefs))
    }

    @Test
    fun `重試尊重 Retry-After 且最久等 30 秒`() {
        assertEquals(2_000L, retryDelayMs(1, 2))
        assertEquals(30_000L, retryDelayMs(1, 120))
        assertEquals(1_500L, retryDelayMs(1, null))
        assertEquals(3_000L, retryDelayMs(2, null))
    }

    @Test
    fun `transient dns failure is retryable while refused connection is not`() {
        assertTrue(LocalAiClient.isRetryableThrowable(java.net.UnknownHostException("no dns")))
        assertTrue(LocalAiClient.isRetryableThrowable(java.net.SocketTimeoutException("slow")))
        assertFalse(LocalAiClient.isRetryableThrowable(java.net.ConnectException("refused")))
        assertTrue(LocalAiClient.isRetryableStatus(502))
        assertTrue(LocalAiClient.isRetryableStatus(429))
        assertFalse(LocalAiClient.isRetryableStatus(400))
    }

    // ── 概覽快篩站台 ──────────────────────────────────────────────────────

    private fun overviewPrefs(station: String?, nvidiaKey: String): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString(KEY_OVERVIEW_STATION, any()) } returns station
        every { prefs.getString(KEY_NVIDIA_API_KEY, any()) } returns nvidiaKey
        every { prefs.getString(KEY_NVIDIA_MODEL, any()) } returns "meta/llama-3.3-70b-instruct"
        every { prefs.getString(KEY_LOCAL_AI_BASE_URL, any()) } returns localTestBase
        every { prefs.getString(KEY_LOCAL_AI_MODEL, any()) } returns AiDefaults.LOCAL_MODEL
        every { prefs.getString(KEY_LOCAL_AI_API_KEY, any()) } returns ""
        every { prefs.getString(KEY_LOCAL_AI_EFFORT, any()) } returns "none"
        return prefs
    }

    @Test
    fun `快篩預設走 NVIDIA 有 key 時`() {
        // 沒選過（station=null）預設就是 NVIDIA 那一側。
        assertTrue(overviewUsesNvidia(overviewPrefs(station = null, nvidiaKey = "nvapi-x")))
        assertEquals(
            AiDefaults.NVIDIA_BASE_URL,
            overviewStationConfig(overviewPrefs(station = null, nvidiaKey = "nvapi-x")).baseUrl
        )
        assertTrue(overviewUsesNvidia(overviewPrefs(station = "nvidia", nvidiaKey = "nvapi-x")))
    }

    @Test
    fun `快篩選本地就走本地不碰 NVIDIA`() {
        val prefs = overviewPrefs(station = "local", nvidiaKey = "nvapi-x")
        assertFalse(overviewUsesNvidia(prefs))
        assertEquals(localTestBase, overviewStationConfig(prefs).baseUrl)
    }

    @Test
    fun `快篩選 NVIDIA 但沒 key 退回本地不整批失敗`() {
        val prefs = overviewPrefs(station = "nvidia", nvidiaKey = "  ")
        assertFalse(overviewUsesNvidia(prefs))
        assertEquals(localTestBase, overviewStationConfig(prefs).baseUrl)
    }

    @Test
    fun `概覽候選預設NVIDIA優先`() {
        val prefs = overviewPrefs(station = null, nvidiaKey = "nvapi-x")
        assertEquals(
            listOf(OVERVIEW_STATION_ID_NVIDIA, OVERVIEW_STATION_ID_LOCAL),
            overviewStationCandidates(prefs).map { it.id }
        )
    }

    @Test
    fun `概覽候選選本地時本地排前面`() {
        val prefs = overviewPrefs(station = "local", nvidiaKey = "nvapi-x")
        assertEquals(
            listOf(OVERVIEW_STATION_ID_LOCAL, OVERVIEW_STATION_ID_NVIDIA),
            overviewStationCandidates(prefs).map { it.id }
        )
    }

    @Test
    fun `概覽候選NVIDIA沒key就只剩本地`() {
        val prefs = overviewPrefs(station = null, nvidiaKey = "  ")
        assertEquals(
            listOf(OVERVIEW_STATION_ID_LOCAL),
            overviewStationCandidates(prefs).map { it.id }
        )
    }
}
