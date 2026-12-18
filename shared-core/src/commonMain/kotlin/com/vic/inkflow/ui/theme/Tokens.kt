package com.vic.inkflow.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt

/**
 * 設計 token 的唯一來源：原生 Compose 與 webui 都從這裡取值。
 *
 * 顏色不是另一套固定常數，而是由當下的 Material3 [ColorScheme] 推導，
 * 所以使用者換 accent／深淺色時，網頁與原生會同步，不可能漂移。
 *
 * 傳遞方式：殼層把 [cssTokensParam] 放進 webview URL 的 `tokens=` 參數，
 * 網頁的 themeOverride 直接套成 CSS custom properties（inline style 優先於
 * stylesheet 的 :root／[data-theme]，所以不必改任何 CSS 檔）。
 */
object InkTokens {

    object Space {
        const val XS = 4
        const val S = 8
        const val M = 12
        const val L = 16
        const val XL = 24
        const val XXL = 32
    }

    object Radius {
        const val S = 6
        const val M = 10
        const val L = 14
        const val PILL = 999
    }

    /** webui 既有的 CSS 變數名 → 值（只覆蓋顏色；間距由元件規格逐步導入）。 */
    fun cssTokens(scheme: ColorScheme): Map<String, String> = linkedMapOf(
        // 頁面底色刻意用 surface 而不是 background：Material3 的 background
        // （#0B0F1E 海軍藍）與 surface 系列（鋅灰）不同色系，殼層的原生側欄／分頁列
        // 又是 surface；直接對映會讓「網頁內容 vs 外框」看起來兩套主題。
        "--bg" to scheme.surface.toCssHex(),
        "--fg" to scheme.onSurface.toCssHex(),
        "--pane-bg" to scheme.surface.toCssHex(),
        "--divider" to scheme.outlineVariant.toCssHex(),
        "--status-bg" to scheme.surfaceVariant.toCssHex(),
        "--status-fg" to scheme.onSurfaceVariant.toCssHex(),
        "--error" to scheme.error.toCssHex(),
        "--accent" to scheme.primary.toCssHex(),
        "--editor-selection" to scheme.primary.copy(alpha = 0.24f).toCssHex(),
        "--katex-block-bg" to scheme.surfaceVariant.toCssHex(),
        // 書庫頁自己的變數名（舊 CSS 用這一套）；一起覆蓋才不會只換一半。
        "--panel" to scheme.surfaceContainerHigh.toCssHex(),
        "--panel2" to scheme.surfaceContainerHighest.toCssHex(),
        "--muted" to scheme.onSurfaceVariant.toCssHex(),
        "--danger" to scheme.error.toCssHex()
    )

    /** `--x=#rrggbb;--y=#rrggbb…`，由殼層 URL-encode 後放進 `tokens=`。 */
    fun cssTokensParam(scheme: ColorScheme): String =
        cssTokens(scheme).entries.joinToString(";") { "${it.key}=${it.value}" }
}

/** `#RRGGBB` 或 `#AARRGGBB` → Color；格式不對回 null（設定檔可能被手改）。 */
fun String.toInkColorOrNull(): Color? {
    val h = trim().removePrefix("#")
    if (h.length != 6 && h.length != 8) return null
    val v = h.toLongOrNull(16) ?: return null
    return if (h.length == 6) Color(0xFF000000L or v) else Color(v)
}

private fun Int.hex2(): String = toString(16).padStart(2, '0')

/** Compose Color → CSS hex；有透明度時用 `#rrggbbaa`。 */
fun Color.toCssHex(): String {
    val r = (red * 255).roundToInt().coerceIn(0, 255).hex2()
    val g = (green * 255).roundToInt().coerceIn(0, 255).hex2()
    val b = (blue * 255).roundToInt().coerceIn(0, 255).hex2()
    return if (alpha >= 1f) "#$r$g$b" else "#$r$g$b" + (alpha * 255).roundToInt().coerceIn(0, 255).hex2()
}
