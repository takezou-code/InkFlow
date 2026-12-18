package com.vic.inkflow.ui.gesture

import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.gestures.awaitDragOrCancellation
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import com.vic.inkflow.ui.DustParticle
import com.vic.inkflow.ui.EditorViewModel
import com.vic.inkflow.ui.LiftedStrokeSnapshot
import com.vic.inkflow.ui.Tool
import com.vic.inkflow.ui.ERASER_LIVE_WINDOW_POINTS
import com.vic.inkflow.ui.MAX_DUST
import com.vic.inkflow.ui.shouldTriggerQuickSwipeEraser
import com.vic.inkflow.ui.selection.LassoGeometry
import com.vic.inkflow.ui.splitStrokeByPage
import com.vic.inkflow.util.TouchEventLogger
import com.vic.inkflow.util.DocLayout
import com.vic.inkflow.util.EnvelopeUtils
import com.vic.inkflow.util.InkWidthModel
import com.vic.inkflow.util.StrokePoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What [penGesture] needs from InkCanvas (M5e of the touch-layer plan).
 *
 * The freehand loop is the oldest and most stateful part of the canvas: it is
 * the PEN/HIGHLIGHTER/ERASER drag loop, the pressure latch, the preview and
 * the handoff snapshot. The host exposes exactly the members it touches.
 */
internal interface PenGestureHost {
    val viewModel: EditorViewModel
    val scope: CoroutineScope
    val density: Density
    val pinchActive: Boolean
    val activeTool: Tool
    val selectedColor: Color
    val strokeWidth: Float
    val quickSwipeEraserEnabled: Boolean
    val strokeSpeedSensitivity: Float
    val widthResponsiveness: Float
    val pageCount: Int
    val alreadyReleased: Boolean
    val sessionId: Int
    val touchMajorPx: Float
    val touchMinorPx: Float
    val activePath: Path
    val activeEnvelopePath: Path
    val currentPathPoints: SnapshotStateList<StrokePoint>
    val dustFx: SnapshotStateList<DustParticle>
    val pageIndexRef: State<Int>
    val pageGapPxRef: State<Float>
    val pageCountRef: State<Int>
    val canvasPixelSizeState: State<Size>
    var activePathVersion: Int
    var bridgingIds: Set<String>?
    var strokeGestureSeq: Int
    var bridgingSeq: Int
    var liftedSnapshot: LiftedStrokeSnapshot?
    var hotStrokeId: String?
    var eraseVisualActive: Boolean
}

/**
 * The freehand drawing loop, moved verbatim out of InkCanvas (PEN,
 * HIGHLIGHTER and the eraser tool share it).
 *
 * @param calPos finger-calibration offset applied to canvas positions.
 */
internal suspend fun AwaitPointerEventScope.penGesture(
    host: PenGestureHost,
    down: PointerInputChange,
    startOffset: Offset,
    calPos: (Offset) -> Offset,
): Unit = with(host) {
    // Freehand / Lasso / Eraser
    activePath.reset()
    activePath.moveTo(startOffset.x, startOffset.y)
    activeEnvelopePath.reset()

    var lastPointTime = down.uptimeMillis
    val gestureStartTime = down.uptimeMillis
    val zoomAtStrokeStart = viewModel.docZoom.value
    // 本筆累積點列當下所屬的畫布框架。中途若 relayout 改變畫布尺寸，舊點屬舊框架、
    // 提筆卻用新 canvasW 正規化 → 整筆等比偏移（預覽仍在筆尖，所以看不出來）。
    var frameOfPoints = canvasPixelSizeState.value
    val quickSwipeTrace = mutableListOf(startOffset)
    val supportsQuickSwipeEraser = quickSwipeEraserEnabled &&
        (activeTool == Tool.PEN || activeTool == Tool.HIGHLIGHTER)
    // R1：擦除手勢的生命週期收斂在 EraserGesture（見 gesture/EraserGesture.kt）。
    // 橡皮擦在落筆時就開累積器；快滑擦除在觸發那一刻才開；兩條路徑共用同一個
    // 「開門／關門」狀態，不可能一條走累積、另一條又退回「每批一格」。
    val eraserGesture = com.vic.inkflow.ui.gesture.EraserGesture(
        sink = object : com.vic.inkflow.ui.gesture.EraseSink {
            override fun beginEraseGesture() = viewModel.beginEraseGesture()

            override fun deleteStrokes(
                points: List<Offset>,
                markEraseHit: Boolean,
                switchToPenAfterEraseHit: Boolean,
                accumulateToGesture: Boolean
            ) = viewModel.deleteStrokesIntersectingAcrossPages(
                eraserPointsCanvas = points,
                srcPage = pageIndexRef.value,
                canvasH = canvasPixelSizeState.value.height,
                gapPx = pageGapPxRef.value,
                pageCount = pageCountRef.value,
                markEraseHit = markEraseHit,
                switchToPenAfterEraseHit = switchToPenAfterEraseHit,
                accumulateToGesture = accumulateToGesture
            )

            override fun endEraseGesture() = viewModel.endEraseGesture()
            override fun discardEraseGesture() = viewModel.discardEraseGesture()
            override fun clearEraseHitPending() = viewModel.clearEraseHitPending()
        },
        isEraserTool = activeTool == Tool.ERASER
    )
    // F1：共享預覽去重（點數不變不重發，避免每幀垃圾）。
    var lastPublishedSize = -1
    val baseWidth = if (activeTool == Tool.HIGHLIGHTER) strokeWidth * 3f else strokeWidth
    var currentW = baseWidth
    // 觸控筆直讀壓力：Stylus 落筆才進壓力路徑；手指維持速度路徑。
    // down.pressure / drag.pressure 由 Compose 直透 MotionEvent 壓感。
    val isStylusPen = down.type == PointerType.Stylus
    var minPressureSeen = down.pressure
    var maxPressureSeen = down.pressure
    // 壓力模式整筆鎖定一次：前 8 點只觀察，第 8 點起鎖定用壓力還是速度。
    // （之前是逐點閾值切換 → 寫到一半突然從細變粗的「綻開」。）
    var pressureModeLatched = false
    var usePressureMode = false
    var smoothPressure = down.pressure.coerceIn(0f, 1f)
    var lastSmoothPressure = smoothPressure
    // 單點 tap：壓力看似合理（0.05..0.95）才用落筆壓力定寬，否則維持 baseWidth。
    if (isStylusPen && activeTool == Tool.PEN &&
        down.pressure in 0.05f..0.95f
    ) {
        val pSeed = down.pressure.coerceIn(0f, 1f)
        currentW = baseWidth * 0.25f + (baseWidth * 1.7f - baseWidth * 0.25f) * pSeed
    }

    currentPathPoints.clear()
    currentPathPoints.add(StrokePoint(startOffset.x, startOffset.y, currentW))
    activePathVersion++
    down.consume()
    // 連貫畫布：寫筆全程鎖頁，自動捲不觸發作用頁切換，鬆筆才結算跨頁
    viewModel.setPageLock(true)
    // R1：橡皮擦手勢開門（累積器；畫筆/quick-swipe 不開，各自成格）
    eraserGesture.onDown(down.uptimeMillis)
    // 新手勢開始：清掉上一個手勢殘留的視覺接管（正常情況手勢結尾也會清）
    eraseVisualActive = false
    // F3：上一筆交接中途又落筆——沿用舊行為清活路徑（提交段已在資料流，不閃），交接作廢。
    // 注意 reset 後必須補 moveTo，否則後續 quadraticTo 以原點起筆＝左上角怪線。
    // 世代號先跳：交接 effect 若已經跑過 suspension，醒來只會看到「不是我的世代」而放手。
    strokeGestureSeq++
    bridgingIds = null
    bridgingSeq = -1
    activePath.reset()
    activePath.moveTo(startOffset.x, startOffset.y)
    activeEnvelopePath.reset()
    activePathVersion++

    // When the pointer already lifted before we could call awaitDragOrCancellation
    // (DOWN+UP in < one frame), skip the drag loop; the single DOWN point is enough
    // for saveStroke to render a dot.
    var drag: PointerInputChange? = null
    var isRejected = false
    // Peak metrics accumulated during drag for outcome logging.
    // Contact size is only available from nativeEvent at DOWN; track pressure during drag.
    var maxPressureDuring    = down.pressure
    val maxSizeWidthDuring   = touchMajorPx
    val maxSizeHeightDuring  = touchMinorPx

    // Ongoing soft palm-rejection (pressure spike during drag).
    // Threshold > 1.0 so it only fires on devices that report super-normalized
    // pressure (> 1.0 possible on some AOSP/OEM drivers).
    // MIUI caps at 1.0, so this check is benign there.
    if (down.type == PointerType.Touch && down.pressure > 1.5f) {
        isRejected = true
    }

    if (!alreadyReleased && !isRejected) {
        drag = awaitDragOrCancellation(down.id)

            while (drag != null && drag.pressed && !isRejected) {
            // 雙指介入：棄筆，不提交（縮放會改變座標映射）
            if (pinchActive) {
                activePath.reset()
                activeEnvelopePath.reset()
                currentPathPoints.clear()
                activePathVersion++
                // R1：擦除累積器必須結算——雙指是手勢中途才出現，前面已經
                // 刪掉的東西（墓碑已提交）不能被靜默丟掉，否則那些筆再也回不來。
                eraserGesture.onAbort()
                viewModel.setPageLock(false)
                return
            }
            // 框架中途改變（relayout／視窗或紙面尺寸變）：已收的點屬舊畫布框架，
            // 全部按尺寸比例換算到新框架再續畫。已收點與續畫點同框架，
            // 提筆才不會「舊點 × 新係數」＝整筆偏移。
            val frameNow = canvasPixelSizeState.value
            val frameWas = frameOfPoints
            if (frameWas.width > 0f && frameWas.height > 0f &&
                (frameNow.width != frameWas.width || frameNow.height != frameWas.height)
            ) {
                val kx = frameNow.width / frameWas.width
                val ky = frameNow.height / frameWas.height
                for (i in currentPathPoints.indices) {
                    val p = currentPathPoints[i]
                    currentPathPoints[i] = p.copy(x = p.x * kx, y = p.y * ky)
                }
                for (i in quickSwipeTrace.indices) {
                    val q = quickSwipeTrace[i]
                    quickSwipeTrace[i] = Offset(q.x * kx, q.y * ky)
                }
                // 中心線重畫（LASSO/ERASER 的視覺）；PEN 的包絡在下一個點就會重算。
                activePath.reset()
                if (currentPathPoints.isNotEmpty()) {
                    activePath.moveTo(currentPathPoints[0].x, currentPathPoints[0].y)
                    for (i in 1 until currentPathPoints.size) {
                        val a = currentPathPoints[i - 1]
                        val b = currentPathPoints[i]
                        activePath.quadraticTo(a.x, a.y, (a.x + b.x) / 2f, (a.y + b.y) / 2f)
                    }
                }
                activePathVersion++
                frameOfPoints = frameNow
                android.util.Log.w(
                    "InkFlowDiag",
                    "FRAMECHANGE page=${pageIndexRef.value} " +
                        "was=${frameWas.width.toInt()}x${frameWas.height.toInt()} " +
                        "now=${frameNow.width.toInt()}x${frameNow.height.toInt()} " +
                        "kx=${kx} ky=${ky} pts=${currentPathPoints.size} tool=$activeTool"
                )
            }
            // Track peak pressure for outcome log
            maxPressureDuring = maxOf(maxPressureDuring, drag.pressure)
            // 觸控筆壓力追蹤：historical 無 pressure 欄位，用同批 drag.pressure 近似。
            minPressureSeen = minOf(minPressureSeen, drag.pressure)
            maxPressureSeen = maxOf(maxPressureSeen, drag.pressure)
            // 壓力本身先做 EMA 去抖（副廠筆壓感跳動大，直接映射會爆粗細）。
            lastSmoothPressure = smoothPressure
            smoothPressure = smoothPressure * 0.85f +
                drag.pressure.coerceIn(0f, 1f) * 0.15f
            // 前 8 點觀察，之後鎖定整筆模式，不再切換。
            if (!pressureModeLatched && currentPathPoints.size >= 8) {
                pressureModeLatched = true
                usePressureMode = (maxPressureSeen - minPressureSeen) >= 0.05f
            }

            // Pressure spike mid-stroke (same threshold reasoning as above)
            if (drag.type == PointerType.Touch && drag.pressure > 1.5f) {
                isRejected = true
                break
            }

            val calcWidth = { pos: Offset, time: Long, pressure: Float ->
                val prevPt = currentPathPoints.last()
                val dist = kotlin.math.hypot(pos.x - prevPt.x, pos.y - prevPt.y)
                val dt = (time - lastPointTime).coerceAtLeast(1L)
                    val sensitivity = strokeSpeedSensitivity.coerceAtLeast(0.1f)

                val w = if (activeTool == Tool.HIGHLIGHTER) {
                    baseWidth // For highlighter, do NOT apply variable thickness
                } else {
                    // 範圍 0.25x–1.7x（最粗最細對比更像壓感筆），跟隨由設定頁
                    // 「粗細跟手速度」控制（0=鈍 0.95 → 1=靈 0.50，預設 0.80）。
                    val minW = baseWidth * 0.25f
                    val maxW = baseWidth * 1.7f
                    // 觸控筆直讀壓力：只用鎖定後的模式。整手勢壓力幾乎不變
                    // （<0.05，即副廠無壓感筆）→ 整筆退回速度路徑，不中途跳變。
                    // 鎖定前一律速度，避免開頭在兩種模式間橫跳。
                    val usePressure = isStylusPen &&
                        pressureModeLatched && usePressureMode
                    if (usePressure) {
                        // 壓感路徑**也要平滑**（與速度路徑同一個函式）——
                        // 數位板的壓感在取樣之間會跳動，直接用目標值會讓粗細
                        // 逐點跳動（就是被消掉的「竹節」）。
                        val target = minW + (maxW - minW) * pressure.coerceIn(0f, 1f)
                        InkWidthModel.smoothWidth(
                            previousWidth = prevPt.width,
                            targetWidth = target,
                            responsiveness = widthResponsiveness
                        )
                    } else {
                        // 速度路徑：**兩端同一份規則**（`:shared` 的 InkWidthModel）——
                        // 以前桌面接的是一份手抄的常數與平滑，改一邊另一邊就不一樣了。
                        InkWidthModel.widthFor(
                            distPx = dist,
                            dtMs = dt,
                            previousWidth = prevPt.width,
                            baseWidth = baseWidth,
                            isHighlighter = false,
                            sensitivity = sensitivity,
                            responsiveness = widthResponsiveness
                        )
                    }
                }

                lastPointTime = time
                w
            }

            drag.historical.forEach { historical ->
                val hp   = calPos(historical.position)
                val prev = currentPathPoints.last()
                activePath.quadraticTo(prev.x, prev.y, (prev.x + hp.x) / 2f, (prev.y + hp.y) / 2f)
                val w = calcWidth(hp, historical.uptimeMillis, lastSmoothPressure)
                currentPathPoints.add(StrokePoint(hp.x, hp.y, w))
                quickSwipeTrace.add(hp)
            }
            val newPoint  = calPos(drag.position)
            val prevPoint = currentPathPoints.last()
            activePath.quadraticTo(prevPoint.x, prevPoint.y, (prevPoint.x + newPoint.x) / 2f, (prevPoint.y + newPoint.y) / 2f)
            val w = calcWidth(newPoint, drag.uptimeMillis, smoothPressure)
            currentPathPoints.add(StrokePoint(newPoint.x, newPoint.y, w))
            quickSwipeTrace.add(newPoint)

            if (supportsQuickSwipeEraser && !eraserGesture.quickSwipeTriggered) {
                val triggered = shouldTriggerQuickSwipeEraser(
                    points = quickSwipeTrace,
                    elapsedMs = drag.uptimeMillis - gestureStartTime,
                    density = density
                )
                if (triggered && eraserGesture.onQuickSwipe()) {
                    eraseVisualActive = true
                    activePath.reset()
                    activeEnvelopePath.reset()
                    // reset 後補 moveTo，否則後續筆段以原點起筆（同左上角怪線）。
                    activePath.moveTo(newPoint.x, newPoint.y)
                }
            }

            if (!eraserGesture.quickSwipeTriggered && (activeTool == Tool.PEN || activeTool == Tool.HIGHLIGHTER)) {
                // 預覽與入庫吃「同一份原始點列」：平滑只在共用層
                // EnvelopeUtils.presmooth 裡做一次。以前預覽先過 3 點平均，
                // 那會把筆尖往回拉 1/3 段距（快筆 ~20px），而且提筆換成
                // 未平滑的點列時整條線會跳一下。
                // F2：寬先 ×docZoom——提交入庫即此語義，預覽與成品同管線（zoom=1 時與舊行為一致）。
                val zoomPrev = viewModel.docZoom.value.coerceAtLeast(0.1f)
                val previewPts = currentPathPoints.map { it.copy(width = it.width * zoomPrev) }
                val newPath = EnvelopeUtils.generateEnvelopePath(previewPts)
                activeEnvelopePath.reset()
                activeEnvelopePath.addPath(newPath)
            }

            // F1：跨頁共享預覽（src 紙除外，走直接路徑）。點數不變不重發。
            // 橡皮擦不發：全圓圈在 src 紙即時回饋，鄰頁沒有東西可畫（省一次傳輸＋鄰頁重繪）。
            if ((activeTool == Tool.PEN || activeTool == Tool.HIGHLIGHTER ||
                    activeTool == Tool.LASSO) &&
                currentPathPoints.size != lastPublishedSize
            ) {
                lastPublishedSize = currentPathPoints.size
                val zoomPub = viewModel.docZoom.value.coerceAtLeast(0.1f)
                val pubPts = currentPathPoints.map { it.copy(width = it.width * zoomPub) }
                val segs = DocLayout.splitByPage(
                    items = pubPts,
                    yOf = { it.y },
                    canvasH = canvasPixelSizeState.value.height,
                    gapPx = pageGapPxRef.value,
                    srcPage = pageIndexRef.value,
                    pageCount = pageCountRef.value,
                    local = { p, ly -> p.copy(y = ly) }
                ).filter { it.first != pageIndexRef.value }
                viewModel.publishInFlight(
                    if (segs.isEmpty()) null
                    else EditorViewModel.InFlightPreview(
                        tool = activeTool,
                        segments = segs.toMap(),
                        colorArgb = selectedColor.toArgb()
                    )
                )
            }

            activePathVersion++
            drag.consume()

            if (activeTool == Tool.ERASER || eraserGesture.quickSwipeTriggered) {
                // 橡皮屑(灰石粒):從橡皮擦圓環頭左右寬扇形噴出、重力往下落
                // 「大而少」而不是「多而密」——更明顯、每幀畫的顆數少、不吃效能
                val hp = calPos(drag.position)
                val drnd = kotlin.random.Random.Default
                repeat(if (drnd.nextFloat() < 0.25f) 3 else 2) {
                    if (dustFx.size >= MAX_DUST) dustFx.removeAt(0)
                    // 水平扇形 ±175px/s,垂直只有小上踢/小下墜,重力接管往下
                    val vx = (drnd.nextFloat() * 2f - 1f) * 175f
                    val vy = -30f + drnd.nextFloat() * 60f
                    dustFx.add(
                        DustParticle(
                            x = hp.x, y = hp.y,
                            vx = vx,
                            vy = vy,
                            radius = 3f + drnd.nextFloat() * 3.5f,
                            t0Nanos = System.nanoTime(),
                            alphaScale = 0.65f + drnd.nextFloat() * 0.35f
                        )
                    )
                }
            }

            if (activeTool == Tool.ERASER || eraserGesture.quickSwipeTriggered) {
                // Live erase: send only a recent window and throttle dispatches.
                // This keeps interaction fluid for large documents while the final
                // end-of-gesture pass still runs on the full path.
                val fromIndex = (currentPathPoints.size - ERASER_LIVE_WINDOW_POINTS).coerceAtLeast(0)
                val points = currentPathPoints.subList(fromIndex, currentPathPoints.size)
                    .map { Offset(it.x, it.y) }
                // 手勢中途只記命中不切筆（切筆留到手勢結尾，
                // 避免 pointerInput key 變化中途重啟打斷手勢）。
                // 跨頁擦除：擦過紙界時鄰頁一起擦（各頁分段，累積器按頁收）。
                eraserGesture.onLive(drag.uptimeMillis, points)
            }
            drag = awaitDragOrCancellation(drag.id)
        }
    } // end !alreadyReleased

    // drag==null means the system cancelled the gesture (e.g. native palm detection).
    // alreadyReleased taps fall through to saving as a dot — NOT cancelled.
    val wasCancelled = drag == null && !alreadyReleased
    if (wasCancelled || isRejected) {
        TouchEventLogger.logOutcome(
            sessionId       = sessionId,
            outcome         = if (wasCancelled) "CANCELLED_SYSTEM" else "REJECTED_PRESSURE",
            pointCount      = currentPathPoints.size,
            maxPressure     = maxPressureDuring,
            maxSizeWidthPx  = maxSizeWidthDuring,
            maxSizeHeightPx = maxSizeHeightDuring
        )
        // Gracefully discard the in-flight path
        activePath.reset()
        activeEnvelopePath.reset()
        currentPathPoints.clear()
        activePathVersion++
        bridgingIds = null
        bridgingSeq = -1
        viewModel.publishInFlight(null)
        eraserGesture.onAbort()
        eraseVisualActive = false
        viewModel.setPageLock(false)
        return
    }

    // 手指全程沒動、縮放卻在中途發生過：同樣丟棄，避免提交錯位座標
    if (viewModel.docZoom.value != zoomAtStrokeStart) {
        activePath.reset()
        activeEnvelopePath.reset()
        currentPathPoints.clear()
        activePathVersion++
        bridgingIds = null
        bridgingSeq = -1
        viewModel.publishInFlight(null)
        eraserGesture.onAbort()
        eraseVisualActive = false
        viewModel.setPageLock(false)
        return
    }

    // 統一的「擦除手勢收尾」：一般橡皮擦與快滑擦除走完全相同的管線。
    // R1：live 批次＋final 都進手勢累積器（快滑在觸發那一刻才開門），整段合併成一格 undo。
    // quick-swipe 本來就是筆：不記旗不切筆；橡皮擦手勢結尾可觸發自動切回畫筆。
    fun finishErase() {
        val points = if (currentPathPoints.size == 1) {
            val pt = currentPathPoints.first()
            listOf(Offset(pt.x, pt.y), Offset(pt.x + 0.01f, pt.y))
        } else {
            currentPathPoints.map { Offset(it.x, it.y) }
        }
        eraserGesture.onFinish(points)
    }
    when (activeTool) {
        Tool.PEN, Tool.HIGHLIGHTER -> {
            if (eraserGesture.quickSwipeTriggered) {
                TouchEventLogger.logOutcome(
                    sessionId       = sessionId,
                    outcome         = "QUICK_SWIPE_ERASE",
                    pointCount      = currentPathPoints.size,
                    maxPressure     = maxPressureDuring,
                    maxSizeWidthPx  = maxSizeWidthDuring,
                    maxSizeHeightPx = maxSizeHeightDuring
                )
                finishErase()
            } else {
                // A single-point tap produces no drag points; duplicate it so
                // saveStroke receives ≥2 points and StrokeCap.Round renders a dot.
                val rawPts = if (currentPathPoints.size == 1)
                    listOf(currentPathPoints[0], currentPathPoints[0])
                else
                    currentPathPoints.toList()
                // 提筆零形變：這一份就是最後一幀預覽用的點列，中間不再做任何
                // 預覽專屬平滑（平滑在 EnvelopeUtils 內、兩邊共用），所以鬆筆
                // 不會換形狀，筆尖也不會回彈。
                val pts = rawPts
                TouchEventLogger.logOutcome(
                    sessionId       = sessionId,
                    outcome         = "ACCEPTED",
                    pointCount      = pts.size,
                    maxPressure     = maxPressureDuring,
                    maxSizeWidthPx  = maxSizeWidthDuring,
                    maxSizeHeightPx = maxSizeHeightDuring
                )
                // 連貫畫布：按紙界（含頁間隙）切段，分頁存檔，一筆可橫跨多頁
                val srcPage = pageIndexRef.value
                val segs = splitStrokeByPage(
                    pts = pts,
                    canvasH = canvasPixelSizeState.value.height,
                    gapPx = pageGapPxRef.value,
                    srcPage = srcPage,
                    pageCount = pageCountRef.value
                )
                var lastPage = srcPage
                // F3：記下本紙段 id 交接（提筆不清活路徑，等資料流出現）；
                // 鄰頁段由各紙提交流接著畫。
                val bridged = mutableSetOf<String>()
                // 提筆正規化吃「收點當時」的框架，不是現在的 canvas：
                // 手勢途中若 relayout，兩者不同 → 整筆按比例偏移。
                val frameW = frameOfPoints.width
                val frameH = frameOfPoints.height
                // 一段紙界＝一段落庫，但**一個手勢只記一格 undo**：所有段交給
                // saveStrokes 同一批寫、合成一個 AddStrokes，跨頁一筆按一次復原
                // 就整筆消失（不是按頁數次）。
                val liveSegs = segs.filter { it.second.size >= 2 }
                val liveIds = viewModel.saveStrokes(
                    segments = liveSegs.map { (pg, segPts) ->
                        EditorViewModel.StrokeSegment(segPts, pg)
                    },
                    color = selectedColor,
                    tool = activeTool,
                    baseWidth = strokeWidth,
                    frameW = frameW,
                    frameH = frameH
                )
                liveSegs.forEachIndexed { index, (pg, _) ->
                    if (pg == pageIndexRef.value) {
                        liveIds.getOrNull(index)?.let { bridged += it }
                    }
                    lastPage = pg
                }
                bridgingIds = bridged.takeIf { it.isNotEmpty() }
                bridgingSeq = if (bridgingIds != null) strokeGestureSeq else -1
                // 交接法醫線：這一筆的存活完全靠「live→overlay→bitmap」三段接力，
                // 出現閃爍時先看這行與後續 HANDOFF/CACHE 的 seq 對不對得上。
                android.util.Log.w(
                    "InkFlowDiag",
                    "LIFT seq=$strokeGestureSeq ids=${bridgingIds?.joinToString(",") { it.take(8) } ?: "-"}" +
                        " n=${pts.size} page=$srcPage"
                )
                // 最後一筆停在向量層（不烙位圖）：落庫後的第一幀就是清晰版。
                // 順手烙一張交接快照：頁流在接下來幾幀裡可能排空一幀（剛落庫的
                // 合併流還沒吐出這筆），那一幀靠這張補——墨不會消失。
                bridged.lastOrNull()?.let { newHot ->
                    hotStrokeId = newHot
                    // 快照的寬度必須跟「最後一幀預覽」逐字相同：預覽畫的是
                    // currentPathPoints × docZoom（見上方 F2）。少了這一步，
                    // 提筆瞬間墨會突然換成另一個粗細＝使用者看到的「提筆閃」。
                    val snapPts = currentPathPoints.map { it.copy(width = it.width * zoomAtStrokeStart) }
                    liftedSnapshot = LiftedStrokeSnapshot(
                        ids = bridged.toSet(),
                        path = EnvelopeUtils.generateEnvelopePath(snapPts),
                        color = selectedColor,
                        isHighlighter = activeTool == Tool.HIGHLIGHTER,
                        atMs = android.os.SystemClock.uptimeMillis()
                    )
                } ?: run { liftedSnapshot = null }
                eraseVisualActive = false
                viewModel.setPageLock(false)
                // M1 全活頁：目標紙本來就活著，無需激活（提筆零跳轉）
            }
        }
        Tool.LASSO -> {
            activePath.close()
            // 全走跨頁聯集：切分保留同頁多段（閉環過界兩次不斷段），每段裁到本頁閉合，
            // 同頁閉環裁剪後原樣＝舊單頁行為，不再分叉。
            val lassoPts = currentPathPoints.map { Offset(it.x, it.y) }
            val canvasW = canvasPixelSizeState.value.width
            val canvasH = canvasPixelSizeState.value.height
            LassoGeometry.fromFreeform(
                pointsCanvas = lassoPts,
                srcPage = pageIndexRef.value,
                pageCount = pageCountRef.value,
                gapPx = pageGapPxRef.value,
                canvasW = canvasW,
                canvasH = canvasH,
                modelW = viewModel.modelWidth,
                modelH = viewModel.modelHeight
            )?.let { viewModel.selectLassoRegion(it) }
        }
        Tool.ERASER -> finishErase()
        else -> { }
    }
    if (activeTool == Tool.PEN || activeTool == Tool.HIGHLIGHTER) {
        // F3：活路徑等交接（上附 LaunchedEffect），這裡不清；
        // 共享預覽也不在這裡關——鄰頁段還在路上，現在關鄰頁閃。
        // 關閉由交接完成/2s兜底統一做。存了零段（全是單點碎段）才立刻清。
        if (bridgingIds == null) {
            activePath.reset()
            activeEnvelopePath.reset()
            currentPathPoints.clear()
            activePathVersion++
            viewModel.publishInFlight(null)
        }
    } else {
        activePath.reset()
        activeEnvelopePath.reset()
        activePathVersion++
        currentPathPoints.clear()
        viewModel.publishInFlight(null)
    }
    // R1：擦除手勢關門（合併推一格）。橡皮擦與「已觸發的快滑擦除」都開過門，
    // 所以這裡看旗標而不是看工具——看工具的話快滑那條永遠關不了門。
    eraserGesture.onEnd()
    eraseVisualActive = false
    // 兜底：自由筆各提交路徑在此統一清鎖（PEN/HL 已在分支內清過，重複無害）
    viewModel.setPageLock(false)
}
