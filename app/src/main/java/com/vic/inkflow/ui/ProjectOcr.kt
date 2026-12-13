package com.vic.inkflow.ui

import kotlin.math.roundToInt

/**
 * OCR 的純邏輯（無 Android 依賴，JVM 單測直接覆蓋）。
 *
 * 為什麼要獨立：Android 的 ML Kit／PdfRenderer 在 JVM 測試裡是空殼，
 * 真正需要驗的「哪些頁要 OCR、OCR 結果怎麼併回、圖片要縮到多大」
 * 全是純計算，抽出來才記得住、才不會被平台 stub 騙過。
 */
object ProjectOcr {

    /**
     * 文字層不足、需要 OCR 的頁碼（1-based，維持原順序）。
     * 空白頁也會入選——OCR 認不出來時會回空字串，呼叫端再保留原狀。
     */
    fun pagesNeedingOcr(pages: List<PageText>, minChars: Int): List<Int> =
        pages.filter { it.text.trim().length < minChars }.map { it.page }

    /**
     * 把 OCR 結果併回頁面：只換「有辨識到非空白文字」的頁，其餘保留原本的文字層。
     * 回傳新 list，不改輸入；OCR 中途取消時也能安全丟棄。
     */
    fun mergeRecognized(pages: List<PageText>, recognized: Map<Int, String>): List<PageText> =
        pages.map { page ->
            val ocr = recognized[page.page]?.trim().orEmpty()
            if (ocr.isEmpty()) page else PageText(page.page, ocr)
        }

    /**
     * 圖片解碼目標尺寸：只縮不放（小圖放大對 OCR 沒幫助，只是多佔記憶體）。
     * 邊長 <= 0 的壞資料回 1×1，讓呼叫端自己判斷解碼失敗。
     */
    fun fitWithin(width: Int, height: Int, longEdge: Int): Pair<Int, Int> {
        require(longEdge > 0) { "longEdge 必須大於 0" }
        if (width <= 0 || height <= 0) return 1 to 1
        val longest = maxOf(width, height)
        if (longest <= longEdge) return width to height
        val scale = longEdge.toDouble() / longest
        return maxOf(1, (width * scale).roundToInt()) to
            maxOf(1, (height * scale).roundToInt())
    }

    /**
     * PDF 頁面的渲染尺寸：PDF 頁寬高是「點」（72dpi），直接照點數畫出來字太小，
     * OCR 會整頁認不出來。所以這裡是「放到長邊上限」，與 [fitWithin] 相反。
     */
    fun renderSize(pageWidth: Int, pageHeight: Int, longEdge: Int): Pair<Int, Int> {
        require(longEdge > 0) { "longEdge 必須大於 0" }
        if (pageWidth <= 0 || pageHeight <= 0) return 1 to 1
        val longest = maxOf(pageWidth, pageHeight)
        val scale = longEdge.toDouble() / longest
        return maxOf(1, (pageWidth * scale).roundToInt()) to
            maxOf(1, (pageHeight * scale).roundToInt())
    }

    /**
     * BitmapFactory 的 inSampleSize：取 2 的次方，讓解碼後的長寬仍 >= 目標。
     * 先解小圖再交給 ML Kit，避免 4000×3000 的照片一次吃掉幾十 MB。
     */
    fun sampleSizeFor(width: Int, height: Int, targetWidth: Int, targetHeight: Int): Int {
        if (width <= 0 || height <= 0) return 1
        if (targetWidth <= 0 || targetHeight <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) {
            sample *= 2
        }
        return sample
    }
}
