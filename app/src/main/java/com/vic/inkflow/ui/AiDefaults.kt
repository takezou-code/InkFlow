package com.vic.inkflow.ui

/**
 * 預設提供者及模型（全 App 唯一來源；要換預設只改這一塊）。
 */
object AiDefaults {
    /** 講義概覽快篩預設提供者：NVIDIA（沒填 key 或連不上時自動改試本地）。 */
    const val OVERVIEW_PROVIDER: String = "nvidia"

    /** 網頁 AI 預設啟用的提供者（工具列來源清單）。 */
    val ENABLED_WEB_PROVIDERS: List<AiProvider> = listOf(AiProvider.GEMINI, AiProvider.CHATGPT)

    // ── 本地模型（OpenAI 相容端點）────────────────────────────────────
    /**
     * 預設位址留空：平板的 localhost 是平板自己，連不到電腦。
     * 由使用者在設定頁填執行 Basalt／LM Studio／Ollama 的電腦區網 IP 或 Tailscale 位址。
     */
    const val LOCAL_BASE_URL: String = ""
    const val LOCAL_MODEL: String = "Qwen4-35B-A3B"
    const val LOCAL_EFFORT: String = "none"

    /** 舊版預設模型：讀到這些值代表使用者沒有自己選過，跟著新預設升級。 */
    val LEGACY_LOCAL_MODELS: Set<String> = setOf(
        "lfm2.5-8b-a1b",
        "qwen/qwen3.5-9b"
    )

    // ── NVIDIA 雲端 API（OpenAI 相容、Bearer nvapi- key）────────────────
    const val NVIDIA_BASE_URL: String = "https://integrate.api.nvidia.com/v1"
    const val NVIDIA_MODEL: String = "qwen/qwen4-35b-a3b"

    /** 舊版 NVIDIA 預設模型：讀到這些值代表使用者沒有自己選過，跟著新預設升級。 */
    val LEGACY_NVIDIA_MODELS: Set<String> = setOf(
        "meta/llama-3.3-70b-instruct"
    )
}
