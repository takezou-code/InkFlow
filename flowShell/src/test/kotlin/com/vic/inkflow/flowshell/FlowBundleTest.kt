package com.vic.inkflow.flowshell

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 防止 processResources 的 into 寫錯層級：FlowEditorPane 是用這個路徑找 bundle 的。 */
class FlowBundleTest {

    @Test
    fun `PDFJS 的 cmaps 與 standard_fonts 在 classpath`() {
        val cmap = Thread.currentThread().contextClassLoader.getResourceAsStream("webui/cmaps/78-H.bcmap")
        assertNotNull(cmap, "cmaps 沒進 bundle → CJK 文字層會亂碼")
        cmap.close()
        val font = Thread.currentThread().contextClassLoader.getResourceAsStream("webui/standard_fonts/FoxitFixed.pfb")
        assertNotNull(font, "standard_fonts 沒進 bundle")
        font.close()
    }

    @Test
    fun `webui bundle 在 classpath 的 webui-index-html`() {
        val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("webui/index.html")
        assertNotNull(stream, "webui bundle 不在 classpath（processResources 的 into 設錯了？）")
        stream.use { bytes ->
            val head = ByteArray(15)
            val n = bytes.read(head)
            assertTrue(n >= 15)
            assertTrue(String(head, Charsets.UTF_8).startsWith("<!doctype html>"))
        }
    }
}
