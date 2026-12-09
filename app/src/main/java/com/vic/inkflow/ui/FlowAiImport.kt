package com.vic.inkflow.ui

import com.google.gson.JsonParser

/**
 * AI 面板「圈選回覆」的 JSON → 可直接接進 Flow 文件的 Markdown。
 *
 * 為什麼不直接拼 `t`：`AiWebPanel` 的 collect 腳本會回傳**陣列**（使用者可能圈了
 * 好幾塊：段落、表格、公式），每一塊的 `t` 已經是 `texify()` 處理過的文字
 * （MathML → LaTeX）。文件只要「段落之間空一行」，不要保留圈選的邊界雜訊。
 *
 * 與 Windows 的 `aiAppendToDoc` 同一語意：接在目前內容後面、空行分隔、
 * 上限 20000 字（FlowRpc.kt 也是 `reply.take(20000)`）。
 *
 * 解析刻意用 Gson，不用 `org.json`：`app` 的 `testOptions` 開了
 * `isReturnDefaultValues = true`，JVM 單測裡的 `org.json.JSONArray` 是 Android
 * stub，`length()` 一律回 0、`optJSONObject()` 回 null，而且不丟例外——會讓
 * 「圈選」在單測裡看起來永遠是空的。Gson 是真的解析器，裝置與單測行為一致。
 */
internal fun flowPicksToMarkdown(json: String, limit: Int = 20_000): String {
    if (json.isBlank()) return ""
    val root = runCatching { JsonParser.parseString(json) }.getOrNull()
    if (root == null || !root.isJsonArray) {
        // 舊版殼／單塊回覆可能直接丟純文字，不是 JSON 陣列。原樣接住，
        // 總比「圈了卻什麼都沒寫進去」好。
        return json.trim().take(limit)
    }
    val blocks = mutableListOf<String>()
    for (element in root.asJsonArray) {
        val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val text = obj.get("t")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString?.trim().orEmpty()
        if (text.isNotEmpty()) blocks.add(text)
    }
    return blocks.joinToString("\n\n").take(limit).trim()
}
