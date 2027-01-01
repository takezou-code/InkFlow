package com.vic.inkflow.ai

import com.vic.inkflow.agent.AgentGoal
import com.vic.inkflow.agent.AgentLoop
import com.vic.inkflow.agent.AgentProvider
import com.vic.inkflow.agent.AgentTool
import com.vic.inkflow.agent.LlmError
import com.vic.inkflow.agent.LlmErrorKind
import com.vic.inkflow.agent.LlmRequest
import com.vic.inkflow.agent.LlmResponse

/**
 * Bridges the iOS AI screen to the shared [AgentLoop] (M4).
 *
 * The shared loop owns the multi-step tool-calling state machine and the
 * answer schema; iOS only supplies an [AgentProvider] (the OpenAI-compatible
 * HTTP call) and the tool list. Keeping the adapter in `iosMain` means the UI
 * calls one suspend function and never touches agent steps.
 */
class IosAiHost(
    private val provider: AgentProvider,
    private val tools: List<AgentTool> = emptyList(),
    private val maxSteps: Int = 4
) {
    suspend fun run(
        instruction: String,
        documentText: String = "",
        pageHint: String = ""
    ): String {
        // answerMode=true: the shared loop produces a cited AgentAnswer instead
        // of a LessonNote (which is the default). Without this the run always
        // ends in a lesson-note schema and mobile AI answers are garbage.
        val loop = AgentLoop(
            provider = provider,
            tools = tools,
            maxSteps = maxSteps,
            answerMode = true
        )
        val outcome = loop.run(
            AgentGoal(
                instruction = instruction,
                pageHint = pageHint,
                documentText = documentText
            )
        )
        val answer = outcome.answer?.markdown
        return answer?.takeIf { it.isNotBlank() }
            ?: outcome.failure
            ?: outcome.rawAnswer?.takeIf { it.isNotBlank() }
            ?: "No answer produced (check API key / endpoint)"
    }
}

/** A provider that forwards the shared [LlmRequest] to an OpenAI-compatible endpoint. */
class IosHttpAgentProvider(
    private val endpoint: String,
    private val apiKey: String,
    private val model: String,
    /** Performs the HTTP POST and returns the raw JSON body, or null on failure. */
    private val post: suspend (bodyJson: String) -> String?
) : AgentProvider {

    override suspend fun complete(request: LlmRequest, onReasoningDelta: (String) -> Unit): LlmResponse {
        val body = buildBody(request)
        val raw = post(body)
        if (raw == null) {
            return LlmResponse(text = "", error = LlmError(LlmErrorKind.Network, "request failed"))
        }
        return parseResponse(raw)
    }

    private fun buildBody(request: LlmRequest): String {
        val msgs = buildString {
            append("""{"role":"system","content":${q(request.systemPrompt)}},""")
            append("""{"role":"user","content":${q(request.userPrompt)}}""")
        }
        return """{"model":${q(model)},"messages":[$msgs],"temperature":${request.temperature ?: 0.2}}"""
    }

    private fun parseResponse(raw: String): LlmResponse {
        // Minimal extraction: content string and optional usage. The shared
        // Json parser would be better but the response shape is flat enough.
        val text = extractString(raw, "\"content\"") ?: ""
        return if (raw.contains("\"error\"")) {
            LlmResponse(text = "", error = LlmError(LlmErrorKind.MalformedResponse, raw.take(200)))
        } else {
            LlmResponse(text = text)
        }
    }

    private fun extractString(json: String, key: String): String? {
        val idx = json.indexOf(key)
        if (idx < 0) return null
        val colon = json.indexOf(':', idx + key.length)
        if (colon < 0) return null
        var i = colon + 1
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        val sb = StringBuilder()
        i++
        while (i < json.length) {
            val c = json[i]
            if (c == '\\' && i + 1 < json.length) {
                val n = json[i + 1]
                sb.append(
                    when (n) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        '"' -> '"'
                        '\\' -> '\\'
                        else -> n
                    }
                )
                i += 2
            } else if (c == '"') {
                break
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun q(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
