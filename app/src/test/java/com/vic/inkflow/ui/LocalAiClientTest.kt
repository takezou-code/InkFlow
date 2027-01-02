package com.vic.inkflow.ui

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress

/**
 * 用本機 mock 的 OpenAI 相容端點，釘住真正的 HTTP/SSE 路徑：
 * 位址拼接、`data:` 解析、reasoning 與 content 分流、LaTeX 正規化、模型過濾。
 *
 * 這比「上平板點一次」可靠：模型或 LM Studio 版本換了也不會讓這裡誤綠，
 * 因為這裡測的是我們的協定實作，不是對方程式的脾氣。
 */
class LocalAiClientTest {

    private lateinit var server: HttpServer
    private var base = ""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/models") { ex ->
            respond(
                ex, 200, "application/json",
                """{"object":"list","data":[{"id":"m1"},{"id":"text-embedding-x"}]}"""
            )
        }
        server.createContext("/v1/chat/completions") { ex ->
            val body = buildString {
                append("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"content\":\"\\\\(x\\\\)\"}}]}\n\n")
                append("data: {\"choices\":[{\"delta\":{\"content\":\" ok\"}}]}\n\n")
                append("data: [DONE]\n\n")
            }
            respond(ex, 200, "text/event-stream", body)
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}/v1"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `串流回覆會組成完整Markdown並保留思考`() = runBlocking {
        val events = LocalAiClient.chat(
            LocalAiConfig(baseUrl = base, model = "m1"),
            listOf(LocalAiMessage("user", "hi"))
        ).toList()

        val done = events.filterIsInstance<LocalAiEvent.Done>().single()
        assertEquals("\$x\$ ok", done.full)
        assertTrue(events.any { it is LocalAiEvent.Reasoning })
        assertEquals(1, events.count { it is LocalAiEvent.Done })
    }

    @Test
    fun `模型清單會濾掉embedding`() = runBlocking {
        val list = LocalAiClient.listModels(
            LocalAiConfig(baseUrl = base, model = "m1")
        ).getOrThrow()
        assertEquals(listOf("m1"), list)
    }

    @Test
    fun `測試連線送GET models並帶Authorization`() = runBlocking {
        var authHeader: String? = null
        val authServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        authServer.createContext("/v1/models") { ex ->
            authHeader = ex.requestHeaders.getFirst("Authorization")
            assertEquals("GET", ex.requestMethod)
            respond(ex, 200, "application/json", """{"data":[{"id":"m1"},{"id":"m2"}]}""")
        }
        authServer.start()
        try {
            val url = "http://127.0.0.1:${authServer.address.port}/v1"
            val result = LocalAiClient.testConnection(
                LocalAiConfig(baseUrl = url, model = "m1", apiKey = "secret-key"),
                expectedModel = "m1"
            )
            assertEquals("Bearer secret-key", authHeader)
            val status = result.toStatus()
            assertEquals(AiConnectionStatusKind.OK, status.kind)
            assertTrue(status.text.contains("2 個可用模型"))
        } finally {
            authServer.stop(0)
        }
    }

    @Test
    fun `測試連線401顯示認證失敗`() = runBlocking {
        val authServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        authServer.createContext("/v1/models") { ex ->
            respond(ex, 401, "application/json", """{"error":{"message":"bad key"}}""")
        }
        authServer.start()
        try {
            val url = "http://127.0.0.1:${authServer.address.port}/v1"
            val status = LocalAiClient.testConnection(
                LocalAiConfig(baseUrl = url, model = "m1", apiKey = "wrong")
            ).toStatus()
            assertEquals(AiConnectionStatusKind.ERROR, status.kind)
            assertTrue(status.text.contains("認證失敗"))
            assertTrue(status.text.contains("API Key"))
        } finally {
            authServer.stop(0)
        }
    }

    private fun respond(ex: HttpExchange, code: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", type)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
