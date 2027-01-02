package com.vic.inkflow.ui.gesture

import androidx.compose.foundation.gestures.awaitDragOrCancellation
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import com.vic.inkflow.data.ImageAnnotation
import com.vic.inkflow.ui.EDGE_SCROLL_TICK_MS
import com.vic.inkflow.ui.EditorViewModel
import com.vic.inkflow.ui.PendingImageSettle
import com.vic.inkflow.ui.imageAnnotationRect
import com.vic.inkflow.ui.nearestHandleIndex
import com.vic.inkflow.ui.rotatePoint
import com.vic.inkflow.ui.rotatedRectContains
import com.vic.inkflow.ui.scaleRectAbout
import com.vic.inkflow.ui.wrapCrossPageY
import com.vic.inkflow.util.DocTransform
import com.vic.inkflow.util.StrokeTransformUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2

/**
 * What [imageGesture] needs from InkCanvas (M5d of the touch-layer plan).
 *
 * Same shape as [TextGestureHost]: Compose [State]s are handed over as-is and
 * the writable members stay backed by InkCanvas's `remember` state.
 */
internal interface ImageGestureHost {
    val viewModel: EditorViewModel
    val scope: CoroutineScope
    val pinchActive: Boolean
    val rotHandleGapPx: Float
    val handleHitRadiusPx: Float

    val canvasPixelSizeState: State<Size>
    val imageAnnotationsRef: State<List<ImageAnnotation>>
    val selectedImageIdRef: State<String?>
    val onEdgeAutoScrollRef: State<(Float) -> Float>
    val pageIndexRef: State<Int>
    val pageCountRef: State<Int>

    var activePathVersion: Int
    var pressedHandleCenter: Offset?
    var imageMovePreview: Offset
    var imageResizeScale: Float
    var imageResizeAnchor: Offset?
    var imageRotatePreview: Float
    var pendingImageSettle: PendingImageSettle?
    var selectedImageAnnotationId: String?
}

private fun ImageGestureHost.handleHit(
    point: Offset,
    centers: List<Offset>,
    rotIndex: Int = -1,
): Int = nearestHandleIndex(point, centers, handleHitRadiusPx, preferLastTies = rotIndex < 0)

/**
 * The IMAGE tool's interaction, moved verbatim out of InkCanvas: rotate /
 * resize / move the selected image, edge auto-scroll, tap-to-select and
 * pass-through on blank canvas.
 *
 * Every path of the old branch ended with `return@awaitEachGesture`, so the
 * caller does `imageGesture(...); return@awaitEachGesture`.
 */
internal suspend fun AwaitPointerEventScope.imageGesture(
    host: ImageGestureHost,
    down: PointerInputChange,
    startOffset: Offset,
): Unit = with(host) {
        val cs = canvasPixelSizeState.value
        val sx = DocTransform.scaleX(cs.width, viewModel.modelWidth)
        val sy = DocTransform.scaleY(cs.height, viewModel.modelHeight)
        val annotations = imageAnnotationsRef.value
        val selId = selectedImageIdRef.value
        val selAnn = if (selId != null) annotations.firstOrNull { it.id == selId } else null

        if (selAnn != null) {
            // Local (unrotated) rect in canvas space: committed + in-flight move/resize.
            // Rotation pivot is the committed(+move) center, fixed for the whole gesture.
            val baseRect = imageAnnotationRect(selAnn, sx, sy).translate(imageMovePreview)
            val pivot = baseRect.center
            val localRect = if (imageResizeAnchor != null && abs(imageResizeScale - 1f) > 0.0001f)
                scaleRectAbout(baseRect, imageResizeAnchor!!, imageResizeScale)
            else baseRect
            val theta = selAnn.rotation + imageRotatePreview
            val localCorners = listOf(
                localRect.topLeft, localRect.topRight,
                localRect.bottomLeft, localRect.bottomRight
            )
            val screenCorners = localCorners.map { rotatePoint(it, pivot, theta) }
            // Rotation handle floats above the (rotated) top edge
            val rotHandleLocal = Offset(localRect.center.x, localRect.top - rotHandleGapPx)
            val rotHandle = rotatePoint(rotHandleLocal, pivot, theta)

            // 命中：四角 + 旋轉把手一起比距離，取最近的（rotIndex=4）。
            // 舊碼是「旋轉固定優先 → 四角 indexOfFirst」，48dp 命中框在
            // 小圖上重疊時會穩定抓錯——改成最近優先後才敢放大命中區。
            val allHandles = screenCorners + rotHandle
            val ROT_IDX = 4
            val hitIdx = handleHit(startOffset, allHandles, rotIndex = ROT_IDX)

            // — Rotate: nearest handle is the rotation handle —
            if (hitIdx == ROT_IDX) {
                down.consume()
                pressedHandleCenter = rotHandleLocal
                val grabAngle = atan2(startOffset.y - pivot.y, startOffset.x - pivot.x) *
                    (180f / Math.PI.toFloat())
                imageRotatePreview = 0f
                fun commitRotated() {
                    // 算出這次 commit 會讓 DB 變成什麼，等熱流回報對上了才清預覽
                    // （否則放手瞬間圖片會閃回原位再跳回來，見 PendingImageSettle）。
                    val targetRot = ((selAnn.rotation + imageRotatePreview) % 360f + 360f) % 360f
                    // 沒轉就別提交：commitImageAnnotationRotation 對相同角度直接 early return，
                    // 熱流不會重發，pendingImageSettle 就永遠等不到、預覽差值卡在下一手勢。
                    if (kotlin.math.abs(targetRot - selAnn.rotation) < 0.01f) {
                        imageRotatePreview = 0f
                        pendingImageSettle = null
                        activePathVersion++
                        return
                    }
                    viewModel.commitImageAnnotationRotation(
                        selAnn.id, selAnn.rotation + imageRotatePreview
                    )
                    pendingImageSettle = PendingImageSettle(
                        id = selAnn.id,
                        modelX = selAnn.modelX, modelY = selAnn.modelY,
                        modelWidth = selAnn.modelWidth, modelHeight = selAnn.modelHeight,
                        rotation = targetRot
                    )
                    activePathVersion++
                }
                var drag = awaitDragOrCancellation(down.id)
                while (drag != null && drag.pressed) {
                    if (pinchActive) {
                        commitRotated()
                        pressedHandleCenter = null
                        return
                    }
                    val a = atan2(drag.position.y - pivot.y, drag.position.x - pivot.x) *
                        (180f / Math.PI.toFloat())
                    var d = a - grabAngle
                    while (d > 180f) d -= 360f
                    while (d < -180f) d += 360f
                    imageRotatePreview = d
                    activePathVersion++
                    drag.consume()
                    drag = awaitDragOrCancellation(drag.id)
                }
                commitRotated()
                pressedHandleCenter = null
                return
            }

            // — Resize: nearest handle is a corner (aspect locked, rotation-aware) —
            if (hitIdx >= 0) {
                down.consume()
                pressedHandleCenter = allHandles[hitIdx]
                // All resize math happens in local (unrotated) space about the fixed pivot.
                val anchorLocal = localCorners[
                    when (hitIdx) { 0 -> 3; 1 -> 2; 2 -> 1; else -> 0 }
                ]
                val startLocal = rotatePoint(startOffset, pivot, -theta)
                val grabVec = startLocal - anchorLocal
                val grabLenSq = (grabVec.x * grabVec.x + grabVec.y * grabVec.y).coerceAtLeast(1f)
                imageResizeAnchor = anchorLocal
                imageResizeScale = 1f
                fun commitScaled() {
                    val sc = StrokeTransformUtils.clampUniformScale(imageResizeScale)
                    val r = scaleRectAbout(imageAnnotationRect(selAnn, sx, sy), anchorLocal, sc)
                    val nx = r.left / sx
                    val ny = r.top / sy
                    val nw = r.width / sx
                    val nh = r.height / sy
                    viewModel.commitImageAnnotationResize(selAnn.id, nx, ny, nw, nh)
                    // 等熱流回報對上了才清預覽（見 PendingImageSettle）
                    pendingImageSettle = PendingImageSettle(
                        id = selAnn.id,
                        modelX = nx, modelY = ny,
                        modelWidth = nw, modelHeight = nh,
                        rotation = selAnn.rotation
                    )
                    activePathVersion++
                }
                var drag = awaitDragOrCancellation(down.id)
                while (drag != null && drag.pressed) {
                    if (pinchActive) {
                        commitScaled()
                        pressedHandleCenter = null
                        return
                    }
                    // Project finger travel onto the grab vector → uniform scale
                    val fingerLocal = rotatePoint(drag.position, pivot, -theta)
                    val v = fingerLocal - anchorLocal
                    imageResizeScale = (v.x * grabVec.x + v.y * grabVec.y) / grabLenSq
                    activePathVersion++
                    drag.consume()
                    drag = awaitDragOrCancellation(drag.id)
                }
                commitScaled()
                pressedHandleCenter = null
                return
            }

            // — Move: tap inside the image body —
            if (rotatedRectContains(localRect, theta, startOffset)) {
                down.consume()
                viewModel.setPageLock(true)
                var totalDelta = Offset.Zero
                // 跟手絕對式 + 邊緣自捲（與文字分支同一套，見該處註解）
                fun pushImagePreview() {
                    imageMovePreview = totalDelta
                    // F4：發布拖曳態給 overlay 跨頁畫（model 位移，與提交同公式）。
                    val csw = canvasPixelSizeState.value.width.coerceAtLeast(1f)
                    val csh = canvasPixelSizeState.value.height.coerceAtLeast(1f)
                    viewModel.publishImageDragPreview(
                        EditorViewModel.ImageDragPreview(
                            image = selAnn,
                            dxModel = totalDelta.x * viewModel.modelWidth / csw,
                            dyModel = totalDelta.y * viewModel.modelHeight / csh
                        )
                    )
                }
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
                                pushImagePreview()
                                activePathVersion++
                            }
                        }
                    }
                    try {
                        while (ev != null && ev.pressed) {
                            pointer = ev.position
                            scrolledAtEvent = scrolled
                            totalDelta = pointer - startOffset
                            pushImagePreview()
                            if (pinchActive) {
                                viewModel.commitImageAnnotationMove(selAnn.id, totalDelta.x, totalDelta.y)
                                imageMovePreview = Offset.Zero
                                activePathVersion++
                                viewModel.publishImageDragPreview(null)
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
                // 跨頁：推出本頁 → 整顆換頁（旋轉角保留）；否則舊提交
                val cs = canvasPixelSizeState.value
                val scaleX = DocTransform.invScaleX(cs.width, viewModel.modelWidth)
                val scaleY = DocTransform.invScaleY(cs.height, viewModel.modelHeight)
                val wrapped = wrapCrossPageY(
                    selAnn.modelY + totalDelta.y * scaleY, viewModel.modelHeight,
                    pageIndexRef.value, pageCountRef.value
                )
                if (wrapped != null && totalDelta != Offset.Zero) {
                    // 落點需與 VM 提交時的夾鉗一致，落定比對才對得上（見 InkCanvas settle）。
                    val targetModelX = (selAnn.modelX + totalDelta.x * scaleX)
                        .coerceIn(0f, viewModel.modelWidth)
                    val targetModelY = wrapped.second.coerceIn(0f, viewModel.modelHeight)
                    viewModel.commitImageAnnotationMoveToPage(
                        selAnn.id, wrapped.first, targetModelX, targetModelY
                    )
                    viewModel.setPageLock(false)
                    // 跨頁不立刻清預覽/選取/overlay：DB 非同步回報前先清＝舊頁閃回舊位、
                    // 新頁空窗（實測閃爍）。設落定目標，圖離開本頁時由 InkCanvas 的
                    // 落定 effect 收尾（清預覽＋脫選＋publish null），空窗期 overlay 續畫。
                    pendingImageSettle = PendingImageSettle(
                        id = selAnn.id,
                        modelX = targetModelX,
                        modelY = targetModelY,
                        modelWidth = selAnn.modelWidth,
                        modelHeight = selAnn.modelHeight,
                        rotation = selAnn.rotation
                    )
                    activePathVersion++
                    return
                }
                viewModel.commitImageAnnotationMove(selAnn.id, totalDelta.x, totalDelta.y)
                viewModel.setPageLock(false)
                // 不歸零預覽：等熱流回報新位置才清（見 PendingImageSettle）。
                // 立即歸零會讓 DB 回報前的幾幀用「舊位置+0」繪製 → 圖片閃回原位再跳回來。
                pendingImageSettle = PendingImageSettle(
                    id = selAnn.id,
                    modelX = selAnn.modelX + totalDelta.x * scaleX,
                    modelY = selAnn.modelY + totalDelta.y * scaleY,
                    modelWidth = selAnn.modelWidth,
                    modelHeight = selAnn.modelHeight,
                    rotation = selAnn.rotation
                )
                activePathVersion++
                viewModel.publishImageDragPreview(null)
                return
            }
        }

        // Tap on another image to select it (rotation-aware hit)
        val hitAnn = annotations.firstOrNull { ann ->
            rotatedRectContains(imageAnnotationRect(ann, sx, sy), ann.rotation, startOffset)
        }
        if (hitAnn != null) {
            selectedImageAnnotationId = hitAnn.id
            imageMovePreview = Offset.Zero
            imageResizeScale = 1f
            imageResizeAnchor = null
            imageRotatePreview = 0f
            down.consume()
            activePathVersion++
            return
        }

        // Tap on empty canvas: do nothing, let the event bubble up to the workspace pan handler.
        // 插圖改由工具列觸發（launcher 在 EditorScreen）。舊版在 DOWN 當下就 launch
        // 系統 Activity，而且「空白」只是四個命中測試都沒抓到的 fall-through、
        // 沒有 tap/drag 區分 → 想滑頁也會彈圖庫。
        // 這裡刻意不 consume：圖片工具不畫東西，空白處該讓事件冒泡去捲頁。
        return
}
