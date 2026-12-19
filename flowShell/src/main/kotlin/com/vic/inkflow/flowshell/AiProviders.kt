package com.vic.inkflow.flowshell

data class AiProvider(val label: String, val url: String)

/** AI 分頁可選的網站。切換點只有一個：設定 → AI。 */
val AI_PROVIDERS = listOf(
    AiProvider("Gemini", "https://gemini.google.com/app"),
    AiProvider("ChatGPT", "https://chatgpt.com/"),
    AiProvider("Claude", "https://claude.ai/new"),
    AiProvider("DeepSeek", "https://chat.deepseek.com/"),
    AiProvider("Grok", "https://grok.com/"),
    AiProvider("Kimi", "https://kimi.moonshot.cn/"),
    AiProvider("Qwen", "https://chat.qwen.ai/")
)

const val CUSTOM_AI_LABEL = "自訂"

/** 設定 → 實際要載入的網站；壞值回第一個（Gemini）。 */
fun AppSettings.resolveAiProvider(): AiProvider {
    if (aiProvider == CUSTOM_AI_LABEL && customAiUrl.isNotBlank()) {
        return AiProvider(customAiName.ifBlank { "自訂 AI" }, customAiUrl)
    }
    return AI_PROVIDERS.firstOrNull { it.label == aiProvider } ?: AI_PROVIDERS[0]
}
