package com.vic.inkflow.ui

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
    applied = applied
)

fun LocalChatMessage.toEntity(docId: String, snapshotHash: String? = null): FlowAiMessageEntity =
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
        createdAt = System.currentTimeMillis()
    )

/** 文件快照指紋（FNV-1a，32-bit）：只用來提示「文件在 AI 思考期間被改過」。 */
fun flowDocHash(text: String): String {
    var h = 0x811c9dc5.toInt()
    for (ch in text) {
        h = h xor ch.code
        h *= 0x01000193
    }
    return (h.toLong() and 0xFFFFFFFFL).toString(36)
}
