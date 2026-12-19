package com.vic.inkflow.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 面板貼圖退路的「晚到 chooser」收掉規則：
 * paste 退路（1500ms）剛補完圖，站方 chooser 才慢半拍出現——
 * 這是同一發 click 觸發的，不能再餵同一張圖（圖會進去兩份）。
 */
class AiWebPanelFallbackTest {

    private val key = "42_SEND_PROMPT"

    @Test
    fun `退路剛補完圖，晚到的chooser要收掉`() {
        val fallbackAt = 1_000_000L
        assertTrue(
            shouldCancelLateChooser(
                fallbackKey = key,
                fallbackAtMs = fallbackAt,
                chooserKey = key,
                nowMs = fallbackAt + 2_000
            )
        )
    }

    @Test
    fun `退路補圖前chooser先來不收`() {
        assertFalse(
            shouldCancelLateChooser(
                fallbackKey = key,
                fallbackAtMs = 1_000_000L,
                chooserKey = key,
                nowMs = 999_000L // 晚於 fallback 之前（理論上 chooser 先到就不會走退路）
            )
        )
    }

    @Test
    fun `退路沒走過不收`() {
        assertFalse(
            shouldCancelLateChooser(
                fallbackKey = null,
                fallbackAtMs = 0L,
                chooserKey = key,
                nowMs = 1_000_000L
            )
        )
    }

    @Test
    fun `換了請求（新序號）不收`() {
        assertFalse(
            shouldCancelLateChooser(
                fallbackKey = key,
                fallbackAtMs = 1_000_000L,
                chooserKey = "43_SEND_PROMPT",
                nowMs = 1_001_000L
            )
        )
    }

    @Test
    fun `晚到超過時間窗的不收（可能是使用者手動點上傳）`() {
        assertFalse(
            shouldCancelLateChooser(
                fallbackKey = key,
                fallbackAtMs = 1_000_000L,
                chooserKey = key,
                nowMs = 1_000_000L + LATE_CHOOSER_CANCEL_MS + 1
            )
        )
    }
}
