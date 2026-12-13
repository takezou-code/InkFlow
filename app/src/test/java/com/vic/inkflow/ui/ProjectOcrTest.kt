package com.vic.inkflow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OCR 的純邏輯：哪些頁要 OCR、結果怎麼併回、圖片縮到多大。 */
class ProjectOcrTest {

    @Test
    fun `pagesNeedingOcr 只挑字數不足的頁並保留頁碼`() {
        val pages = listOf(
            PageText(1, "x".repeat(50)),
            PageText(2, "  "),
            PageText(3, "y".repeat(49)),
            PageText(4, "z".repeat(200))
        )
        assertEquals(listOf(2, 3), ProjectOcr.pagesNeedingOcr(pages, 50))
    }

    @Test
    fun `pagesNeedingOcr 空清單回空`() {
        assertTrue(ProjectOcr.pagesNeedingOcr(emptyList(), 50).isEmpty())
    }

    @Test
    fun `mergeRecognized 只換有辨識到文字的頁`() {
        val pages = listOf(PageText(1, "文字層"), PageText(2, ""), PageText(3, ""))
        val merged = ProjectOcr.mergeRecognized(pages, mapOf(2 to " 辨識結果 ", 3 to "   "))
        assertEquals("文字層", merged[0].text)
        assertEquals("辨識結果", merged[1].text)
        assertEquals("", merged[2].text) // 空白 OCR 不覆蓋原本（可能是空頁）
    }

    @Test
    fun `mergeRecognized 不改動輸入且保留頁碼`() {
        val pages = listOf(PageText(7, "舊"))
        val merged = ProjectOcr.mergeRecognized(pages, mapOf(7 to "新"))
        assertEquals("舊", pages[0].text)
        assertEquals(7, merged[0].page)
        assertEquals("新", merged[0].text)
    }

    @Test
    fun `mergeRecognized 未辨識的頁原樣保留`() {
        val pages = listOf(PageText(1, "a"), PageText(2, "b"))
        assertEquals(pages, ProjectOcr.mergeRecognized(pages, emptyMap()))
    }

    @Test
    fun `fitWithin 等比縮到長邊上限`() {
        assertEquals(2_000 to 1_000, ProjectOcr.fitWithin(4_000, 2_000, 2_000))
        assertEquals(1_000 to 2_000, ProjectOcr.fitWithin(2_000, 4_000, 2_000))
    }

    @Test
    fun `fitWithin 小圖不放大`() {
        assertEquals(800 to 600, ProjectOcr.fitWithin(800, 600, 2_000))
    }

    @Test
    fun `fitWithin 極端比例至少 1 像素`() {
        val (w, h) = ProjectOcr.fitWithin(10_000, 1, 2_000)
        assertEquals(2_000, w)
        assertEquals(1, h)
    }

    @Test
    fun `fitWithin 壞尺寸回 1x1`() {
        assertEquals(1 to 1, ProjectOcr.fitWithin(0, 100, 2_000))
        assertEquals(1 to 1, ProjectOcr.fitWithin(-5, -5, 2_000))
    }

    @Test
    fun `renderSize 把 A4 點尺寸放大到長邊上限`() {
        // A4 = 595×842pt（72dpi）；照點數畫出來 OCR 認不到小字。
        val (w, h) = ProjectOcr.renderSize(595, 842, 2_000)
        assertEquals(2_000, h)
        assertEquals(1_413, w)
    }

    @Test
    fun `renderSize 已經很大的頁面縮回上限`() {
        assertEquals(2_000 to 1_000, ProjectOcr.renderSize(4_000, 2_000, 2_000))
    }

    @Test
    fun `renderSize 壞尺寸回 1x1`() {
        assertEquals(1 to 1, ProjectOcr.renderSize(0, 0, 2_000))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `fitWithin 長邊上限必須為正`() {
        ProjectOcr.fitWithin(100, 100, 0)
    }

    @Test
    fun `sampleSizeFor 取 2 的次方且解碼後仍不小於目標`() {
        assertEquals(2, ProjectOcr.sampleSizeFor(4_000, 3_000, 2_000, 1_500))
        assertEquals(4, ProjectOcr.sampleSizeFor(8_000, 6_000, 2_000, 1_500))
        assertEquals(1, ProjectOcr.sampleSizeFor(1_000, 800, 2_000, 1_500))
    }

    @Test
    fun `sampleSizeFor 壞資料回 1`() {
        assertEquals(1, ProjectOcr.sampleSizeFor(0, 100, 2_000, 2_000))
        assertEquals(1, ProjectOcr.sampleSizeFor(100, 100, 0, 0))
    }
}
