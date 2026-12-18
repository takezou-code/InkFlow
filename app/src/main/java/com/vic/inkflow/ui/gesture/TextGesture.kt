package com.vic.inkflow.ui.gesture

import androidx.compose.foundation.gestures.awaitDragOrCancellation
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.positionChange
import com.vic.inkflow.data.TextAnnotation
import com.vic.inkflow.util.DocTransform
import com.vic.inkflow.ui.EDGE_SCROLL_TICK_MS
import com.vic.inkflow.ui.EditorViewModel
import com.vic.inkflow.ui.PendingTextSettle
import com.vic.inkflow.ui.TEXT_BOX_MIN_WIDTH
import com.vic.inkflow.ui.nearestHandleIndex
import com.vic.inkflow.ui.textAnnotationContentRect
import com.vic.inkflow.ui.textAnnotationHitRect
import com.vic.inkflow.ui.wrapCrossPageY
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What [textGesture] needs from InkCanvas (M5c of the touch-layer plan).
 *
 * Compose `State`s are handed over as-is so the moved code keeps reading
 * `.value` exactly like it did in the composable; the writable members were
 * `by remember { mutableStateOf(...) }` locals and stay backed by the same
 * state through the host.
 */
internal interface TextGestureHost {
    val viewModel: EditorViewModel
    val scope: CoroutineScope
    val pinchActive: Boolean
    val handleHitRadiusPx: Float

    val canvasPixelSizeState: State<Size>
    val textAnnotationsRef: State<List<TextAnnotation>>
    val selectedTextIdRef: State<String?>
    val onEdgeAutoScrollRef: State<(Float) -> Float>
    val pageIndexRef: State<Int>
    val pageCountRef: State<Int>
    val selectedColorRef: State<Color>

    var activePathVersion: Int
    var pressedHandleCenter: Offset?
    var textBoxWidthDelta: Float
    var textFontSizeDelta: Float
    var textMoveDelta: Offset
    var pendingTextSettle: PendingTextSettle?
    var inlineTextEditId: String?
    var inlineTextValue: String
    var inlineTextColor: Color
    var inlineTextNewPos: Offset?
    var selectedTextAnnotationId: String?
}

/**
 * The TEXT tool's interaction, moved verbatim out of InkCanvas:
 * handle drags (font size / box width), moving the selection with edge
 * auto-scroll, tap-to-select and tap-to-open the inline editor.
 *
 * Every path of the old branch ended with `return@awaitEachGesture`, so the
 * caller does `textGesture(...); return@awaitEachGesture`.
 */
internal suspend fun AwaitPointerEventScope.textGesture(
    host: TextGestureHost,
    down: PointerInputChange,
    startOffset: Offset,
): Unit = with(host) {
        val cs = canvasPixelSizeState.value
        val sx = DocTransform.scaleX(cs.width, viewModel.modelWidth)
        val sy = DocTransform.scaleY(cs.height, viewModel.modelHeight)
        val annotations = textAnnotationsRef.value
        val selId = selectedTextIdRef.value
        val selAnn = if (selId != null) annotations.firstOrNull { it.id == selId } else null

        if (selAnn != null) {
            // 提交框寬：VM 會夾最小寬、流重排可能搬動這一格，甚至對相同寬度直接 no-op。
            // 預覽差值只在「DB 真的會變成這個值」時才掛著等落定；no-op 時立刻歸零，
            // 否則差值永遠等不到落定、之後每次繪製都疊兩次。
            fun commitTextBoxWidth(ann: TextAnnotation, target: Float) {
                val wanted = target.coerceAtLeast(TEXT_BOX_MIN_WIDTH)
                if (kotlin.math.abs((ann.boxWidth ?: 0f) - wanted) < 0.01f) {
                    textBoxWidthDelta = 0f
                    pendingTextSettle = null
                } else {
                    viewModel.commitTextAnnotationWidth(ann.id, wanted)
                    // 不比對位置：流重排會改 modelY（見 planFlowReflow）；框寬才是落定的證據。
                    pendingTextSettle = PendingTextSettle(
                        id = ann.id, modelX = ann.modelX, modelY = ann.modelY,
                        fontSize = ann.fontSize, boxWidth = wanted, anyPosition = true
                    )
                }
            }

            // 提交字級：VM 夾 >= 4（EditorViewModel.commitTextAnnotationResize），
            // 位置同樣不比對（流重排）。
            fun commitTextFontSize(ann: TextAnnotation, target: Float) {
                val wanted = target.coerceAtLeast(4f)
                viewModel.commitTextAnnotationResize(ann.id, ann.modelX, ann.modelY, wanted)
                pendingTextSettle = PendingTextSettle(
                    id = ann.id,
                    modelX = ann.modelX,
                    modelY = ann.modelY,
                    fontSize = wanted,
                    boxWidth = ann.boxWidth,
                    anyPosition = true
                )
            }

            val currentTextRect = textAnnotationHitRect(
                selAnn, sx, sy, boxWidthDelta = textBoxWidthDelta
            ).translate(textMoveDelta)
            // 兩顆把手：右下角＝字級、右緣中點＝框寬。用「最近優先」挑，
            // 短框時兩顆的 48dp 命中圈必然重疊（同圖片把手的理由）。
            val cornerHandle = Offset(currentTextRect.right, currentTextRect.bottom)
            val widthHandle = if (selAnn.boxWidth != null)
                Offset(currentTextRect.right, currentTextRect.center.y) else null
            val handleCandidates =
                if (widthHandle != null) listOf(cornerHandle, widthHandle) else listOf(cornerHandle)
            val handleHit = nearestHandleIndex(startOffset, handleCandidates, handleHitRadiusPx)

            // 寬度把手（框右緣中點）：拖曳改框寬 → 立即重排。只有文字框（boxWidth 有值）有。
            if (handleHit == 1 && widthHandle != null) {
                down.consume()
                pressedHandleCenter = widthHandle
                val startBoxW = selAnn.boxWidth!!
                var accW = 0f
                var drag = awaitDragOrCancellation(down.id)
                while (drag != null && drag.pressed) {
                    if (pinchActive) {
                        commitTextBoxWidth(selAnn, startBoxW + accW)
                        activePathVersion++
                        pressedHandleCenter = null
                        return
                    }
                    accW += drag.positionChange().x * viewModel.modelWidth / cs.width.coerceAtLeast(1f)
                    textBoxWidthDelta = accW
                    activePathVersion++
                    drag.consume()
                    drag = awaitDragOrCancellation(drag.id)
                }
                val newW = (startBoxW + accW).coerceAtLeast(TEXT_BOX_MIN_WIDTH)
                commitTextBoxWidth(selAnn, newW)
                activePathVersion++
                pressedHandleCenter = null
                return
            }

            // Resize handle hit（右下角＝字級）
            if (handleHit == 0) {
                down.consume()
                pressedHandleCenter = cornerHandle
                var accModelDelta = 0f
                var drag = awaitDragOrCancellation(down.id)
                while (drag != null && drag.pressed) {
                    if (pinchActive) {
                        commitTextFontSize(selAnn, selAnn.fontSize + accModelDelta)
                        activePathVersion++
                        pressedHandleCenter = null
                        return
                    }
                    // Standard resize UX: dragging toward bottom-right = bigger
                    val change = drag.positionChange()
                    val diagonal = (change.x + change.y) / 2f
                    accModelDelta += diagonal * viewModel.modelWidth / cs.width.coerceAtLeast(1f)
                    textFontSizeDelta = accModelDelta
                    activePathVersion++
                    drag.consume()
                    drag = awaitDragOrCancellation(drag.id)
                }
                commitTextFontSize(selAnn, selAnn.fontSize + accModelDelta)
                activePathVersion++
                pressedHandleCenter = null
                return
            }

            // Move: drag inside the selected text box; plain tap re-edits contents inline
            if (currentTextRect.contains(startOffset)) {
                down.consume()
                viewModel.setPageLock(true)
                var totalDelta = Offset.Zero
                // 跟手絕對式 + 邊緣自捲（全手勢共用一套）：
                // 位移一律由「當下事件」絕對算；紙被捲動時觸控座標也會跟著 shift，
                // 所以「上次事件之後自捲了多少」要補回預覽，否則手指停在邊緣時
                // 物件會被頁面捲走。補的是**實際**捲動量（貼到頭尾時列表會吃掉一部分）。
                val firstDrag = awaitDragOrCancellation(down.id)
                if (firstDrag != null) {
                    var pointer = firstDrag.position
                    var scrolled = 0f
                    var scrolledAtEvent = 0f
                    var ev: PointerInputChange? = firstDrag
                    // 幀迴圈跑在組合 scope（pointer scope 禁止自建協程）；
                    // 手勢結束時 finally 取消，不會外溢。
                    val autoScroll = scope.launch {
                        while (isActive) {
                            delay(EDGE_SCROLL_TICK_MS)
                            val applied = onEdgeAutoScrollRef.value(pointer.y)
                            if (applied != 0f) {
                                scrolled += applied
                                totalDelta = (pointer - startOffset) +
                                    Offset(0f, scrolled - scrolledAtEvent)
                                textMoveDelta = totalDelta
                                activePathVersion++
                            }
                        }
                    }
                    try {
                        while (ev != null && ev.pressed) {
                            pointer = ev.position
                            scrolledAtEvent = scrolled
                            totalDelta = pointer - startOffset
                            textMoveDelta = totalDelta
                            if (pinchActive) {
                                viewModel.commitTextAnnotationMove(selAnn.id, totalDelta.x, totalDelta.y)
                                textMoveDelta = Offset.Zero
                                activePathVersion++
                                viewModel.setPageLock(false)
                                return
                            }
                            activePathVersion++
                            ev.consume()
                            ev = awaitDragOrCancellation(ev.id)
                        }
                    } finally {
                        autoScroll.cancel()
                    }
                }
                if (totalDelta == Offset.Zero) {
                    inlineTextEditId = selAnn.id
                    inlineTextValue  = selAnn.text
                    inlineTextColor  = Color(selAnn.colorArgb)
                    viewModel.setPageLock(false)
                } else {
                    // 跨頁：總位移把文字推出本頁 → 整顆換頁；否則舊提交。
                    // **文字流成員不換頁**：換頁等於離開那條流的排序鏈（重排只能在
                    // 同一頁內量），所以流的成員一律留在本頁、由 VM 夾在紙面內。
                    val isFlowMember = selAnn.flowId != null
                    val cs = canvasPixelSizeState.value
                    val scaleX = DocTransform.invScaleX(cs.width, viewModel.modelWidth)
                    val scaleY = DocTransform.invScaleY(cs.height, viewModel.modelHeight)
                    val newModelX = selAnn.modelX + totalDelta.x * scaleX
                    val newModelY = selAnn.modelY + totalDelta.y * scaleY
                    val wrapped = if (isFlowMember) null else wrapCrossPageY(
                        newModelY, viewModel.modelHeight,
                        pageIndexRef.value, pageCountRef.value
                    )
                    if (wrapped != null) {
                        viewModel.commitTextAnnotationMoveToPage(
                            selAnn.id, wrapped.first, newModelX, wrapped.second
                        )
                        viewModel.setPageLock(false)
                        // M1 全活頁：不激活不跳轉；脫選（M2 改框跟內容走）
                        selectedTextAnnotationId = null
                        textMoveDelta = Offset.Zero
                        activePathVersion++
                        return
                    }
                    viewModel.commitTextAnnotationMove(selAnn.id, totalDelta.x, totalDelta.y)
                    viewModel.setPageLock(false)
                    // 不歸零 textMoveDelta：等熱流回報新位置才清（見 PendingTextSettle），
                    // 否則 DB 回報前的幾幀會用舊位置＋0 繪製 → 文字閃一下。
                    pendingTextSettle = PendingTextSettle(
                        id = selAnn.id,
                        modelX = selAnn.modelX + totalDelta.x * scaleX,
                        modelY = selAnn.modelY + totalDelta.y * scaleY,
                        fontSize = selAnn.fontSize,
                        boxWidth = selAnn.boxWidth,
                        // 整條流搬動會被夾在紙面內 → 預測座標不一定成立，只認 id。
                        anyPosition = isFlowMember
                    )
                    activePathVersion++
                    return
                }
                textMoveDelta = Offset.Zero
                activePathVersion++
                return
            }
        }

        // Tap on any annotation to select it（用「內容」框，見 textAnnotationContentRect）
        val hitAnn = annotations.firstOrNull { ann ->
            textAnnotationContentRect(ann, sx, sy).contains(startOffset)
        }
        if (hitAnn != null) {
            selectedTextAnnotationId = hitAnn.id
            textMoveDelta = Offset.Zero
            textFontSizeDelta = 0f
            textBoxWidthDelta = 0f
            down.consume()
            activePathVersion++
            return
        }

        // Tap on empty space: deselect and open the inline editor at the tap point
        selectedTextAnnotationId = null
        textMoveDelta = Offset.Zero
        inlineTextEditId = null
        inlineTextNewPos = startOffset
        inlineTextValue  = ""
        inlineTextColor  = selectedColorRef.value
        down.consume()
        return
}
