package com.vic.inkflow.ui

import androidx.compose.ui.geometry.Offset
import com.vic.inkflow.data.ImageAnnotation
import com.vic.inkflow.data.StrokeWithSamples
import com.vic.inkflow.data.TextAnnotation

sealed class DrawCommand {
    data class AddStroke(val stroke: StrokeWithSamples) : DrawCommand()

    /**
     * 一筆手寫跨頁時按紙界切出的多段：**一個手勢一格 undo**。
     *
     * 為什麼要獨立一個命令：連貫畫布允許一筆橫跨多頁，落庫時按紙界切成 N 段
     * （每段有自己的 pageIndex）。若拆成 N 個 [AddStroke]，使用者就要按 N 次復原
     * 才回到提筆前——與「一個手勢一格」的規則衝突。`strokes` 依頁序排列，
     * redo 重新插入時 rowid 也就依頁序遞增。
     */
    data class AddStrokes(val strokes: List<StrokeWithSamples>) : DrawCommand()
    data class RemoveStrokes(val strokes: List<StrokeWithSamples>) : DrawCommand()
    data class MoveStrokes(
        val originals: List<StrokeWithSamples>,
        val delta: Offset,
        /** 跨頁移動後的完整快照（含新 pageIndex）。單頁移動為 null，走 delta 重放。 */
        val updated: List<StrokeWithSamples>? = null
    ) : DrawCommand()
    data class ResizeStrokes(val originals: List<StrokeWithSamples>, val updated: List<StrokeWithSamples>) : DrawCommand()
    data class AddTextAnnotation(val annotation: TextAnnotation) : DrawCommand()
    data class RemoveTextAnnotation(val annotation: TextAnnotation) : DrawCommand()
    data class MoveTextAnnotation(val original: TextAnnotation, val updated: TextAnnotation) : DrawCommand()
    data class ResizeTextAnnotation(val original: TextAnnotation, val updated: TextAnnotation) : DrawCommand()
    data class EditTextAnnotation(val original: TextAnnotation, val updated: TextAnnotation) : DrawCommand()
    /**
     * 一整條文字流一起變更（自動重排／整條拖動／刪除後收合）：**一格 undo 全撤**。
     *
     * 為什麼要合成一個命令：重排是「改一格、順手移動下面五格」，拆成六格的話
     * 使用者要按六次復原，而且中間狀態是疊字。第一格是使用者實際操作的那一格，
     * 其餘是連帶位移。
     */
    data class TextFlowEdit(
        val originals: List<TextAnnotation>,
        val updated: List<TextAnnotation>
    ) : DrawCommand()
    /** 刪掉文字流的一格並收合下面的格子：復原時「插回那格＋位置還原」是同一格。 */
    data class TextFlowDelete(
        val removed: TextAnnotation,
        val originals: List<TextAnnotation>,
        val updated: List<TextAnnotation>
    ) : DrawCommand()
    data class AddImageAnnotation(val annotation: ImageAnnotation) : DrawCommand()
    data class RemoveImageAnnotation(val annotation: ImageAnnotation) : DrawCommand()
    data class MoveImageAnnotation(val original: ImageAnnotation, val updated: ImageAnnotation) : DrawCommand()
    data class ResizeImageAnnotation(val original: ImageAnnotation, val updated: ImageAnnotation) : DrawCommand()
    data class MoveSelectionMixed(
        val strokeOriginals: List<StrokeWithSamples>,
        val strokeUpdated: List<StrokeWithSamples>,
        val imageOriginals: List<ImageAnnotation>,
        val imageUpdated: List<ImageAnnotation>,
        /** 套索移動的字（原＋新，與墨圖同批 undo/redo）。 */
        val textOriginals: List<TextAnnotation> = emptyList(),
        val textUpdated: List<TextAnnotation> = emptyList()
    ) : DrawCommand()
    data class ResizeSelectionMixed(
        val strokeOriginals: List<StrokeWithSamples>,
        val strokeUpdated: List<StrokeWithSamples>,
        val imageOriginals: List<ImageAnnotation>,
        val imageUpdated: List<ImageAnnotation>,
        /** 套索縮放的字（原＋新，與墨圖同批 undo/redo；舊命令預設空，向後相容）。 */
        val textOriginals: List<TextAnnotation> = emptyList(),
        val textUpdated: List<TextAnnotation> = emptyList()
    ) : DrawCommand()
    data class AddSelectionCopies(
        val strokes: List<StrokeWithSamples>,
        val images: List<ImageAnnotation>,
        /** 套索複製的字（與墨圖同批，undo 整組撤）。 */
        val texts: List<TextAnnotation> = emptyList()
    ) : DrawCommand()
    data class RemoveSelectionMixed(
        val strokes: List<StrokeWithSamples>,
        val images: List<ImageAnnotation>,
        /** 套索刪除的字（與墨圖同批，undo 整組回）。 */
        val texts: List<TextAnnotation> = emptyList()
    ) : DrawCommand()
    /** 單次擦除手勢的全部戰果（手勢級合併：一筆擦的一鍵全回）。texts 目前只有墨的字註解；圖片註解擦不掉故無。 */
    data class EraseGesture(val strokes: List<StrokeWithSamples>, val texts: List<TextAnnotation>) : DrawCommand()
    /**
     * 提取到新頁：targetPage 為新建頁索引，image 為貼上的裁剪圖。
     * pageKept = undo 時頁上有別的內容、只刪圖留頁；redo 時不再建頁、只重貼圖。
     */
    data class ExtractToNewPage(
        val targetPage: Int,
        val image: ImageAnnotation,
        val pageKept: Boolean = false
    ) : DrawCommand()
}

