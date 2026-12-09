package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 釘住 Android 設定 → webui URL 的換算。
 *
 * 這裡錯一個字，平板上的筆寬／調色盤／觸控筆模式就整套失效，而且畫面不會報錯，
 * 只會「怎麼跟我設定的不一樣」——所以純函式單測比手動驗收可靠。
 */
class FlowEditorParamsTest {

    private fun settings(
        penWidth: Float = 4f,
        palette: List<String> = emptyList(),
        accent: String? = null,
        fastEraser: Boolean = false,
        autoSwitchBack: Boolean = false,
        pressureTaper: Int = 0,
        fingerX: Float = 0f,
        fingerY: Float = 0f,
        velocity: Int = 33,
        stylusOnly: Boolean = false
    ) = FlowEditorWebSettings(
        penWidthCssPx = FlowEditorParams.penWidthCssPx(penWidth),
        paletteHex = palette,
        accentHex = accent,
        fastEraser = fastEraser,
        autoSwitchBack = autoSwitchBack,
        pressureTaper = pressureTaper,
        fingerOffsetX = fingerX,
        fingerOffsetY = fingerY,
        velocityWidth = velocity,
        stylusOnly = stylusOnly
    )

    @Test
    fun `筆寬模型單位換成CSS並封頂`() {
        assertEquals(3f, FlowEditorParams.penWidthCssPx(4f), 0.001f)
        assertEquals(1f, FlowEditorParams.penWidthCssPx(0.5f), 0.001f)
        assertEquals(8f, FlowEditorParams.penWidthCssPx(20f), 0.001f)
    }

    @Test
    fun `ARGB轉hex只留RGB`() {
        assertEquals("#000000", FlowEditorParams.argbToHex(0xFF000000.toInt()))
        assertEquals("#FFC700", FlowEditorParams.argbToHex(0xFFFFC700.toInt()))
        assertEquals("#F44336", FlowEditorParams.argbToHex(0xFFF44336.toInt()))
    }

    @Test
    fun `調色盤CSV容忍壞值並去重`() {
        val csv = "-16777216,-1,not-a-number, -16777216 , -65536"
        assertEquals(listOf("#000000", "#FFFFFF", "#FF0000"), FlowEditorParams.paletteHex(csv))
    }

    @Test
    fun `提筆變細0點5到2對應0到100`() {
        assertEquals(0, FlowEditorParams.velocityWidth(0.5f))
        assertEquals(33, FlowEditorParams.velocityWidth(1f))
        assertEquals(100, FlowEditorParams.velocityWidth(2f))
        assertEquals(100, FlowEditorParams.velocityWidth(3f))
    }

    @Test
    fun `URL一定帶手寫模式與觸控筆模式`() {
        val url = FlowEditorParams.buildUrl(
            "file:///android_asset/webui/index.html",
            docId = "abc-123",
            isDark = true,
            settings = settings(palette = listOf("#1F2328", "#FF0000"), accent = "#4F46E5", stylusOnly = true)
        )
        assertTrue(url.startsWith("file:///android_asset/webui/index.html?"))
        assertTrue(url.contains("docId=abc-123"))
        assertTrue(url.contains("theme=dark"))
        assertTrue(url.contains("mode=write"))
        assertTrue(url.contains("chrome=native"))
        assertTrue(url.contains("penWidth=3.00"))
        assertTrue(url.contains("input=stylus"))
        assertTrue(url.contains("palette=%231F2328%2C%23FF0000"))
        assertTrue(url.contains("accent=%234F46E5"))
    }

    @Test
    fun `沒有調色盤與重點色時不帶空參數`() {
        val url = FlowEditorParams.buildUrl(
            "file:///android_asset/webui/index.html",
            docId = "abc-123",
            isDark = false,
            settings = settings(stylusOnly = false)
        )
        assertFalse(url.contains("palette="))
        assertFalse(url.contains("accent="))
        assertTrue(url.contains("theme=light"))
        assertTrue(url.contains("input=free"))
    }

    @Test
    fun `手指校正與開關真的進URL`() {
        val url = FlowEditorParams.buildUrl(
            "file:///android_asset/webui/index.html",
            docId = "d",
            isDark = false,
            settings = settings(fastEraser = true, autoSwitchBack = true, fingerX = -2.5f, fingerY = 1.25f)
        )
        assertTrue(url.contains("fastEraser=true"))
        assertTrue(url.contains("autoSwitchBack=true"))
        assertTrue(url.contains("fingerOffsetX=-2.50"))
        assertTrue(url.contains("fingerOffsetY=1.25"))
    }
}
