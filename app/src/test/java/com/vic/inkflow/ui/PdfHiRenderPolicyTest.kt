package com.vic.inkflow.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「這一頁還要不要渲一張高清」的判定（[PdfViewModel.needsHiRender]）。
 *
 * 為什麼要釘住：這裡以前有兩條早退，兩條都會讓頁面**永久停在糊**，而且都不會有錯誤、
 * 不會有 log，使用者的感受就是「下面幾頁一直糊，滑回來也還是糊」：
 *
 *  1. `bitmapScale[index] == null && flow.value != null → 不動`
 *     ——換過 renderer（插頁／刪頁／搬頁）之後倍率紀錄被清掉、flow 還拿著舊圖，
 *     於是那頁再也不會被升級。
 *  2. `bitmapCache[index] != null → 跳過`（ensureHighQualityAround）
 *     ——只要快取裡有一張便宜檔就整個跳過，「落定補當前頁±2」等於沒發生。
 *
 * 現在的唯一依據是「實際渲過的倍率」，而且「不知道倍率」一律當成不夠清。
 */
class PdfHiRenderPolicyTest {

    private companion object {
        /** 平板上的真實量級：A4 便宜檔 ≈ 1.45×、可見頁 hi ≈ 2.89×。 */
        const val LO = 1.446f
        const val HI = 2.893f
    }

    @Test
    fun `cheap bitmap still displayed must be upgraded`() {
        assertTrue(PdfViewModel.needsHiRender(LO, HI, hasDisplayableBitmap = true))
    }

    @Test
    fun `unknown scale with an old bitmap must be upgraded`() {
        // 回歸測試：舊碼在這裡 return，那頁就永遠停在舊倍率。
        assertTrue(PdfViewModel.needsHiRender(null, HI, hasDisplayableBitmap = true))
    }

    @Test
    fun `hi bitmap already on screen needs nothing`() {
        assertFalse(PdfViewModel.needsHiRender(HI, HI, hasDisplayableBitmap = true))
    }

    @Test
    fun `hi bitmap that was evicted before being published must be rendered again`() {
        assertTrue(PdfViewModel.needsHiRender(HI, HI, hasDisplayableBitmap = false))
    }
}
