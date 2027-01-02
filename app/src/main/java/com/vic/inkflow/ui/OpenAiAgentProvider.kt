package com.vic.inkflow.ui

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vic.inkflow.agent.AgentProvider
import com.vic.inkflow.agent.LlmError
import com.vic.inkflow.agent.LlmErrorKind
import com.vic.inkflow.agent.LlmRequest
import com.vic.inkflow.agent.LlmResponse
import com.vic.inkflow.agent.LlmToolCall
import com.vic.inkflow.agent.LlmUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets

/**
 * OpenAI 相容端點（Basalt）的 [AgentProvider] 實作 — M5b。
 *
 * 與串流的 [LocalAiClient.chat] 是兩條路：agent 迴圈（`:shared` AgentLoop）一輪只要
 * 一個完整回覆 — 要嘛是 tool_calls（gather 階段），要嘛是受 schema 約束的 JSON
 * （compose 階段）。兩者不能同輪並存，迴圈那邊已經分好，這裡照 `tools` / `responseSchema`
 * 有沒有設分別送 `tools` 或 `response_format`。
 *
 * 已對 Basalt 實測（2026-12-13/14）：`/props` 回 `supports_tool_calls: true`、原生
 * tool_calls 參數為合法 JSON、`response_format` json_schema strict 可用且回正確 JSON。
 */
class OpenAiAgentProvider(private val config: LocalAiConfig) : AgentProvider {

    // Basalt 已驗證；指向不支援的端點時 gather 第一輪就會以 LlmError 回來，迴圈會停下並回報。
    override val supportsToolCalls: Boolean = true

    override suspend fun complete(request: LlmRequest, onReasoningDelta: (String) -> Unit): LlmResponse = withContext(Dispatchers.IO) {
        if (!config.ready) {
            return@withContext LlmResponse(
                text = "",
                error = LlmError(LlmErrorKind.NotRunning, "尚未設定本地模型（位址或模型為空）")
            )
        }
        if (request.images.isNotEmpty()) {
            // Basalt 的模型是純文字（/props: modalities.vision=false）；假裝能看圖只會得到亂答。
            return@withContext LlmResponse(
                text = "",
                error = LlmError(
                    LlmErrorKind.ModelUnsupported,
                    "這個模型端點不支援圖片輸入（agent 的讀筆記工具目前也只回文字）"
                )
            )
        }

        Log.i(
            TAG,
            "agent model=${config.model} tools=${request.tools.size} " +
                "schema=${request.responseSchema?.name} base=${config.baseUrl}"
        )

        // 思考型模型＋大段 Markdown 的 propose_edit：1600 tokens 會把 tool call 的
        // arguments 截在半路（finish_reason=length，2026-12-17 平板 logcat 實測），
        // 迴圈只看到「arguments 不是 JSON」就鬼打牆重試。gather（帶 tools）直接給
        // 8192；真的還被截斷就在同一個 HTTP 成功路徑把額度加倍重送（上限 16384），
        // 不消耗 HTTP 失敗重試次數。
        var budget = request.maxTokens ?: defaultAgentMaxTokens(request)
        var budgetRetries = 0
        var attempt = 0
        var lastFailure: LlmResponse? = null
        // 先試串流（思考邊到邊顯示）；端點不認 stream 就自動退回整包，不讓相容性變差。
        var useStream = true
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            val body = buildAgentRequestBody(config, request.copy(maxTokens = budget), stream = useStream)
            val outcome = try {
                postOnce(body, onReasoningDelta, useStream)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // disconnect 造成的 SocketException 不是模型錯誤：協程已被取消就照取消還回去，
                // 否則迴圈會把「使用者按了停止」誤報成伺服器壞了。
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("agent request cancelled").apply { initCause(t) }
                }
                val message = LocalAiClient.friendlyError(t, config.baseUrl)
                val response = LlmResponse(text = "", error = LlmError(kindFor(t), message))
                if (!isRetryableThrowable(t) || attempt >= MAX_ATTEMPTS) {
                    Log.w(TAG, "agent failed: $message", t)
                    return@withContext response
                }
                lastFailure = response
                val wait = retryDelayMs(attempt, null)
                Log.w(TAG, "agent failed ($message), retry $attempt in ${wait}ms")
                delay(wait)
                continue
            }

            if (outcome.code in 200..299) {
                val response = outcome.streamedResponse ?: parseAgentResponse(outcome.body)
                val finish = outcome.finishReason ?: finishReasonOf(outcome.body)
                val effectiveFinish = finish
                if (effectiveFinish == "length" && response.error == null &&
                    budget < AGENT_OUTPUT_MAX_TOKENS && budgetRetries < MAX_BUDGET_RETRIES
                ) {
                    val next = (budget * 2).coerceAtMost(AGENT_OUTPUT_MAX_TOKENS)
                    Log.w(TAG, "agent reply truncated at max_tokens=$budget, retry with $next")
                    budget = next
                    budgetRetries++
                    // 不是 HTTP 失敗，不消耗重試次數。
                    attempt--
                    continue
                }
                Log.i(
                    TAG,
                    "agent done chars=${response.text.length} toolCalls=${response.toolCalls.size} " +
                        "error=${response.error?.kind} attempt=$attempt maxTokens=$budget"
                )
                return@withContext response
            }

            // 串流被端點拒絕（有些後端不支援 stream＋tools）：改整包再送一次，不算失敗。
            if (useStream && (outcome.code == 400 || outcome.code == 422)) {
                Log.w(TAG, "agent stream rejected (${outcome.code}), retry non-streaming")
                useStream = false
                attempt--
                continue
            }

            val detail = LocalAiClient.errorSuffix(outcome.body)
            val response = LlmResponse(
                text = "",
                error = LlmError(
                    if (outcome.code == 429) LlmErrorKind.RateLimited else LlmErrorKind.Unknown,
                    LocalAiClient.httpErrorMessage(outcome.code, detail)
                )
            )
            if (!isRetryableStatus(outcome.code) || attempt >= MAX_ATTEMPTS) {
                Log.w(TAG, "agent http ${outcome.code}$detail attempt=$attempt")
                return@withContext response
            }
            lastFailure = response
            val wait = retryDelayMs(attempt, outcome.retryAfterSeconds)
            Log.w(TAG, "agent http ${outcome.code}, retry $attempt in ${wait}ms")
            delay(wait)
        }
        lastFailure ?: LlmResponse(
            text = "",
            error = LlmError(LlmErrorKind.Unknown, "模型端點沒有回應")
        )
    }

    /** One HTTP round trip, with the cancellation hook that unblocks a stuck read. */
    private suspend fun postOnce(
        body: String,
        onReasoningDelta: (String) -> Unit,
        stream: Boolean
    ): HttpOutcome {
        var opened: HttpURLConnection? = null
        try {
            val conn = LocalAiClient.open(config, "/chat/completions", "POST")
            opened = conn
            // 取消時 disconnect 打斷阻塞的 read；呼叫端的 catch 再依 isActive 轉回 CancellationException。
            currentCoroutineContext()[Job]?.invokeOnCompletion { runCatching { conn.disconnect() } }

            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }

            val code = conn.responseCode
            val retryAfter = conn.getHeaderField("Retry-After")
                ?.trim()
                ?.toIntOrNull()
            if (code !in 200..299) {
                val text = LocalAiClient.readAll(conn.errorStream)
                return HttpOutcome(code, text, retryAfter)
            }
            if (!stream) {
                return HttpOutcome(code, LocalAiClient.readAll(conn.inputStream), retryAfter)
            }
            return readStreamingBody(code, conn, retryAfter, onReasoningDelta)
        } finally {
            runCatching { opened?.disconnect() }
        }
    }

    /**
     * 讀 SSE 串流：思考（reasoning_content）邊到邊回呼，正文/tool_calls 累積成
     * 一般 [LlmResponse]，讓上層迴圈完全不用改。
     *
     * 有些端點不認 stream、直接回一整包 JSON：第一個非空行不是 `data:` 時整包
     * 交回去當普通回應解析（見 [HttpOutcome.body]），相容性不受影響。
     */
    private fun readStreamingBody(
        code: Int,
        conn: HttpURLConnection,
        retryAfter: Int?,
        onReasoningDelta: (String) -> Unit
    ): HttpOutcome {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val calls = LinkedHashMap<Int, ToolCallBuilder>()
        var finishReason: String? = null
        var usage: LlmUsage? = null
        var sawSse = false
        val raw = StringBuilder()

        conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (!sawSse) {
                    if (line.isBlank()) continue
                    if (!line.startsWith("data:")) {
                        // 不是 SSE：把目前讀到的（含這行）整包交回去。
                        raw.append(line).append('\n')
                        raw.append(reader.readText())
                        return HttpOutcome(code, raw.toString(), retryAfter)
                    }
                    sawSse = true
                }
                if (!line.startsWith("data:")) continue
                val payload = line.substring(5).trim()
                if (payload.isEmpty() || payload == "[DONE]") continue
                val chunk = runCatching { JsonParser.parseString(payload).asJsonObject }.getOrNull()
                    ?: continue
                runCatching {
                    chunk.getAsJsonObject("usage")?.let { u ->
                        usage = LlmUsage(
                            promptTokens = u.get("prompt_tokens")?.takeIf { it.isJsonPrimitive }?.asInt,
                            completionTokens = u.get("completion_tokens")?.takeIf { it.isJsonPrimitive }?.asInt
                        )
                    }
                }
                val choice = runCatching {
                    chunk.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                }.getOrNull() ?: continue
                choice.get("finish_reason")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.let { finishReason = it }
                val delta = runCatching {
                    choice.getAsJsonObject("delta") ?: choice.getAsJsonObject("message")
                }.getOrNull() ?: continue

                val think = delta.get("reasoning_content")
                    ?.takeIf { it.isJsonPrimitive }
                    ?.let { runCatching { it.asString }.getOrNull() }
                    .orEmpty()
                if (think.isNotEmpty()) {
                    reasoning.append(think)
                    onReasoningDelta(think)
                }
                delta.get("content")?.takeIf { it.isJsonPrimitive }?.let {
                    content.append(runCatching { it.asString }.getOrNull().orEmpty())
                }
                delta.getAsJsonArray("tool_calls")?.forEach { element ->
                    val call = runCatching { element.asJsonObject }.getOrNull() ?: return@forEach
                    val index = call.get("index")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                    val builder = calls.getOrPut(index) { ToolCallBuilder() }
                    call.get("id")?.takeIf { it.isJsonPrimitive }?.asString
                        ?.takeIf { it.isNotBlank() }?.let { builder.id = it }
                    call.getAsJsonObject("function")?.let { fn ->
                        fn.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                            ?.takeIf { it.isNotBlank() }?.let { builder.name = it }
                        fn.get("arguments")?.let { args ->
                            when {
                                args.isJsonNull -> Unit
                                args.isJsonPrimitive -> builder.arguments.append(args.asString)
                                else -> builder.arguments.append(args.toString())
                            }
                        }
                    }
                }
            }
        }

        if (!sawSse) {
            // 空回應（沒有 data: 也沒有內容）：交給上層當一般（壞）回應處理。
            return HttpOutcome(code, raw.toString(), retryAfter)
        }

        val toolCalls = calls.toSortedMap().values.mapNotNull { builder ->
            val name = builder.name.trim()
            if (name.isBlank()) null else LlmToolCall(
                id = builder.id,
                name = name,
                argumentsJson = builder.arguments.toString().ifBlank { "{}" }
            )
        }
        val response = LlmResponse(
            text = content.toString(),
            usage = usage,
            toolCalls = toolCalls,
            reasoning = reasoning.toString().takeIf { it.isNotBlank() }
        )
        Log.i(
            TAG,
            "parse finish=$finishReason reasoningChars=${reasoning.length} " +
                "contentChars=${content.length} streamed=true"
        )
        return HttpOutcome(code, "", retryAfter, response, finishReason)
    }

    private class ToolCallBuilder {
        var id: String = ""
        var name: String = ""
        val arguments = StringBuilder()
    }

    private fun isRetryableStatus(code: Int): Boolean = code == 429 || code in 500..599

    /**
     * A refused connection means the server is off and retrying would wait
     * just as long, so that one is not retried. DNS hiccups on a tablet
     * (Wi-Fi sleep/reconnect) fail fast and usually resolve themselves a
     * second later — a long agent run should not lose its completed tool
     * steps to one failed lookup. A read that timed out or broke mid-flight
     * also usually succeeds on the next try.
     */
    private fun isRetryableThrowable(t: Throwable): Boolean = when (t) {
        is java.net.ConnectException -> false
        is java.net.UnknownHostException -> true
        is java.net.SocketTimeoutException -> true
        is java.io.IOException -> true
        else -> false
    }

    private fun kindFor(t: Throwable): LlmErrorKind = when (t) {
        is java.net.UnknownHostException, is java.net.ConnectException -> LlmErrorKind.NotRunning
        is java.net.SocketTimeoutException -> LlmErrorKind.Network
        else -> LlmErrorKind.Unknown
    }

    private data class HttpOutcome(
        val code: Int,
        val body: String,
        val retryAfterSeconds: Int?,
        /** 串流已解析好的回應；非串流或非 SSE 回應為 null，改由 [body] 解析。 */
        val streamedResponse: LlmResponse? = null,
        val finishReason: String? = null
    )

    private companion object {
        const val TAG = "LocalAiAgent"
        const val MAX_ATTEMPTS = 3
        /** 被 finish_reason=length 截斷時最多再加倍幾次額度。 */
        const val MAX_BUDGET_RETRIES = 4
    }
}

/** 沒指定 max_tokens 時的預設：帶 tools 的 gather 請求要放得下整段 propose_edit。 */
internal fun defaultAgentMaxTokens(request: LlmRequest): Int =
    if (request.tools.isNotEmpty()) AGENT_TOOL_MAX_TOKENS else AGENT_DEFAULT_MAX_TOKENS

internal const val AGENT_DEFAULT_MAX_TOKENS = 1600
internal const val AGENT_TOOL_MAX_TOKENS = 8192
internal const val AGENT_OUTPUT_MAX_TOKENS = 16384

/** 讀 `choices[0].finish_reason`（缺欄位或不是 JSON 時回 null）。 */
internal fun finishReasonOf(text: String): String? = runCatching {
    JsonParser.parseString(text).asJsonObject
        .getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
        ?.get("finish_reason")?.takeIf { it.isJsonPrimitive }?.asString
}.getOrNull()

/**
 * How long to wait before retrying a failed agent request.
 *
 * `Retry-After` wins when the server sent one (NVIDIA's free tier throttles at
 * 40 RPM and does send it); otherwise back off 1.5s, then 3s. Capped at 30s:
 * an agent turn the user is waiting on should not disappear into a long sleep.
 */
internal fun retryDelayMs(attempt: Int, retryAfterSeconds: Int?): Long {
    if (retryAfterSeconds != null && retryAfterSeconds > 0) {
        return retryAfterSeconds.coerceAtMost(30) * 1_000L
    }
    return (1L shl (attempt - 1).coerceIn(0, 4)) * 1_500L
}

/**
 * 組一輪 agent 請求的 body（純函式，單測直接覆蓋）。
 *
 * - 有 tools → 送 OpenAI `tools`＋`tool_choice:auto`，且不送 `response_format`
 *   （引擎同一輪不能既約束形狀又讓模型自由呼叫工具，迴圈的分工就是兩個階段）。
 * - 有 schema → 送 `response_format` json_schema（strict）。Basalt 已實測可用；
 *   schema 文件本身就是迴圈給的 JSON Schema，解析不進去就送空物件，靠提示詞與驗證兜底。
 * - `parameters` 同理：解析 `parametersJson`，失敗送空物件（工具那側會以 schema 不符回報）。
 */
internal fun buildAgentRequestBody(
    config: LocalAiConfig,
    request: LlmRequest,
    stream: Boolean = true
): String {
    val root = JsonObject()
    root.addProperty("model", config.model)
    root.addProperty("stream", stream)
    root.addProperty("temperature", request.temperature ?: 0.2)
    root.addProperty("max_tokens", request.maxTokens ?: defaultAgentMaxTokens(request))
    if (config.reasoningEffort.isNotBlank()) {
        root.addProperty("reasoning_effort", config.reasoningEffort)
    }

    val messages = JsonArray()
    if (request.systemPrompt.isNotBlank()) {
        messages.add(message("system", request.systemPrompt))
    }
    messages.add(message("user", request.userPrompt))
    root.add("messages", messages)

    if (request.tools.isNotEmpty()) {
        val tools = JsonArray()
        for (tool in request.tools) {
            val fn = JsonObject()
            fn.addProperty("name", tool.name)
            fn.addProperty("description", tool.description)
            fn.add("parameters", parseJsonOrEmpty(tool.parametersJson))
            val wrapper = JsonObject()
            wrapper.addProperty("type", "function")
            wrapper.add("function", fn)
            tools.add(wrapper)
        }
        root.add("tools", tools)
        root.addProperty("tool_choice", "auto")
    }

    request.responseSchema?.let { schema ->
        val jsonSchema = JsonObject()
        jsonSchema.addProperty("name", schema.name)
        jsonSchema.addProperty("strict", true)
        jsonSchema.add("schema", parseJsonOrEmpty(schema.document))
        val format = JsonObject()
        format.addProperty("type", "json_schema")
        format.add("json_schema", jsonSchema)
        root.add("response_format", format)
    }

    return Gson().toJson(root)
}

/**
 * 解析一整包（非串流）OpenAI 回應（純函式，單測直接覆蓋）。
 *
 * tool_calls 的 `arguments` 依規格是字串，但有些伺服器直接回物件 — 兩種都收。
 * `content` 可能是 null（純 tool call 時 Basalt 就回 null），當空字串，不要炸。
 */
internal fun parseAgentResponse(text: String): LlmResponse {
    val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
        ?: return malformed("無法解析伺服器回應（不是 JSON）")
    val message = runCatching {
        root.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject?.getAsJsonObject("message")
    }.getOrNull()
        ?: return malformed("回應缺少 choices/message（不是 OpenAI 相容端點？）")

    val content = message.get("content")
        ?.takeIf { it.isJsonPrimitive }
        ?.let { runCatching { it.asString }.getOrNull() }
        .orEmpty()

    // 思考型模型（NVIDIA qwen4 等）的 reasoning_content：原樣帶回給 loop，
    // 讓逐字稿的「思考過程」卡顯示模型在想什麼（2026-12-20 要求）。
    val reasoning = message.get("reasoning_content")
        ?.takeIf { it.isJsonPrimitive }
        ?.let { runCatching { it.asString }.getOrNull() }
        ?.takeIf { it.isNotBlank() }

    // 診斷埋點：思考型模型（NVIDIA qwen4）在額度耗盡時 content 回空、思考全在
    // reasoning_content——只看 content 長度分不出「模型壞了」還是「額度不夠」。
    runCatching {
        val finishReason = root.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
            ?.get("finish_reason")?.takeIf { it.isJsonPrimitive }?.asString
        val reasoningChars = reasoning?.length ?: 0
        Log.i(
            "LocalAiAgent",
            "parse finish=$finishReason reasoningChars=$reasoningChars contentChars=${content.length}"
        )
    }

    val toolCalls = runCatching {
        message.getAsJsonArray("tool_calls")?.mapNotNull { el ->
            val call = el.asJsonObject
            val fn = call.getAsJsonObject("function") ?: return@mapNotNull null
            val name = fn.get("name")?.asStringOrNull().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val argsElement = fn.get("arguments")
            val arguments = when {
                argsElement == null || argsElement.isJsonNull -> "{}"
                argsElement.isJsonPrimitive -> argsElement.asString
                else -> argsElement.toString()
            }
            LlmToolCall(
                id = call.get("id")?.asStringOrNull().orEmpty(),
                name = name,
                argumentsJson = arguments
            )
        }
    }.getOrNull().orEmpty()

    val usage = runCatching {
        root.getAsJsonObject("usage")?.let { u ->
            LlmUsage(
                promptTokens = u.get("prompt_tokens")?.takeIf { it.isJsonPrimitive }?.asInt,
                completionTokens = u.get("completion_tokens")?.takeIf { it.isJsonPrimitive }?.asInt
            )
        }
    }.getOrNull()

    return LlmResponse(text = content, usage = usage, toolCalls = toolCalls, reasoning = reasoning)
}

private fun malformed(message: String): LlmResponse =
    LlmResponse(text = "", error = LlmError(LlmErrorKind.MalformedResponse, message))

private fun message(role: String, content: String): JsonObject = JsonObject().apply {
    addProperty("role", role)
    addProperty("content", content)
}

private fun parseJsonOrEmpty(json: String) = runCatching { JsonParser.parseString(json) }
    .getOrNull()?.takeIf { it.isJsonObject } ?: JsonObject()

private fun com.google.gson.JsonElement?.asStringOrNull(): String? =
    this?.takeIf { it.isJsonPrimitive }?.asString
