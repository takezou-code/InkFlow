package com.vic.inkflow.ui

import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Android 設定 → webui Flow 編輯器 URL 參數的**唯一**轉換點。
 *
 * 為什麼要抽出來：Windows 殼（`FlowEditorPane`）與 Android 吃同一份 webui bundle，
 * 參數名一個字都不能歪；而 Android 的設定單位（模型 pt、ARGB 有號整數、0.5..2.0 靈敏度）
 * 跟 webui（CSS px、`#RRGGBB`、0..100）不同。這裡做換算，順便讓 JVM 單測釘住。
 *
 * 純 Kotlin，不碰 Android framework（可在 `src/test` 直接跑）。
 */
data class FlowEditorWebSettings(
    val penWidthCssPx: Float,
    val paletteHex: List<String>,
    val accentHex: String?,
    val fastEraser: Boolean,
    val autoSwitchBack: Boolean,
    val pressureTaper: Int,
    val fingerOffsetX: Float,
    val fingerOffsetY: Float,
    val velocityWidth: Int,
    val stylusOnly: Boolean,
    /** `InkTokens.cssTokensParam()`：殼層主題 → CSS 變數；null 時網頁維持自己的預設。 */
    val tokens: String? = null
)

object FlowEditorParams {

    /** webui `inkLayer.ts` 的 PEN_WIDTH 只接受 1..8，超出會退回 2.5。 */
    const val WEB_PEN_WIDTH_MIN = 1f
    const val WEB_PEN_WIDTH_MAX = 8f

    /**
     * Android 筆寬是「模型 pt」（設定頁 1..20，預設 4）；webui 是 CSS px（預設 2.5）。
     * 0.75 讓預設 4pt → 3px，跟 Windows 的 2.5 同一個視覺量級；20pt 封頂 8px。
     */
    private const val MODEL_TO_CSS = 0.75f

    fun penWidthCssPx(modelWidth: Float): Float =
        (modelWidth * MODEL_TO_CSS).coerceIn(WEB_PEN_WIDTH_MIN, WEB_PEN_WIDTH_MAX)

    /** ARGB Int（含 alpha）→ `#RRGGBB`。webui 只認 6 位 hex。 */
    fun argbToHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

    /**
     * `default_recent_colors` 是逗號分隔的 ARGB 有號整數（例如 `-16777216`）。
     * 壞值略過；重複去重；最多 6 色（工具列放得下）。
     */
    fun paletteHex(csv: String?): List<String> =
        csv.orEmpty()
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .map(::argbToHex)
            .distinct()
            .take(6)

    /**
     * Android「提筆變細強度」0.5..2.0（預設 1.0）→ webui `velocityWidth` 0..100。
     * 1.0 → 33（輕微跟速度變細）；2.0 → 100（最細）；0.5 → 0（關閉）。
     */
    fun velocityWidth(sensitivity: Float): Int =
        (((sensitivity - 0.5f) / 1.5f) * 100f).roundToInt().coerceIn(0, 100)

    /**
     * 建 webui URL。與 `flowShell/FlowEditorPane.kt` 的參數名逐字一致。
     * 值一律 URL-encode（`#` 會變 `%23`，否則被當 fragment 吃掉）。
     */
    fun buildUrl(
        baseUrl: String,
        docId: String,
        isDark: Boolean,
        settings: FlowEditorWebSettings
    ): String {
        val params = buildList {
            add("docId" to docId)
            add("theme" to if (isDark) "dark" else "light")
            add("mode" to "write")
            // Android 的頂欄／工具列改由原生 Compose 畫；webui 只負責內容與筆跡。
            // Windows（flowShell）不帶這個參數，維持原本的浮動工具列。
            add("chrome" to "native")
            add("penWidth" to format(settings.penWidthCssPx))
            if (settings.paletteHex.isNotEmpty()) {
                add("palette" to settings.paletteHex.joinToString(","))
            }
            settings.accentHex?.let { add("accent" to it) }
            add("fastEraser" to settings.fastEraser.toString())
            add("autoSwitchBack" to settings.autoSwitchBack.toString())
            add("pressureTaper" to settings.pressureTaper.toString())
            add("fingerOffsetX" to format(settings.fingerOffsetX))
            add("fingerOffsetY" to format(settings.fingerOffsetY))
            add("velocityWidth" to settings.velocityWidth.toString())
            add("input" to if (settings.stylusOnly) "stylus" else "free")
            settings.tokens?.takeIf { it.isNotBlank() }?.let { add("tokens" to it) }
        }
        val query = params.joinToString("&") { (key, value) -> "$key=${encode(value)}" }
        return if (baseUrl.contains('?')) "$baseUrl&$query" else "$baseUrl?$query"
    }

    private fun format(value: Float): String = String.format(Locale.US, "%.2f", value)

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
