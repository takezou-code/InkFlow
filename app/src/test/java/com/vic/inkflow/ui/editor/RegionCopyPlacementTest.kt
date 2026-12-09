package com.vic.inkflow.ui.editor

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 套索「複製」截圖成圖片的原地落點。
 *
 * 釘住的是兩件事：
 * 1. 沒有透明邊裁切時，圖片正好蓋住原圈選包絡（看起來就是原地多一張）；
 * 2. 有裁切時要把裁切量扣回去，否則圖會往右下錯位（裁掉的透明邊推走了原點）。
 */
class RegionCopyPlacementTest {

    private val rect = listOf(
        Offset(100f, 200f),
        Offset(300f, 200f),
        Offset(300f, 400f),
        Offset(100f, 400f)
    )

    @Test
    fun `沒有裁切時落在原包絡`() {
        val p = regionCopyPlacement(
            polygon = rect,
            trimXpx = 0f,
            trimYpx = 0f,
            trimmedPixelW = 200,
            trimmedPixelH = 200,
            renderScale = 1f,
            modelW = 595f,
            modelH = 842f
        )
        requireNotNull(p)
        assertEquals(100f, p.modelX, 0.001f)
        assertEquals(200f, p.modelY, 0.001f)
        assertEquals(200f, p.modelWidth, 0.001f)
        assertEquals(200f, p.modelHeight, 0.001f)
    }

    @Test
    fun `裁切量要按渲染比例扣回原點`() {
        val p = regionCopyPlacement(
            polygon = rect,
            trimXpx = 20f,
            trimYpx = 40f,
            trimmedPixelW = 400,
            trimmedPixelH = 300,
            renderScale = 2f,
            modelW = 595f,
            modelH = 842f
        )
        requireNotNull(p)
        // 20px / 2 = 10 model；40px / 2 = 20 model
        assertEquals(110f, p.modelX, 0.001f)
        assertEquals(220f, p.modelY, 0.001f)
        assertEquals(200f, p.modelWidth, 0.001f)
        assertEquals(150f, p.modelHeight, 0.001f)
    }

    @Test
    fun `退化多邊形回null`() {
        assertNull(
            regionCopyPlacement(
                polygon = listOf(Offset(10f, 10f), Offset(10f, 10f)),
                trimXpx = 0f,
                trimYpx = 0f,
                trimmedPixelW = 1,
                trimmedPixelH = 1,
                renderScale = 1f,
                modelW = 595f,
                modelH = 842f
            )
        )
    }

    @Test
    fun `比例或紙張尺寸不合法回null`() {
        assertNull(
            regionCopyPlacement(
                polygon = rect,
                trimXpx = 0f,
                trimYpx = 0f,
                trimmedPixelW = 10,
                trimmedPixelH = 10,
                renderScale = 0f,
                modelW = 595f,
                modelH = 842f
            )
        )
        assertNull(
            regionCopyPlacement(
                polygon = rect,
                trimXpx = 0f,
                trimYpx = 0f,
                trimmedPixelW = 10,
                trimmedPixelH = 10,
                renderScale = 1f,
                modelW = 0f,
                modelH = 842f
            )
        )
    }
}
