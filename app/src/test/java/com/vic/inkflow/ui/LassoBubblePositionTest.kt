package com.vic.inkflow.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 套索氣泡定位 [bubbleTargetOffset] 純函式：
 * 1. 錨在選區上方置中；
 * 2. 紙在 item 內的原點（置中＋padding）要補進 x，少補整塊左偏；
 * 3. AI 抽屜開著（佔畫面左段）時泡泡左緣不進抽屜右緣以左（leftLimitPx），
 *    抽屜越過紙右界時退回紙右界、不拋例外；
 * 4. 選區靠紙頂、放不下時改貼下方。
 *
 * 算例統一：紙 1000x1000（model 同尺寸 sx=sy=1）、泡泡 200x80、gap=12、上界安全=邊距=12。
 */
class LassoBubblePositionTest {

    private fun rect(l: Float, t: Float, r: Float, b: Float) =
        listOf(Offset(l, t), Offset(r, t), Offset(r, b), Offset(l, b))

    private fun offset(
        polygon: List<Offset>,
        paperOriginXPx: Float = 0f,
        leftLimitPx: Float = Float.MIN_VALUE
    ) = bubbleTargetOffset(
        regionPolygon = polygon,
        itemWidthPx = 1000,
        bubbleWidthPx = 200,
        bubbleHeightPx = 80,
        aspect = 1f,
        gapPx = 12f,
        sidePaddingPx = 12f,
        topSafePx = 12f,
        modelW = 1000f,
        modelH = 1000f,
        paperOriginXPx = paperOriginXPx,
        leftLimitPx = leftLimitPx
    )

    @Test
    fun `置中貼上方`() {
        val o = offset(rect(400f, 400f, 600f, 600f))
        assertEquals(400, o.x) // cx=500 - 200/2
        assertEquals(308, o.y) // 400 - 80 - 12
    }

    @Test
    fun `紙原點補進x`() {
        val o = offset(rect(400f, 400f, 600f, 600f), paperOriginXPx = 60f)
        assertEquals(460, o.x)
    }

    @Test
    fun `抽屜右緣把泡泡推到右邊可見區`() {
        val o = offset(rect(400f, 400f, 600f, 600f), leftLimitPx = 500f)
        assertEquals(500, o.x) // 左緣 500 = 抽屜右緣（置中應在 400，被推右）
    }

    @Test
    fun `抽屜越過紙右界退回紙右界不崩`() {
        val o = offset(rect(800f, 400f, 1000f, 600f), leftLimitPx = 2000f)
        assertEquals(788, o.x) // hiX = 紙寬1000 - 邊12 - 泡泡200
    }

    @Test
    fun `靠紙頂改貼下方`() {
        val o = offset(rect(400f, 0f, 600f, 100f))
        assertEquals(112, o.y) // bottom(100) + gap(12)
    }
}
