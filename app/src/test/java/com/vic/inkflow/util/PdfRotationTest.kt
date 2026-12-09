package com.vic.inkflow.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 頁面旋轉角正規化（`PdfManager.rotatePages` 的純邏輯）。
 *
 * 為什麼要單獨釘住：PDF 的 `/Rotate` 只接受 0/90/180/270，而 UI 送進來的是
 * 「相對角度」（向左 −90、向右 +90）。Kotlin 的 `%` 對負數回負值，
 * 少一次 `+360` 就會寫出 −90 這種不合法角度，某些閱讀器會直接忽略，
 * 使用者看到的就是「按了旋轉但沒反應」。
 */
class PdfRotationTest {

    @Test
    fun rightRotationAccumulates() {
        assertEquals(90, normalizeRotation(0, 90))
        assertEquals(180, normalizeRotation(90, 90))
        assertEquals(270, normalizeRotation(180, 90))
    }

    @Test
    fun fullTurnWrapsToZero() {
        assertEquals(0, normalizeRotation(270, 90))
        assertEquals(90, normalizeRotation(0, 450))
        assertEquals(180, normalizeRotation(0, 900))
    }

    @Test
    fun leftRotationStaysPositive() {
        assertEquals(270, normalizeRotation(0, -90))
        assertEquals(180, normalizeRotation(270, -90))
        assertEquals(0, normalizeRotation(0, -360))
    }

    @Test
    fun existingRotationIsPreserved() {
        // 檔案本來就轉過（例如掃描件 /Rotate=90），再轉一次要疊加而不是覆蓋。
        assertEquals(180, normalizeRotation(90, 90))
        assertEquals(90, normalizeRotation(180, -90))
        assertEquals(270, normalizeRotation(90, 180))
    }
}
