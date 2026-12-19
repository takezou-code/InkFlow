package com.vic.inkflow.ui

import com.google.gson.JsonParser
import com.vic.inkflow.data.FlowAiMessageEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Flow AI 訊息的兩個邊界：
 * - Room（[FlowAiMessageEntity]）
 * - 逐字稿 WebView（`window.aiChat` 的 JSON）
 *
 * 只在這裡轉換，避免 UI、DB、JS 三邊各自拼一次欄位名。
 */

/** 逐字稿 WebView 內用的穩定 id（同一則訊息在落庫前後要對得上）。 */
fun LocalChatMessage.chatId(): String = if (dbId > 0) "db-$dbId" else "tmp-$id"

fun LocalChatMessage.toChatJson(): JSONObject = JSONObject()
    .put("id", chatId())
    .put("role", role)
    .put("content", content)
    .put("reasoning", reasoning)
    .put("streaming", streaming)
    .put("error", error)
    .put("kind", kind)
    .put("applied", applied)

fun List<LocalChatMessage>.toChatJson(): String {
    val arr = JSONArray()
    forEach { arr.put(it.toChatJson()) }
    return arr.toString()
}

fun FlowAiMessageEntity.toChatMessage(): LocalChatMessage = LocalChatMessage(
    role = role,
    content = content,
    reasoning = reasoning,
    streaming = false,
    error = error,
    id = id,
    dbId = id,
    kind = kind,
    editsJson = editsJson,
    applied = applied,
    agentTrace = agentTrace,
    ownerDocId = docId
)

fun LocalChatMessage.toEntity(
    docId: String,
    conversationId: Long,
    snapshotHash: String? = null
): FlowAiMessageEntity =
    FlowAiMessageEntity(
        id = 0,
        docId = docId,
        role = role,
        content = content,
        reasoning = reasoning,
        error = error,
        kind = kind,
        editsJson = editsJson,
        applied = applied,
        docSnapshotHash = snapshotHash,
        createdAt = System.currentTimeMillis(),
        conversationId = conversationId,
        agentTrace = agentTrace
    )

/**
 * 對話的暫名：第一則使用者訊息的開頭。
 *
 * 只當「AI 自動命名還沒回來」期間的顯示名；AI 命名成功會以 CAS 覆寫
 * （`renameIfUntouched`），使用者手動改名永遠贏。
 */
fun conversationTitleFallback(firstMessage: String): String =
    firstMessage.lineSequence().firstOrNull { it.isNotBlank() }
        ?.trim()
        ?.take(24)
        ?.ifEmpty { null }
        ?: "新的對話"

/** agent trace 的 JSON：整包寫進訊息列，畫面用 [agentTraceLine] 讀成一行小字。 */
fun buildAgentTraceJson(model: String, trace: com.vic.inkflow.agent.AgentRunTrace): String {
    val obj = com.google.gson.JsonObject().apply {
        addProperty("model", model)
        addProperty("steps", trace.steps)
        addProperty("toolCalls", trace.toolCalls)
        addProperty("promptChars", trace.promptChars)
        addProperty("answerChars", trace.answerChars)
        trace.promptTokens?.let { addProperty("promptTokens", it) }
        trace.completionTokens?.let { addProperty("completionTokens", it) }
        addProperty("durationMs", trace.durationMs)
        trace.failure?.let { addProperty("failure", it) }
    }
    return obj.toString()
}

/**
 * trace JSON → 給使用者看的一行小字（「3 步 · 2 工具 · 12.4k→1.2k tokens · 8.2s」）。
 *
 * tokens 沒有（端點沒回 usage）就整段略過，不放「?」——數字列是給人比對用的，
 * 放一堆問號反而像壞掉。失敗短句放在最後。
 * 用 Gson 不用 org.json：JVM 單測的 org.json 是空殼（見 pitfalls，FlowAiImport 同一課）。
 */
fun agentTraceLine(json: String?): String? {
    if (json.isNullOrBlank()) return null
    val obj = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
    val parts = mutableListOf<String>()
    obj.getInt("steps", -1).takeIf { it >= 0 }?.let { parts.add("$it 步") }
    obj.getInt("toolCalls", -1).takeIf { it > 0 }?.let { parts.add("$it 工具") }
    val prompt = obj.getInt("promptTokens", -1)
    val completion = obj.getInt("completionTokens", -1)
    if (prompt >= 0 || completion >= 0) {
        fun k(n: Int) = if (n >= 1000) "%.1fk".format(n / 1000f) else "$n"
        val tokens = when {
            prompt >= 0 && completion >= 0 -> "${k(prompt)}→${k(completion)} tokens"
            prompt >= 0 -> "${k(prompt)} tokens"
            else -> "${k(completion)} tokens"
        }
        parts.add(tokens)
    }
    obj.getLong("durationMs", -1).takeIf { it >= 0 }?.let {
        parts.add("%.1fs".format(it / 1000f))
    }
    obj.getString("failure").takeIf { it.isNotBlank() }?.let { parts.add("失敗：$it") }
    if (parts.isEmpty()) return null
    return parts.joinToString(" · ")
}

/** Gson 的 JsonObject 沒有帶預設值的取值；包一層讓缺 key＝預設值，語意同 org.json 的 opt。 */
private fun com.google.gson.JsonObject.getInt(name: String, default: Int): Int =
    (get(name) as? com.google.gson.JsonPrimitive)?.takeIf { it.isNumber }?.asInt ?: default

private fun com.google.gson.JsonObject.getLong(name: String, default: Long): Long =
    (get(name) as? com.google.gson.JsonPrimitive)?.takeIf { it.isNumber }?.asLong ?: default

private fun com.google.gson.JsonObject.getString(name: String): String =
    (get(name) as? com.google.gson.JsonPrimitive)?.takeIf { it.isString }?.asString ?: ""

/**
 * AgentLoop 的英文失敗字串 → 給使用者看的中文說明。
 *
 * 迴圈內部字串保持英文（單測釘著、logcat 好搜），但它們不該原樣貼到畫面上——
 * 使用者看到 `the model did not answer in the expected shape` 只會一頭霧水。
 */
fun userFacingAgentFailure(raw: String): String = when {
    raw.contains("expected shape") ->
        "AI 的回覆格式不正確（資料已收集好，換個模型或再試一次）"
    raw.contains("usable answer") -> "AI 沒有產生可用回答"
    raw.contains("usable edit plan") -> "AI 沒有產生可用的修改計畫"
    raw.contains("usable note") -> "AI 沒有產生可用摘要"
    raw.contains("no JSON value") -> "AI 沒有回覆內容"
    else -> raw
}

/** 文件快照指紋（FNV-1a，32-bit）：只用來提示「文件在 AI 思考期間被改過」。 */
fun flowDocHash(text: String): String {
    var h = 0x811c9dc5.toInt()
    for (ch in text) {
        h = h xor ch.code
        h *= 0x01000193
    }
    return (h.toLong() and 0xFFFFFFFFL).toString(36)
}
