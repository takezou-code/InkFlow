package com.vic.inkflow.ui

import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.ImageAnnotation
import com.vic.inkflow.data.aiTextContentWidth
import com.vic.inkflow.data.Point
import com.vic.inkflow.data.repository.DocSpaceMigrator
import com.vic.inkflow.ui.editor.ExportController
import com.vic.inkflow.ui.selection.SelectionController
import com.vic.inkflow.ui.selection.SelectionRegion
import com.vic.inkflow.ui.selection.SelectionState
import com.vic.inkflow.util.UndoStack
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.data.Stroke
import com.vic.inkflow.data.StrokeWithSamples
import com.vic.inkflow.data.TextAnnotation
import com.vic.inkflow.data.TextFlowBox
import com.vic.inkflow.data.reflowTextFlowY
import com.vic.inkflow.util.IntersectionUtils
import com.vic.inkflow.util.DocTransform
import com.vic.inkflow.util.EnvelopeUtils
import com.vic.inkflow.util.StrokePoint
import com.vic.inkflow.util.StrokeTransformUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModel(
    private val repos: InkFlowRepositories,
    val documentUri: String,
    private val settingsRepository: EditorSettingsRepository
) : ViewModel() {

    companion object {
        /** Default model coordinate space (A4 portrait PDF points). */
        const val MODEL_W = 595f
        const val MODEL_H = 842f
        private const val DEFAULT_PEN_STROKE_WIDTH = 4f
        private const val DEFAULT_HIGHLIGHTER_STROKE_WIDTH = 8f
        private const val DEFAULT_ERASER_RADIUS = 10f
        const val ERASER_RADIUS_MIN = 4f
        const val ERASER_RADIUS_MAX = 24f
    }

    // ── Paper Style ──────────────────────────────────────────────────────────────
    private val _paperStyle = MutableStateFlow(PaperStyle())
    val paperStyle: StateFlow<PaperStyle> = _paperStyle.asStateFlow()

    /** Model coordinate width for this document. All DB coordinates are in [0, modelWidth]. */
    val modelWidth: Float get() = _paperStyle.value.widthPt
    /** Model coordinate height for this document. All DB coordinates are in [0, modelHeight]. */
    val modelHeight: Float get() = _paperStyle.value.heightPt

    /**
     * Called once when a PDF is opened to set the model space to match the first page.
     * Must be called before any strokes are drawn.
     */
    fun initializePaperSize(w: Float, h: Float) {
        if (w > 0f && h > 0f) {
            _paperStyle.value = _paperStyle.value.copy(widthPt = w, heightPt = h)
            // NOTE: canvasW/canvasH are NOT updated here. They store the actual pixel
            // dimensions of the InkCanvas composable (set by setCanvasSize/onSizeChanged).
            // Overwriting them with PDF point values (e.g. 595) would break the
            // canvas-pixel ↔ model-space normalisation that every tool relies on.
            // S1 單畫布：此處的 (w,h) 是回填 stride 唯一可信來源（真 PDF 尺寸），順手觸發。
            ensureDocSpaceMigrated(h)
        }
    }

    /**
     * S1 單畫布 docY 回填已於 P3 抽到 [DocSpaceMigrator]（舊檔案墨跡位置正確性的
     * 關鍵路徑，值得有自己的名字與測試）。這裡保留這個薄封裝，因為
     * initializePaperSize 是它的唯一觸發點，註解要留在觸發處才看得到因果。
     */
    private val docSpaceMigrator = DocSpaceMigrator(repos, documentUri)
    private fun ensureDocSpaceMigrated(modelH: Float) {
        docSpaceMigrator.launch(viewModelScope, modelH)
    }

    /** S1 雙寫步幅：live modelH（與回填同源；紙改尺寸後 S2 接 rebase）。 */
    private val docStride: Float get() = modelHeight.coerceAtLeast(1f)

    /**
     * R3：提取整組撤銷的頁操作回調（EditorScreen 接線：有 Context＋PdfViewModel 的那層，
     * EditorViewModel 碰不到 PdfViewModel）。
     */
    data class ExtractPageOps(
        /** 刪整頁（undo 用；VM 已先做「頁上無別的內容」守衛）。 */
        val deletePage: (Int) -> Unit,
        /** 在指定頁後插入空白頁（redo 用，頁尺寸用當下 model）。 */
        val insertPageAfter: (Int) -> Unit,
    )
    var extractPageOps: ExtractPageOps? = null

    /**
     * F4 圖片直接拖：拖曳中狀態（實體＋model 位移），overlay 跨頁畫在紙上層。
     * 與套索 overlay 同協議：放開/取消即清。src 紙原本照畫（同像素複畫無感）。
     */
    data class ImageDragPreview(
        val image: ImageAnnotation,
        val dxModel: Float,
        val dyModel: Float
    )
    private val _imageDragPreview = MutableStateFlow<ImageDragPreview?>(null)
    val imageDragPreview: StateFlow<ImageDragPreview?> = _imageDragPreview.asStateFlow()
    fun publishImageDragPreview(p: ImageDragPreview?) {
        _imageDragPreview.value = p
    }

    /** Updates the paper style (size + background template). */
    fun setPaperStyle(style: PaperStyle) {
        _paperStyle.value = style
        // NOTE: canvasW/canvasH remain as the actual pixel size from setCanvasSize.
        // modelWidth/modelHeight (derived from _paperStyle) change automatically.
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setPaperStyle(documentUri, style)
        }
    }


    // Canvas pixel dimensions — reported by InkCanvas via setCanvasSize().
    // Default to MODEL dimensions so normalisation is identity before the first size report.
    //
    // Volatile 不是多餘的：寫入在主線程（onSizeChanged），但讀取有一處在
    // Dispatchers.Default（deleteStrokesIntersecting 的相交計算）。plain var 跨線程
    // 讀在 JVM 語義下允許無限期 stale——實務上 ART 幾乎都會刷新，但橡皮擦命中用錯
    // 一次縮放係數就是整批擦錯/擦空，而這裡修掉它只要兩個字。
    @Volatile
    private var canvasW = modelWidth
    @Volatile
    private var canvasH = modelHeight

    fun setCanvasSize(w: Float, h: Float) {
        if (w > 0f && h > 0f) {
            canvasW = w
            canvasH = h
        }
    }

    private val _selectedTool = MutableStateFlow(Tool.PEN)
    val selectedTool: StateFlow<Tool> = _selectedTool.asStateFlow()

    // For stylus button quick eraser: save the tool before button press
    private var toolBeforeStylusButton: Tool? = null

    private val _selectedColor = MutableStateFlow(Color(0xFF111827))
    val selectedColor: StateFlow<Color> = _selectedColor.asStateFlow()

    // Per-tool color memory (updated on init and whenever the user picks a color)
    private var penColor: Color = Color(0xFF111827)
    private var highlighterColor: Color = Color(0xFFFFC700)
    private var penStrokeWidth: Float = DEFAULT_PEN_STROKE_WIDTH
    private var highlighterStrokeWidth: Float = DEFAULT_HIGHLIGHTER_STROKE_WIDTH

    // 固定色盤：唯一顏色來源，取自設定頁（default_recent_colors）
    private val _palette = MutableStateFlow(
        listOf(
            Color(0xFF000000),
            Color(0xFFFFC700),
            Color(0xFFF87171),
            Color(0xFF4ADE80)
        )
    )
    val palette: StateFlow<List<Color>> = _palette.asStateFlow()

    private val _strokeWidth = MutableStateFlow(DEFAULT_PEN_STROKE_WIDTH)
    val strokeWidth: StateFlow<Float> = _strokeWidth.asStateFlow()

    private val _eraserRadius = MutableStateFlow(DEFAULT_ERASER_RADIUS)
    /** 橡皮擦半徑(model 單位);全域偏好。命中判定與預覽渲染共用同一個值。 */
    val eraserRadius: StateFlow<Float> = _eraserRadius.asStateFlow()

    private val _inputMode = MutableStateFlow(InputMode.FREE)
    val inputMode: StateFlow<InputMode> = _inputMode.asStateFlow()

    // 文件級縮放（整份同縮，Chrome 式）：Workspace 雙指寫入，InkCanvas 只讀判定。
    // pinchActive 為 true 時各畫筆迴圈必須棄筆；docZoom 變化即代表中途被縮放過。
    private val _docZoom = MutableStateFlow(1f)
    val docZoom: StateFlow<Float> = _docZoom.asStateFlow()
    fun setDocZoom(z: Float) { _docZoom.value = z }
    private val _pinchActive = MutableStateFlow(false)
    val pinchActive: StateFlow<Boolean> = _pinchActive.asStateFlow()
    fun setPinchActive(active: Boolean) {
        _pinchActive.value = active
        if (active) watchLock(10000L, { _pinchActive.value }, { _pinchActive.value = false }, "pinchActive")
    }

    /**
     * P0-B：單頁「要不要顯示拖曳預覽」的布林流（derived，distinctUntilChanged）。
     * 圖片拖曳／選取拖曳是全域 Flow，不想讓 52 個頁面各自 collectAsState 全重組——
     * 每頁訂閱這個 Boolean，只有「這一頁」的結果變了才重組。
     */
    fun dragOverlayFor(pageIndex: Int): kotlinx.coroutines.flow.Flow<Boolean> =
        kotlinx.coroutines.flow.combine(_dragPreviewActive, _imageDragPreview) { da, d ->
            (da && selectionPage() == pageIndex) ||
                (d != null && com.vic.inkflow.util.DocLayout.draggedLocalVertical(
                    anchorPage = d.image.pageIndex,
                    offsetInAnchorPage = d.image.modelY + d.dyModel,
                    extent = d.image.modelHeight,
                    pageIndex = pageIndex,
                    pageH = modelHeight.coerceAtLeast(1f)
                ) != null)
        }.distinctUntilChanged()

    /**
     * P0：鎖看門狗——set(true) 後 10s 若還沒人清，強制清並記 log（協議：無超時的鎖視為 bug）。
     * 全活頁下誤觸成本低（只影響側欄跟隨／棄筆判定，不會斷筆）；epoch 保證後來的 set 蓋掉舊表。
     */
    private var lockWatchEpoch = 0L
    private fun watchLock(timeoutMs: Long, isStuck: () -> Boolean, clear: () -> Unit, tag: String) {
        val e = ++lockWatchEpoch
        viewModelScope.launch {
            kotlinx.coroutines.delay(timeoutMs)
            if (lockWatchEpoch == e && isStuck()) {
                android.util.Log.w("InkFlowLock", "$tag stuck > ${timeoutMs}ms, force-clear")
                clear()
            }
        }
    }

    // 二維平移的水平分量（px）：空白區單指＋雙指全域寫入，
    // 放手停留、跨頁保持；Workspace 負責鉗制（至少留一半紙在區內），這裡只存原始值。
    private val _panOffsetX = MutableStateFlow(0f)
    val panOffsetX: StateFlow<Float> = _panOffsetX.asStateFlow()
    fun setPanOffsetX(px: Float) { _panOffsetX.value = px }

    private val _quickSwipeEraserEnabled = MutableStateFlow(false)
    val quickSwipeEraserEnabled: StateFlow<Boolean> = _quickSwipeEraserEnabled.asStateFlow()

    private val _autoSwitchToPenAfterErase = MutableStateFlow(false)
    val autoSwitchToPenAfterErase: StateFlow<Boolean> = _autoSwitchToPenAfterErase.asStateFlow()

    // 擦除分兩個階段：命中＋樂觀隱藏（eraserMutex 串行，毫秒級）與背景墓碑（鎖外）。
    // 舊碼把 tombstone（UPDATE＋DELETE points＋fsync）包在同一把鎖裡，下一批擦除
    // 因此排在磁碟後面——連續快擦時畫面會落後手指。
    // 手勢結算不看鎖，看「這一個手勢自己的批次」是否寫完（EraseGestureAccumulator）。
    private val eraserMutex = Mutex()
    private val eraseHitPending = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _strokeSpeedSensitivity = MutableStateFlow(1f)
    val strokeSpeedSensitivity: StateFlow<Float> = _strokeSpeedSensitivity.asStateFlow()

    // 粗細靈敏度（全域偏好，0=鈍 → 1=靈）：設定頁寫入，隨文件 VM 重建載入。
    // 映射到跟隨濾波 smoothOld = 0.95 - 0.45*r（預設 0.33 → 0.80）。
    private val _widthResponsiveness = MutableStateFlow(0.33f)
    val widthResponsiveness: StateFlow<Float> = _widthResponsiveness.asStateFlow()

    // 手指觸控落筆校正：只在手指模式(FREE)＋Touch 接觸時生效，觸控筆模式不受影響。
    // dp 為單位，套用時經 density 轉 px。設定頁寫全域 prefs，這裡隨文件 VM 重建載入。
    private val _touchCalEnabled = MutableStateFlow(false)
    val touchCalEnabled: StateFlow<Boolean> = _touchCalEnabled.asStateFlow()
    private val _touchCalDxDp = MutableStateFlow(0f)
    val touchCalDxDp: StateFlow<Float> = _touchCalDxDp.asStateFlow()
    private val _touchCalDyDp = MutableStateFlow(0f)
    val touchCalDyDp: StateFlow<Float> = _touchCalDyDp.asStateFlow()

    private val _selectedShapeSubType = MutableStateFlow(ShapeSubType.RECT)
    val selectedShapeSubType: StateFlow<ShapeSubType> = _selectedShapeSubType.asStateFlow()

    private val _selectedLassoSubType = MutableStateFlow(LassoSubType.FREEFORM)
    val selectedLassoSubType: StateFlow<LassoSubType> = _selectedLassoSubType.asStateFlow()

    fun onLassoSubTypeSelected(type: LassoSubType) {
        _selectedLassoSubType.value = type
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val prefs = settingsRepository.resolvePreferences(documentUri)
            withContext(Dispatchers.Main) {
                _selectedTool.value = prefs.tool
                penColor = Color(prefs.colorArgb)
                highlighterColor = Color(prefs.highlighterColorArgb)
                penStrokeWidth = prefs.penStrokeWidth
                highlighterStrokeWidth = prefs.highlighterStrokeWidth
                _selectedColor.value = if (prefs.tool == Tool.HIGHLIGHTER) highlighterColor else penColor
                _strokeWidth.value = strokeWidthFor(prefs.tool)
                _selectedShapeSubType.value = prefs.shapeSubType
                _inputMode.value = prefs.inputMode.let {
                    if (it == InputMode.PALM_REJECTION) InputMode.STYLUS_ONLY else it
                }
                _quickSwipeEraserEnabled.value = prefs.quickSwipeEraserEnabled
                _autoSwitchToPenAfterErase.value = prefs.autoSwitchToPenAfterErase
                _eraserRadius.value = prefs.eraserRadius
                _strokeSpeedSensitivity.value = prefs.strokeSpeedSensitivity
                _widthResponsiveness.value = settingsRepository.getWidthResponsiveness()
                _touchCalEnabled.value = prefs.touchCalEnabled
                _touchCalDxDp.value = prefs.touchCalDxDp
                _touchCalDyDp.value = prefs.touchCalDyDp
                _palette.value = prefs.palette.map { Color(it) }
                val restoredStyle = _paperStyle.value.copy(
                    background = prefs.background,
                    widthPt = prefs.paperWidthPt ?: _paperStyle.value.widthPt,
                    heightPt = prefs.paperHeightPt ?: _paperStyle.value.heightPt
                )
                _paperStyle.value = restoredStyle
                // NOTE: canvasW/canvasH must NOT be updated here.
                // They store the actual pixel dimensions of the InkCanvas widget,
                // reported by setCanvasSize() via onSizeChanged during layout.
                // restoredStyle.widthPt/heightPt are in PDF points (e.g. 595×842),
                // NOT screen pixels; writing them here would overwrite the correct
                // canvas size and cause strokes to appear magnified / offset.
            }
        }
    }

    fun cycleInputMode() {
        // 雙模式：手指模式 <-> 觸控筆模式（PALM_REJECTION 已併入觸控筆模式）
        val next = when (_inputMode.value) {
            InputMode.STYLUS_ONLY -> InputMode.FREE
            else -> InputMode.STYLUS_ONLY
        }
        _inputMode.value = next
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setInputMode(documentUri, next)
        }
    }

    fun onQuickSwipeEraserEnabledChanged(enabled: Boolean) {
        _quickSwipeEraserEnabled.value = enabled
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setQuickSwipeEraserEnabled(documentUri, enabled)
        }
    }

    fun onAutoSwitchToPenAfterEraseChanged(enabled: Boolean) {
        _autoSwitchToPenAfterErase.value = enabled
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setAutoSwitchToPenAfterErase(documentUri, enabled)
        }
    }

    fun setStrokeSpeedSensitivity(sensitivity: Float) {
        _strokeSpeedSensitivity.value = sensitivity
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setStrokeSpeedSensitivity(documentUri, sensitivity)
        }
    }

    fun onShapeSubTypeSelected(type: ShapeSubType) {
        _selectedShapeSubType.value = type
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setShapeSubType(documentUri, type)
        }
    }

    private val _pageIndex = MutableStateFlow(0)
    val pageIndex: StateFlow<Int> = _pageIndex.asStateFlow()

    /**
     * 跨頁手勢鎖：InkCanvas 在筆/拖曳手勢 consume 後置 true，
     * Workspace 的 onScrollPage 在此期間忽略自動捲動帶來的作用頁切換，
     * 避免 InkCanvas 在手勢中途被 StaticPageOverlay 替換導致斷筆。
     * 手勢結束（提交/丟棄）必須清鎖；新手勢入口也會清鎖兜底。
     */
    private val _pageLock = MutableStateFlow(false)
    fun isPageLocked(): Boolean = _pageLock.value
    fun setPageLock(locked: Boolean) {
        _pageLock.value = locked
        if (locked) watchLock(10000L, { _pageLock.value }, { _pageLock.value = false }, "pageLock")
    }

    /**
     * 套索拖曳預覽旗標：LASSO 移動手勢進行中為 true。
     * Workspace 在此期間把作用頁 item 置頂（zIndex）並用 overlay 繪製選取預覽，
     * 拖出紙界的框/墨不會被後頁蓋住，放開提交後清旗。
     */
    private val _dragPreviewActive = MutableStateFlow(false)
    val dragPreviewActive: StateFlow<Boolean> = _dragPreviewActive.asStateFlow()
    fun setDragPreviewActive(active: Boolean) { _dragPreviewActive.value = active }

    private val _pendingStrokes = MutableStateFlow<Map<String, StrokeWithSamples>>(emptyMap())

    val currentTextAnnotations: StateFlow<List<TextAnnotation>> = pageIndex.flatMapLatest { index ->
        repos.texts.getForPage(documentUri, index)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val currentImageAnnotations: StateFlow<List<ImageAnnotation>> = pageIndex.flatMapLatest { index ->
        repos.images.getForPage(documentUri, index)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Undo / Redo stacks
    //
    // 機械層（兩個堆、分支交換、世代號）在 `:shared` 的 `UndoStack`——**平板與桌面
    // 用同一份**。「什麼時候該記一格、什麼時候該清棧」是觸控契約的一部分，留在這裡。
    //
    // 上限 200 格是這個平台的調校值（桌面的 `UndoStack` 預設 64：它的一格是整個手勢，
    // 比較吃記憶體）。規則是共用的，數字是各平台自己調。
    private val undoRedo = UndoStack<DrawCommand>(maxDepth = 200)

    /**
     * undo／redo 的套用鎖。
     *
     * 命令的「取用」留在 Main（`takeUndo()`／`takeRedo()` 同步做，連點的取用順序＝
     * 點擊順序），但「套用＋回推」必須一次一筆：每格 undo 都是一條獨立的 IO coroutine，
     * 兩條並行時完成順序可能相反，`pushRedo`／`pushUndo` 就會把另一棧寫成相反的次序
     * （下一次 redo 先套用後面那一格）——使用者看到的就是「undo/redo 順序錯亂」。
     */
    private val undoMutex = Mutex()

    /**
     * 最近一次 undo／redo 的套用工作；新工作先 `join()` 它。
     *
     * 光有 [undoMutex] 還不夠：`launch(Dispatchers.IO)` 不保證先 launch 的先拿到鎖
     * （兩條 coroutine 會被不同執行緒同時撿起），所以「套用順序＝點擊順序」必須由
     * 串接明著保證，不能靠排程剛好先跑第一條。只在 Main 上讀寫（undo/redo 只從 UI 呼叫）。
     */
    private var undoJob: Job? = null

    /**
     * 進行中的**可復原寫入**（一次編輯＝寫 DB → 成功後 pushUndo）的數量。
     *
     * 為什麼需要它：undo 命令是「寫入成功後」才推入，而寫入是 async 的。畫完一筆
     * 立刻按復原時，棧頂還是上一筆（或空的）——使用者看到「按了沒反應／復原錯格」。
     * undo/redo 因此必須先等這個計數歸零（見 [awaitPendingEdits]），才會取命令；
     * [canUndo] 也把它算進去，按鈕在寫入飛行中就是可按的（按下去會等到落定再撤）。
     *
     * 註冊必須**同步**發生在呼叫執行緒（Main，見 [beginEdit]）：若等 coroutine 被
     * 排程才 +1，按下 undo 的那一瞬間可能還沒註冊，等待就被跳過。
     */
    private val pendingEdits = MutableStateFlow(0)

    val canUndo: StateFlow<Boolean> =
        combine(undoRedo.canUndo, pendingEdits) { hasCommand, pending -> hasCommand || pending > 0 }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val canRedo: StateFlow<Boolean> get() = undoRedo.canRedo

    private fun pushUndo(command: DrawCommand) = undoRedo.push(command)

    /** 標記一次可復原寫入開始。必須在呼叫執行緒同步呼叫（見 [pendingEdits]）。 */
    private fun beginEdit() {
        pendingEdits.update { it + 1 }
    }

    /** 標記一次可復原寫入結束；**每條路徑都必須走到**（放 finally）。 */
    private fun endEdit() {
        pendingEdits.update { (it - 1).coerceAtLeast(0) }
    }

    /**
     * 包住「寫 DB → 成功後 pushUndo」的 IO 工作，讓 undo 能等到它落定。
     *
     * 只用在**會推 undo 的寫入**：多算會讓 canUndo 在沒有命令時亮起，少算則回到
     * 「按了沒反應」。取消也一定會跑 finally，所以計數不會漏減。
     */
    private fun launchEdit(block: suspend CoroutineScope.() -> Unit): Job {
        beginEdit()
        return viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } finally {
                endEdit()
            }
        }
    }

    /**
     * 等所有飛行中的可復原寫入落定。鎖必配超時（同擦除累積器的紀律）：
     * 寫入卡住也不能讓 undo 永遠不回來。
     */
    private suspend fun awaitPendingEdits() {
        if (withTimeoutOrNull(5_000) { pendingEdits.first { it == 0 } } == null) {
            Log.w("EditorViewModel", "pending edits still in flight after 5s; undoing anyway")
        }
    }

    /**
     * R2：頁面增刪移是結構操作、超出復原範圍——呼叫方在動頁前清棧，
     * 否則舊命令的 pageIndex 已錯位，復原會寫出幽靈資料。
     */
    fun clearUndoStacks() = undoRedo.reset()

    fun onToolSelected(tool: Tool) {
        val previousTool = _selectedTool.value
        _selectedTool.value = tool
        if (previousTool == Tool.LASSO && tool != Tool.LASSO) {
            clearSelection()
        }
        when (tool) {
            Tool.PEN -> {
                _selectedColor.value = penColor
                _strokeWidth.value = penStrokeWidth
            }
            Tool.HIGHLIGHTER -> {
                _selectedColor.value = highlighterColor
                _strokeWidth.value = highlighterStrokeWidth
            }
            else -> {}
        }
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setTool(documentUri, tool)
        }
    }

    /**
     * Called when the stylus button is pressed.
     * Switches to ERASER tool and saves the current tool.
     */
    fun onStylusButtonPressed() {
        val currentTool = _selectedTool.value
        // Only switch if not already in eraser mode
        if (currentTool != Tool.ERASER) {
            toolBeforeStylusButton = currentTool
            // Directly switch to ERASER without saving to preferences
            _selectedTool.value = Tool.ERASER
        }
    }

    /**
     * Called when the stylus button is released.
     * Restores the tool that was active before the button press.
     */
    fun onStylusButtonReleased() {
        val previousTool = toolBeforeStylusButton
        if (previousTool != null) {
            toolBeforeStylusButton = null
            // Restore the previous tool
            onToolSelected(previousTool)
        }
    }

    fun setActivePage(index: Int, prefetch: Boolean = true) {
        _pageIndex.value = index
        // onScrollPage 路徑傳 prefetch=false：排放側已用可視窗預取過，
        // 這裡再查一次是重疊窗口（世代守衛會擋，但白跑一輪 IO）。
        // 冷啟動/點選/增刪頁路徑保持預取（那時排放還沒來）。
        if (prefetch) prefetchPages(index, index)
    }

    /** 鄰頁預渲染快取：可視範圍 ±1 的已查筆跡，給 Workspace item 當 Flow 初始值，
     * 滑入視口第一幀就有墨，不再空白閃一下。版號守衛防亂序覆蓋，視窗外自動丟棄。 */
    data class NeighborPageData(
        val strokes: List<StrokeWithSamples> = emptyList(),
        val texts: List<TextAnnotation> = emptyList(),
        val images: List<ImageAnnotation> = emptyList(),
        /**
         * 本頁還在樂觀層（[_pendingStrokes]）、DB 尚未回報的筆跡 id。
         * 畫布用它在「提筆到落庫」之間把墨當向量畫，不烙進封頂位圖快取——
         * 否則那幾幀是「糊的成品」，落庫後才跳回清晰＝看起來閃一下。
         */
        val pendingIds: Set<String> = emptySet()
    )
    private val _neighborCache = MutableStateFlow<Map<Int, NeighborPageData>>(emptyMap())
    fun cachedNeighbor(page: Int): NeighborPageData? = _neighborCache.value[page]

    /**
     * Page emission fingerprint. Room invalidates by table, so every strokes/texts/images
     * write re-queries pages whose rows didn't change; mapping the whole page again on
     * Main was the re-map storm behind the 工數歷屆 OOM (2026-11-14). Stroke/text writes
     * always bump `version`; images have no version, so they hash id+geometry instead.
     */
    private fun fingerprint(s: List<StrokeWithSamples>, t: List<com.vic.inkflow.data.TextAnnotation>, i: List<com.vic.inkflow.data.ImageAnnotation>, pending: Map<String, StrokeWithSamples>): List<Long> {
        val sFp = s.fold(s.size.toLong()) { acc, it -> acc * 131L + it.stroke.id.hashCode().toLong() * 31L + it.stroke.version.toLong() }
        val tFp = t.fold(t.size.toLong()) { acc, it -> acc * 131L + it.id.hashCode().toLong() * 31L + it.version.toLong() }
        val iFp = i.fold(i.size.toLong()) { acc, it ->
            var x = acc * 131L + it.id.hashCode().toLong()
            x = x * 131 + java.lang.Float.floatToRawIntBits(it.modelX).toLong()
            x = x * 131 + java.lang.Float.floatToRawIntBits(it.modelY).toLong()
            x = x * 131 + java.lang.Float.floatToRawIntBits(it.modelWidth).toLong()
            x = x * 131 + java.lang.Float.floatToRawIntBits(it.modelHeight).toLong()
            x * 131 + java.lang.Float.floatToRawIntBits(it.rotation).toLong()
        }
        val pFp = pending.values.fold(pending.size.toLong()) { acc, it -> acc * 131L + it.stroke.id.hashCode().toLong() * 31L + it.stroke.version.toLong() }
        return listOf(sFp, tFp, iFp, pFp)
    }

    private data class FingerprintedPage(val fp: List<Long>, val data: NeighborPageData)

    /**
     * 各頁常駐熱流：同一頁在捲動中反覆組成/拆掉時不斷線、不重查，
     * 上游在無人訂閱 5 秒後自動停，有人回來即時吐舊值（無空白幀）。
     * 主線程調用（composition / setActivePage），map 增減只在主線程。
     */
    private val pageFlows = mutableMapOf<Int, StateFlow<NeighborPageData>>()
    fun pageDataFlow(page: Int): StateFlow<NeighborPageData> = pageFlows.getOrPut(page) {
        kotlinx.coroutines.flow.combine(
            repos.strokes.getStrokesForPage(documentUri, page),
            repos.texts.getForPage(documentUri, page),
            repos.images.getForPage(documentUri, page),
            // 第四路：樂觀隱藏集的版本號。隱藏集本身是 concurrent set，
            // 這裡不複製、只讀；版本號變一次就重組一次（同一批多個 id 只發一幀）。
            hiddenVersion,
            // 第五路：樂觀筆跡層。少了這一路，提筆到落庫之間這一頁是空的
            //（UI 只有這條流；currentStrokes 那條早已刪除）。
            _pendingStrokes
        ) { s, t, i, hv, pending ->
            val merged = mergePageStrokes(s, pending, page, hiddenIds)
            // DB 一出現同 id 就從樂觀層退場，否則同一筆會被畫兩次
            //（高亮筆＝alpha 疊兩層，提筆瞬間明顯偏暗）。
            // 不能在合併 lambda 裡同步寫 _pendingStrokes（combine 自己也是它的觀察者）——
            // 那會重入式打穿 combine，產生一幀「這筆墨不存在」的排空，
            // 畫面上就是你每筆提筆閃一次的根因。改成 emission 完成後下一拍再清。
            if (merged.resolvedIds.isNotEmpty()) {
                val resolved = merged.resolvedIds
                viewModelScope.launch {
                    _pendingStrokes.value = _pendingStrokes.value - resolved
                }
            }
            val textsF = if (hiddenIds.isEmpty()) t else t.filter { it.id !in hiddenIds }
            val imagesF = if (hiddenIds.isEmpty()) i else i.filter { it.id !in hiddenIds }
            FingerprintedPage(
                fp = fingerprint(s, t, i, pending) + hv.toLong(),
                data = NeighborPageData(
                    strokes = merged.strokes,
                    texts = textsF,
                    images = imagesF,
                    pendingIds = merged.pendingIds
                )
            )
        }
            .distinctUntilChanged { a, b -> a.fp == b.fp }
            .map { it.data }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), cachedNeighbor(page) ?: NeighborPageData())
    }

    private var prefetchGen = 0
    private var prefetchJob: kotlinx.coroutines.Job? = null
    private var lastPrefetchWindow: IntRange? = null

    fun prefetchPages(firstVisible: Int, lastVisible: Int) {
        // 窗口 ±2：慢速拖時，進視口的前一站已查好，快取當初始值第一幀即畫
        val lo = (minOf(firstVisible, lastVisible) - 2).coerceAtLeast(0)
        val hi = maxOf(firstVisible, lastVisible) + 2
        // 熱流只留可視附近 ±3：滑走的頁放掉引用（已組成的 item 手上引用不受影響），記憶體有界
        pageFlows.keys.retainAll { it in lo - 2..hi + 2 }
        val window = lo..hi
        // 視窗沒變就不重查。舊行為是每個捲動幀（collect，非 collectLatest）都 relaunch，
        // 同一批 ±2 頁在 Dispatchers.IO 上排了幾十個完整 @Transaction 點位查詢，
        // 堆積被 PointEntity→Model 裝箱物件灌爆直到 OOM（2026-11-15 所有閃退都同一個 stack）。
        // 內容變更由 Room invalidation flows 傳遞，不靠這裡刷。
        if (window == lastPrefetchWindow) return
        // 視窗變了：取消上一次還沒跑完的預取，只要最新那批。舊的捨棄（gen 守門擋掉寫入）。
        lastPrefetchWindow = window
        prefetchJob?.cancel()
        val gen = ++prefetchGen
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val fresh = window.associateWith { p ->
                NeighborPageData(
                    strokes = repos.strokes.getStrokesForPageSync(documentUri, p),
                    texts = repos.texts.getForPageSync(documentUri, p),
                    images = repos.images.getForPageSync(documentUri, p)
                )
            }
            if (gen == prefetchGen) _neighborCache.value = fresh
            // 影子比對（單一畫布遷移 S2 前哨）：同窗口再跑一次 docY 範圍查，
            // 頁查⊆範圍查才算一致；只記 log，不動行為。等大文件必須零差異；
            // 混合尺寸會有差（stride 逐頁不同），那正是 T4 要收的。
            runCatching {
                val stride = docStride
                for (p in window) {
                    val y0 = p * stride
                    val y1 = (p + 1) * stride
                    val pageIds = fresh[p]?.strokes?.map { it.stroke.id }?.toSet().orEmpty()
                    val rangeIds = repos.strokes.getStrokesForRange(documentUri, y0, y1)
                        .map { it.stroke.id }.toSet()
                    val missing = pageIds - rangeIds
                    val extra = rangeIds - pageIds
                    if (missing.isNotEmpty() || extra.isNotEmpty()) {
                        android.util.Log.w(
                            "DocSpace",
                            "shadow-mismatch page=$p doc=$documentUri " +
                                "missing=${missing.size} extra=${extra.size} " +
                                "missingIds=${missing.take(5)} extraIds=${extra.take(5)}"
                        )
                    }
                }
            }
        }
    }

    fun onColorSelected(color: Color) {
        // 只能切換固定色盤內的顏色，不寫回任何持久層
        if (color !in _palette.value) return
        _selectedColor.value = color
        when (_selectedTool.value) {
            Tool.PEN -> penColor = color
            Tool.HIGHLIGHTER -> highlighterColor = color
            else -> {}
        }
    }

    fun onStrokeWidthChanged(width: Float) {
        _strokeWidth.value = width
        when (_selectedTool.value) {
            Tool.HIGHLIGHTER -> highlighterStrokeWidth = width
            Tool.PEN -> penStrokeWidth = width
            else -> return
        }
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setStrokeWidth(documentUri, _selectedTool.value, width)
        }
    }

    fun onEraserRadiusChanged(radius: Float) {
        _eraserRadius.value = radius.coerceIn(ERASER_RADIUS_MIN, ERASER_RADIUS_MAX)
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepository.setEraserRadius(_eraserRadius.value)
        }
    }

    private fun strokeWidthFor(tool: Tool): Float = when (tool) {
        Tool.HIGHLIGHTER -> highlighterStrokeWidth
        Tool.PEN -> penStrokeWidth
        else -> penStrokeWidth
    }

    /**
     * 一筆手寫按紙界切出的一段（跨頁筆＝多段）。
     *
     * `targetPage` 為 null 表示作用頁（舊行為）。
     */
    data class StrokeSegment(val points: List<StrokePoint>, val targetPage: Int?)

    fun saveStroke(
        points: List<StrokePoint>,
        color: Color,
        tool: Tool = Tool.PEN,
        baseWidth: Float = 5f,
        /** 跨頁筆分段歸屬。null = 作用頁（舊行為）。 */
        targetPage: Int? = null,
        /**
         * 這批點「被收下來時」的畫布像素框架。null = 用全域 canvas（舊行為）。
         * 提筆當下的 canvas 可能已經 relayout 過；拿新框架去正規化舊點，
         * 整筆會按比例偏移（提筆偏移的其中一個成因）。
         */
        frameW: Float? = null,
        frameH: Float? = null
    ): String? = saveStrokes(
        segments = listOf(StrokeSegment(points, targetPage)),
        color = color,
        tool = tool,
        baseWidth = baseWidth,
        frameW = frameW,
        frameH = frameH
    ).firstOrNull()

    /**
     * 落一筆手寫的所有頁段（跨頁筆＝多段），**一個手勢一格 undo**。
     *
     * 為什麼要一次落一批：連貫畫布允許一筆橫跨多頁，舊寫法是每段呼叫一次
     * [saveStroke]，於是跨 3 頁的一筆要按 3 次復原——與「一個手勢一格」衝突。
     * 這裡所有段在同一個交易裡寫完、只推一個 [DrawCommand.AddStrokes]。
     *
     * 回傳與 segments 等長、對齊的 id（未滿兩點的段為 null）。id 在呼叫執行緒
     * 同步產生：提筆交接靠它等資料流出現該筆（見 InkCanvas 的 F3）。
     */
    fun saveStrokes(
        segments: List<StrokeSegment>,
        color: Color,
        tool: Tool = Tool.PEN,
        baseWidth: Float = 5f,
        frameW: Float? = null,
        frameH: Float? = null
    ): List<String?> {
        val cW = frameW?.takeIf { it > 0f } ?: canvasW
        val cH = frameH?.takeIf { it > 0f } ?: canvasH

        // Normalize immediately on the caller thread so the just-finished stroke can move
        // from the active layer to the pending layer without a visible gap on stylus lift.
        val zoom = _docZoom.value
        val ids = ArrayList<String?>(segments.size)
        val saved = ArrayList<StrokeWithSamples>(segments.size)
        segments.forEach { seg ->
            val points = seg.points
            if (points.size < 2) {
                ids += null
                return@forEach
            }
            val strokeId = UUID.randomUUID().toString()
            val normalizedStroke = normalizeStrokePoints(points, cW, cH, modelWidth, modelHeight, zoom)
            val normalizedPoints = normalizedStroke.points
            val widthScaleX = normalizedStroke.widthScale
            val path = EnvelopeUtils.generateEnvelopePath(normalizedPoints)
            val bounds = path.getBounds()
            // S1 雙寫：頁空間照舊，docY 錨點同步存（S2 才讀）。
            val strokePage = seg.targetPage ?: pageIndex.value
            val stroke = Stroke(
                id = strokeId,
                documentUri = documentUri,
                pageIndex = strokePage,
                docY = strokePage * docStride + bounds.top,
                color = color.toArgb(),
                // Store the user-selected base width (normalized to model space) so PDF export
                // uses the correct line thickness rather than the velocity-derived per-point width.
                // 寬度同上用 zoom=1 基準。
                strokeWidth = baseWidth * widthScaleX,
                boundsLeft = bounds.left,
                boundsTop = bounds.top,
                boundsRight = bounds.right,
                boundsBottom = bounds.bottom,
                isHighlighter = tool == Tool.HIGHLIGHTER
            )
            val pointEntities = normalizedPoints.map {
                Point(strokeId = strokeId, x = it.x, y = it.y, width = it.width)
            }
            // 存檔護欄（release 也可見，不是 Log.d——優化版 release 會把 Log.d/Log.v 拿掉，
            // 之前那行法醫線在平板上根本看不到）。這行是「提筆偏移」的判定線：
            // 落點＝手指位置 ×(繪製當下 size.width / 這裡的 canvas)，比值≠1 就是整筆等比偏移。
            // over＝正規化後超出紙面的量（用錯框架時會整片越界，只是筆寬造成的貼邊不算）。
            val firstPt = normalizedPoints.first()
            val lastPt = normalizedPoints.last()
            // WIDE 法醫線：筆寬剖面（min/avg/max 與最大相鄰跳動）。
            // 用來分辨「跳粗跳細」是壓力路徑的逐點震盪（竹節）還是交接/渲染層的問題。
            val widths = points.map { it.width }
            val wMin = widths.minOrNull() ?: 0f
            val wMax = widths.maxOrNull() ?: 0f
            val wAvg = widths.average().toFloat()
            val wMed = widths.sorted().let { it[it.size / 2] }
            val maxJump = widths.zipWithNext()
                .maxOfOrNull { (a, b) -> kotlin.math.abs(a - b) }
                ?: 0f
            android.util.Log.w(
                "InkFlowDiag",
                "WIDE id=${strokeId.take(8)} n=${points.size} base=${"%.2f".format(baseWidth)} " +
                    "z=${"%.2f".format(zoom)} sw=${"%.2f".format(wAvg * zoom)} " +
                    "min=${"%.2f".format(wMin)} avg=${"%.2f".format(wAvg)} med=${"%.2f".format(wMed)} " +
                    "max=${"%.2f".format(wMax)} jump=${"%.2f".format(maxJump)} " +
                    "jumpRatio=${"%.2f".format(maxJump / baseWidth.coerceAtLeast(0.01f))}"
            )
            val overX = maxOf(-bounds.left, bounds.right - modelWidth, 0f)
            val overY = maxOf(-bounds.top, bounds.bottom - modelHeight, 0f)
            android.util.Log.w(
                "InkFlowDiag",
                "SAVE id=${strokeId.take(8)} n=${normalizedPoints.size} " +
                    "canvas=${cW.toInt()}x${cH.toInt()} " +
                    "frame=${if (frameW != null && frameH != null) "gesture" else "live"} " +
                    "model=${modelWidth.toInt()}x${modelHeight.toInt()} " +
                    "zoom=$zoom page=$strokePage " +
                    "px=[${points.first().x.toInt()},${points.first().y.toInt()}" +
                    "..${points.last().x.toInt()},${points.last().y.toInt()}] " +
                    "model=[${firstPt.x.toInt()},${firstPt.y.toInt()}" +
                    "..${lastPt.x.toInt()},${lastPt.y.toInt()}] " +
                    "bounds=[${bounds.left.toInt()},${bounds.top.toInt()}," +
                    "${bounds.right.toInt()},${bounds.bottom.toInt()}] " +
                    "over=[${overX.toInt()},${overY.toInt()}]"
            )
            ids += strokeId
            saved += StrokeWithSamples(stroke, pointEntities)
        }
        if (saved.isEmpty()) return ids

        // 樂觀層一次收全部段：逐段更新會讓中間那一幀只看到部分段（跨頁筆閃一下）。
        _pendingStrokes.value = _pendingStrokes.value + saved.associateBy { it.stroke.id }

        val savedIds = saved.map { it.stroke.id }
        launchEdit {
            try {
                repos.transaction {
                    saved.forEach { swp ->
                        repos.strokes.insertStroke(swp.stroke)
                        repos.strokes.insertPoints(swp.points)
                    }
                }
            } catch (e: CancellationException) {
                withContext(Dispatchers.Main) { _pendingStrokes.value = _pendingStrokes.value - savedIds }
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { _pendingStrokes.value = _pendingStrokes.value - savedIds }
                Log.e("EditorViewModel", "Failed to persist stroke batch ${savedIds.map { it.take(8) }}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) {
                // 單段維持舊命令型別（既有路徑與測試不受影響）；多段＝跨頁筆合成一格。
                if (saved.size == 1) pushUndo(DrawCommand.AddStroke(saved.first()))
                else pushUndo(DrawCommand.AddStrokes(saved))
            }
        }
        // F3：回傳 id 供提筆交接（呼叫方等資料流出現該 id 才清活路徑，不再按幀猜）。
        return ids
    }

    /** 手勢被系統取消/縮放丟棄時清掉本手勢累積的命中，避免污染下次手勢。 */
    fun clearEraseHitPending() { eraseHitPending.set(false) }

    // ── R1 手勢級合併：單次擦除手勢內只刪不記，結尾一次記一格 ──────────────
    /**
     * 一次擦除手勢的累積器（每個手勢一個物件）。
     *
     * 為什麼不是共享 MutableList＋begin 清空：手勢結算要等背景墓碑，等待期間使用者
     * 可能已經開始下一個手勢；共享 list 會被下一個 begin 清掉，上一手勢尚未 append
     * 的戰果就靜默消失。批次在呼叫當下（Main）捕獲自己的 acc，結算只等這一個。
     */
    private class EraseGestureAccumulator(val undoGeneration: Int) {
        val strokes = mutableListOf<StrokeWithSamples>()
        val texts = mutableListOf<TextAnnotation>()
        private val pending = java.util.concurrent.atomic.AtomicInteger(0)
        private val idle = MutableStateFlow(true)

        fun beginBatch() {
            pending.incrementAndGet()
            idle.value = false
        }

        fun endBatch() {
            if (pending.decrementAndGet() == 0) idle.value = true
        }

        /** 等這個手勢的所有批次（含背景墓碑）落定。鎖必配超時。 */
        suspend fun awaitIdle() {
            if (withTimeoutOrNull(5_000) { idle.first { it } } == null) {
                android.util.Log.w("EditorViewModel", "erase batches still in flight after 5s; snapshotting anyway")
            }
        }
    }

    @Volatile
    private var eraseAccumulator: EraseGestureAccumulator? = null

    /**
     * 樂觀隱藏：使用者可見的刪除先從畫面拿掉，DB 慢慢跟上。
     *
     * 為什麼需要：刪除的可見回饋鏈是「DB 交易 → Room 失效 → Flow 重發 →
     * combine 重組 → InkCanvas 重繪」，每一批擦除都要走完整趟，手指等的是整條鏈。
     * 這裡只管「畫面」，不管「真相」：pageDataFlow 把這集合裡的 id 濾掉，
     * InkCanvas 下一幀就看不見，DB 交易在 IO 線程慢慢落。
     *
     * 正確性靠三條不變式：
     *  1. id 永不重用（UUID），跨文件也不會撞 —— 隱藏集不會誤傷別的列。
     *  2. undo 恢復同 id 前必先 showIds（否則復活的墨永遠隱形）。
     *  3. 刪除提交後不清集合（不清＝留在裡面無害；清了＝Flow 還沒重發時閃回一幀）。
     * 用 ConcurrentHashMap 的 set ＋ 版本號，而不是每批複製整個 Set：連續快擦時
     * 集合可能有上萬個 id，每 24ms 複製一次只會把剛修掉的延遲從 DB 搬回 CPU。
     */
    private val hiddenIds: MutableSet<String> = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )
    private val hiddenVersion = MutableStateFlow(0L)

    /** 從畫面拿掉（刪除／redo 刪除時先呼叫，DB 隨後跟上）。執行緒安全，隨處可呼叫。 */
    internal fun hideIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        var changed = false
        for (id in ids) if (hiddenIds.add(id)) changed = true
        if (changed) hiddenVersion.update { it + 1 }
    }

    /** 放回畫面（undo 恢復時先呼叫，DB 隨後跟上）。 */
    internal fun showIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        var changed = false
        for (id in ids) if (hiddenIds.remove(id)) changed = true
        if (changed) hiddenVersion.update { it + 1 }
    }

    /** 擦除手勢起手呼叫（InkCanvas 橡皮擦接管處）。 */
    fun beginEraseGesture() {
        eraseAccumulator = EraseGestureAccumulator(undoRedo.generation)
    }

    /** 擦除手勢正常結束呼叫：等同手勢所有 async 寫入落定後，有戰果則合併推一格，否則不留痕。 */
    fun endEraseGesture() {
        val acc = eraseAccumulator ?: return
        eraseAccumulator = null
        finishEraseGesture(acc)
    }

    /**
     * 擦除手勢被取消/縮放丟棄呼叫。
     *
     * 舊語義是「累積作廢，不留復原格」——但飛行中的批次墓碑可能已經提交了，
     * 作廢等於靜默丟失（跟 latch 丟失同一條：DB 動了、undo 裡沒有）。既然攔不住
     * 已提交的寫入，唯一正確的是跟 endEraseGesture 一樣結算：有戰果就記一格。
     * 「取消」只決定手勢本身不繼續，不決定已發生的刪除要不要負責。
     */
    fun discardEraseGesture() {
        // 丟棄＝這一手勢沒有 final 會消費切筆旗標，先清掉避免污染下一次手勢。
        eraseHitPending.set(false)
        val acc = eraseAccumulator ?: return
        eraseAccumulator = null
        finishEraseGesture(acc)
    }

    /**
     * 結算單一手勢：等「這個 acc 的」批次全部落盤才快照。
     *
     * 關鍵是 acc 已經從欄位卸下：使用者可以立刻開始下一個手勢（新的 acc），
     * 這裡的 append 不會被清掉，也不會把下一手勢的命中算進這一格 undo。
     */
    private fun finishEraseGesture(acc: EraseGestureAccumulator) {
        beginEdit()
        viewModelScope.launch(Dispatchers.Default) {
            try {
                acc.awaitIdle()
                // 等待期間可能發生結構操作（增刪移頁）→ 棧已清，這一格 pageIndex 已錯位。
                // 跟 clearUndoStacks 的語意一致：結構操作後不接受舊手勢的 undo。
                if (!undoRedo.isCurrentGeneration(acc.undoGeneration)) {
                    android.util.Log.w("EditorViewModel", "erase gesture outlived clearUndoStacks; undo step dropped")
                    return@launch
                }
                val (strokes, texts) = withContext(Dispatchers.Main) {
                    // 去重防禦：同一筆若被兩批都命中（Flow 尚未重發），累積器裡也只留一份。
                    val s = acc.strokes.distinctBy { it.stroke.id }
                    val t = acc.texts.distinctBy { it.id }
                    acc.strokes.clear()
                    acc.texts.clear()
                    s to t
                }
                if (strokes.isNotEmpty() || texts.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        pushUndo(DrawCommand.EraseGesture(strokes, texts))
                    }
                }
            } finally {
                endEdit()
            }
        }
    }

    /**
     * F1 進行中預覽共享：src 紙切好＋轉頁內的點段（寬已 ×docZoom，與提交同管線）；
     * 鄰頁按自己窗口畫，不管提交。src 紙走直接路徑（segments 內不含 src 頁）。
     * 結束/取消/提交即 publish(null)。
     */
    data class InFlightPreview(
        val tool: Tool,
        val segments: Map<Int, List<com.vic.inkflow.util.StrokePoint>>,
        val colorArgb: Int
    )
    private val _inFlightPreview = MutableStateFlow<InFlightPreview?>(null)
    val inFlightPreview: StateFlow<InFlightPreview?> = _inFlightPreview.asStateFlow()
    fun publishInFlight(p: InFlightPreview?) {
        _inFlightPreview.value = p
    }

    fun deleteStrokesIntersecting(
        eraserPointsCanvas: List<Offset>,
        switchToPenAfterEraseHit: Boolean = false,
        // 同一擦除手勢的中途命中是否計入切筆判定。quick-swipe（畫筆手勢兼職擦除）
        // 傳 false：它本來就是筆，不參與切筆，否則舊旗標會污染下一次真正的擦除手勢。
        markEraseHit: Boolean = true,
        /** 橡皮擦所在紙。null = 作用頁（舊行為）；全活頁下 InkCanvas 傳自己。 */
        page: Int? = null,
        /**
         * R1：true = 命中只進手勢累積器、不推復原格（結尾由 endEraseGesture 一次記）。
         * 「一個擦除手勢一格 undo」的唯一入口：橡皮擦與快滑擦除都傳 true
         *（快滑的門在手勢中途觸發那一刻才開，見 ui/InkCanvas.kt 的 eraseGestureBegan）。
         * false 只留給「手勢結束才刪一次、本來就一格」的形狀工具快滑。
         */
        accumulateToGesture: Boolean = false
    ) {
        val cW = canvasW
        val cH = canvasH
        val targetPage = page ?: pageIndex.value
        // 主線程一次快照：熱流建流（動 map）+ 讀值都在這裡，協程內只用快照
        val targetData = pageDataFlow(targetPage).value
        // Pass the snapshot of eraser points to the coroutine
        val pointsCopy = eraserPointsCanvas.toList()

        // 手勢累積器在「呼叫當下」捕獲（Main 序列）：之後就算使用者立刻放開、
        // end 卸下欄位，這批仍會 append 到正確的那一格 undo。
        val gestureAcc = if (accumulateToGesture) eraseAccumulator else null
        gestureAcc?.beginBatch()
        // 非手勢路徑會在成功後直接推 undo 格 → 註冊到 pendingEdits，undo 才等得到。
        // 手勢路徑由 finishEraseGesture 註冊（那裡才推格子）。
        val tracksUndo = gestureAcc == null
        if (tracksUndo) beginEdit()
        viewModelScope.launch(Dispatchers.Default) {
            try {
                // ── 快路徑：命中＋樂觀隱藏，絕不碰 DB ──────────────────────────
                // 舊碼把 tombstone（UPDATE＋DELETE points＋fsync）包在同一把鎖裡，
                // 下一批擦除因此排在磁碟後面——連續快擦時畫面會落後手指。
                // 現在鎖只保護「命中＋隱藏」這個毫秒級區段，DB 在鎖外背景完成。
                val hits = eraserMutex.withLock {
                    // 已被前一批隱藏的筆不再命中：省一次 fsync，也不會產生重複 undo。
                    val visibleStrokes = if (hiddenIds.isEmpty()) targetData.strokes
                        else targetData.strokes.filter { it.stroke.id !in hiddenIds }
                    val visibleTexts = if (hiddenIds.isEmpty()) targetData.texts
                        else targetData.texts.filter { it.id !in hiddenIds }

                    // Scale eraser points from canvas-pixel space to model space before comparing.
                    val scaleX = DocTransform.invScaleXUnchecked(cW, modelWidth)
                    val scaleY = DocTransform.invScaleYUnchecked(cH, modelHeight)
                    val modelEraserPoints = pointsCopy.map { Offset(it.x * scaleX, it.y * scaleY) }
                    val intersectingStrokes = IntersectionUtils.findIntersectingStrokes(
                        eraserPoints = modelEraserPoints,
                        strokes = visibleStrokes,
                        eraserRadius = _eraserRadius.value
                    )

                    // Also erase text annotations whose box the path actually touches.
                    val hitTexts = visibleTexts.filter { ann ->
                        // 與套索／選取框共用同一個估算框（全形感知、多行、boxWidth）；
                        // 舊碼自己算 charCount×0.6，中文永遠窄一截，右半邊擦不到。
                        val b = textEstimatedBounds(ann)
                        // 逐段判相交，不用整條路徑的 bbox：斜線的 bbox 會誤擦路徑兩側的字。
                        IntersectionUtils.polylineIntersectsRect(
                            points = modelEraserPoints,
                            rectLeft = b.left,
                            rectTop = b.top,
                            rectRight = b.right,
                            rectBottom = b.bottom,
                            radius = _eraserRadius.value
                        )
                    }

                    // 樂觀隱藏先行：畫面下一幀就不見，不等 DB 交易＋Flow 重發整條鏈。
                    if (intersectingStrokes.isNotEmpty()) hideIds(intersectingStrokes.map { it.stroke.id })
                    if (hitTexts.isNotEmpty()) hideIds(hitTexts.map { it.id })
                    EraseHits(intersectingStrokes, hitTexts)
                }

                if (hits.strokes.isEmpty() && hits.texts.isEmpty()) {
                    // 沒有新命中也要消費切筆旗標：稍早的 live 命中可能已立旗，
                    // 而 final 是唯一會消費它的地方（否則舊旗標污染下次手勢）。
                    maybeSwitchToPenAfterErase(switchToPenAfterEraseHit)
                    return@launch
                }

                val strokeIds = hits.strokes.map { it.stroke.id }
                val textIds = hits.texts.map { it.id }

                // ── 慢路徑：背景墓碑；筆跡＋文字同一個交易，不會只擦半套 ────────
                try {
                    withContext(Dispatchers.IO) {
                        // 走墓碑而非硬刪除：橡皮擦刪掉的是使用者看得到的筆跡，平板與桌面
                        // 各自獨立工作時，桌面端可能同時在改同一筆。留墓碑讓
                        // 「刪除 vs 修改」有狀態可比（§15.4 修改勝），硬刪除則會讓對端
                        // 無從得知這裡曾經刪過東西。
                        repos.transaction {
                            if (strokeIds.isNotEmpty()) repos.strokes.tombstoneStrokesByIds(strokeIds)
                            if (textIds.isNotEmpty()) repos.texts.tombstoneByIds(textIds)
                        }
                    }
                } catch (e: CancellationException) {
                    // 取消也要收畫面：否則這筆 DB 還在、畫面本 session 永久隱形。
                    showIds(strokeIds)
                    showIds(textIds)
                    throw e
                } catch (e: Exception) {
                    // 寫失敗回滾：DB 裡還在、畫面沒了的話，這批墨連重擦都擦不到
                    //（命中讀的是過濾後流）。放回來讓使用者重試。
                    // 之前這裡無 catch：異常會一路炸掉整個 viewModelScope。
                    showIds(strokeIds)
                    showIds(textIds)
                    // 寫失敗就沒有戰果，清掉可能來自更早批次的旗標，避免誤切筆。
                    if (switchToPenAfterEraseHit) eraseHitPending.set(false)
                    android.util.Log.e("EditorViewModel", "erase tombstone failed, unhidden", e)
                    return@launch
                }

                // 只有真的落盤成功才進 undo 累積器：寫失敗卻先記 undo，之後
                // undo→redo 會把從沒刪過的筆寫墓碑（幽靈刪除＝真的刪資料）。
                withContext(Dispatchers.Main) {
                    if (gestureAcc != null) {
                        // 無條件累積：這個手勢的結算會等 acc.pending 歸零，
                        // 所有 append 都保證在快照之前跑完。
                        gestureAcc.strokes += hits.strokes
                        gestureAcc.texts += hits.texts
                    } else {
                        if (hits.strokes.isNotEmpty()) {
                            pushUndo(DrawCommand.RemoveStrokes(hits.strokes))
                        }
                        // 非手勢路徑（形狀工具快滑）本來就是一次一格，逐字記。
                        hits.texts.forEach { pushUndo(DrawCommand.RemoveTextAnnotation(it)) }
                    }
                    // 手勢級累積：本次命中記旗（quick-swipe 不記，避免污染下次手勢）
                    if (markEraseHit) eraseHitPending.set(true)
                    maybeSwitchToPenAfterErase(switchToPenAfterEraseHit)
                }
            } finally {
                gestureAcc?.endBatch()
                if (tracksUndo) endEdit()
            }
        }
    }

    /** 一次擦除批次命中的墨＋字（快路徑結果，供背景墓碑使用）。 */
    private data class EraseHits(
        val strokes: List<StrokeWithSamples>,
        val texts: List<TextAnnotation>
    )

    /**
     * 手勢結尾的切筆判定：只有「本手勢曾有成功命中」且設定開啟才切回筆。
     * 旗標消費一次即清；quick-swipe 傳 false 直接不參與（不污染下一次手勢）。
     */
    private suspend fun maybeSwitchToPenAfterErase(switchToPenAfterEraseHit: Boolean) {
        if (!switchToPenAfterEraseHit || !_autoSwitchToPenAfterErase.value) return
        val hit = eraseHitPending.getAndSet(false)
        if (!hit) return
        withContext(Dispatchers.Main) {
            // Do not override temporary stylus-button eraser state.
            if (_selectedTool.value == Tool.ERASER && toolBeforeStylusButton == null) {
                onToolSelected(Tool.PEN)
            }
        }
    }

    /**
     * 跨頁擦除：src 紙 canvas 座標的擦除點按紙界切分到各頁，分頁刪
     * （墨＋字都由單頁版處理）。undo 按有命中的頁各記一筆；
     * 切筆旗累積照傳，換筆判定只在最後一段跑一次（與單頁版同語義）。
     */
    fun deleteStrokesIntersectingAcrossPages(
        eraserPointsCanvas: List<Offset>,
        srcPage: Int,
        canvasH: Float,
        gapPx: Float,
        pageCount: Int,
        markEraseHit: Boolean = true,
        switchToPenAfterEraseHit: Boolean = false,
        /** R1：見 [deleteStrokesIntersecting]——橡皮擦與快滑擦除都傳 true（結尾合併一格）。 */
        accumulateToGesture: Boolean = false,
    ) {
        val segs = com.vic.inkflow.util.DocLayout.splitByPage(
            items = eraserPointsCanvas,
            yOf = { it.y },
            canvasH = canvasH,
            gapPx = gapPx,
            srcPage = srcPage,
            pageCount = pageCount,
            local = { p, ly -> Offset(p.x, ly) }
        ).filter { it.second.size >= 2 }
        // 全是單點碎段（極端）：退回本頁整筆，保證 tap 可擦。
        if (segs.isEmpty()) {
            deleteStrokesIntersecting(
                eraserPointsCanvas = eraserPointsCanvas,
                switchToPenAfterEraseHit = switchToPenAfterEraseHit,
                markEraseHit = markEraseHit,
                page = srcPage,
                accumulateToGesture = accumulateToGesture
            )
            return
        }
        segs.forEachIndexed { si, (pg, pts) ->
            deleteStrokesIntersecting(
                eraserPointsCanvas = pts,
                switchToPenAfterEraseHit = si == segs.lastIndex && switchToPenAfterEraseHit,
                markEraseHit = markEraseHit,
                page = pg,
                accumulateToGesture = accumulateToGesture
            )
        }
    }

    /** Save a geometric shape (RECT / CIRCLE / LINE / ARROW) as a Stroke. */
    fun saveShape(
        startPoint: Offset,
        endPoint: Offset,
        color: Color,
        strokeWidth: Float,
        targetPage: Int? = null
    ) {
        val cW = canvasW
        val cH = canvasH
        val shapeType = _selectedShapeSubType.value.name
        launchEdit {
            val strokeId = UUID.randomUUID().toString()
            val scaleX = DocTransform.invScaleXUnchecked(cW, modelWidth)
            val scaleY = DocTransform.invScaleYUnchecked(cH, modelHeight)
            // 寬度用 zoom=1 基準歸一（× docZoom 還原），座標映射不動。
            val shapeWidthScale = scaleX * _docZoom.value.coerceAtLeast(0.1f)
            val p0 = Offset(startPoint.x * scaleX, startPoint.y * scaleY)
            val p1 = Offset(endPoint.x * scaleX, endPoint.y * scaleY)
            // S1 雙寫：頁空間照舊，docY 錨點同步存。
            val shapePage = targetPage ?: pageIndex.value
            val shapeEntityTop = minOf(p0.y, p1.y)
            val stroke = Stroke(
                id = strokeId,
                documentUri = documentUri,
                pageIndex = shapePage,
                docY = shapePage * modelHeight.coerceAtLeast(1f) + shapeEntityTop,
                color = color.toArgb(),
                strokeWidth = strokeWidth * shapeWidthScale,
                boundsLeft = minOf(p0.x, p1.x),
                boundsTop = shapeEntityTop,
                boundsRight = maxOf(p0.x, p1.x),
                boundsBottom = maxOf(p0.y, p1.y),
                isHighlighter = false,
                shapeType = shapeType
            )
            val pointEntities = listOf(
                Point(strokeId = strokeId, x = p0.x, y = p0.y),
                Point(strokeId = strokeId, x = p1.x, y = p1.y)
            )
            try {
                repos.transaction {
                    repos.strokes.insertStroke(stroke)
                    repos.strokes.insertPoints(pointEntities)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 沒落庫就不記 undo 格：否則 undo 會去刪一筆不存在的資料。
                Log.e("EditorViewModel", "Failed to persist shape $strokeId", e)
                return@launchEdit
            }
            val command = DrawCommand.AddStroke(StrokeWithSamples(stroke, pointEntities))
            withContext(Dispatchers.Main) { pushUndo(command) }
        }
    }

    fun addTextAnnotation(
        text: String,
        canvasX: Float,
        canvasY: Float,
        fontSize: Float,
        color: Color,
        isStamp: Boolean = false,
        /** 落點紙。null = 作用頁（舊行為）；全活頁下 InkCanvas 傳自己。 */
        targetPage: Int? = null
    ) {
        if (text.isBlank()) return
        val textPage = targetPage ?: pageIndex.value
        val textModelY = canvasY * DocTransform.invScaleYUnchecked(canvasH, modelHeight)
        val textModelX = canvasX * DocTransform.invScaleXUnchecked(canvasW, modelWidth)
        // 文字框化：預設框寬＝落點到右邊距，超過就折行（見 ui/TextWrapping.kt）。
        val textBoxWidth = (modelWidth - textModelX - TEXT_BOX_DEFAULT_MARGIN)
            .coerceAtLeast(TEXT_BOX_MIN_WIDTH)
        val ann = TextAnnotation(
            id = UUID.randomUUID().toString(),
            documentUri = documentUri,
            pageIndex = textPage,
            // S1 雙寫：docY 錨點同步存。
            docY = textPage * docStride + textModelY,
            text = text,
            modelX = textModelX,
            modelY = textModelY,
            fontSize = fontSize * DocTransform.invScaleXUnchecked(canvasW, modelWidth),
            colorArgb = color.toArgb(),
            isStamp = isStamp,
            // 圖章（超大 emoji）不進文字框：折行會把它拆成好幾行。
            boxWidth = if (isStamp) null else textBoxWidth
        )
        launchEdit {
            try {
                repos.texts.insert(ann)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 沒落庫就不記 undo 格：否則 undo 刪不到東西、redo 又插一筆幽靈。
                Log.e("EditorViewModel", "Failed to persist text ${ann.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.AddTextAnnotation(ann)) }
        }
    }

    /** M3：引入文字寫入 — 直接給 model 座標與目標頁（排版引擎已算好，不經 canvas 換算）。 */
    fun insertImportedText(
        docUri: String,
        targetPage: Int,
        text: String,
        modelX: Float,
        modelY: Float,
        fontSize: Float,
        /**
         * 同一批 AI 匯入的文字流 id（null = 獨立文字框）。
         *
         * 有值時這些格子會自動重排：改一段、下面的跟著推開／拉回。null 就完全是舊行為。
         */
        flowId: String? = null
    ) {
        if (text.isBlank()) return
        // 框寬＝AI 排版的內容寬（同一支 aiTextContentWidth）。有了它，AI 文字就是一般文字框：
        // 折行交給渲染器、可以改寬、可以對齊。存的是**原文**（不是折好的行），
        // 所以拉寬／縮窄時會真的重新排版。
        val boxWidth = aiTextContentWidth(modelWidth)
        val ann = TextAnnotation(
            id = UUID.randomUUID().toString(),
            documentUri = docUri,
            pageIndex = targetPage,
            // S1 雙寫：docY 錨點同步存（他 AI 的 M3 寫入路徑一併帶上）。
            docY = targetPage * docStride + modelY,
            text = text,
            modelX = modelX,
            modelY = modelY,
            fontSize = fontSize,
            boxWidth = boxWidth,
            flowId = flowId
        )
        launchEdit {
            try {
                repos.texts.insert(ann)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 沒落庫就不記 undo 格：否則 undo 刪不到東西、redo 又插一筆幽靈。
                Log.e("EditorViewModel", "Failed to persist text ${ann.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.AddTextAnnotation(ann)) }
        }
    }

    /** M5：引入數學圖寫入 — KaTeX 渲染 PNG 直接給 model 矩形與目標頁。 */
    fun insertImportedImage(docUri: String, targetPage: Int, fileUri: String, modelX: Float, modelY: Float, modelW: Float, modelH: Float) {
        if (modelW <= 0f || modelH <= 0f) return
        val ann = ImageAnnotation(
            id = UUID.randomUUID().toString(),
            documentUri = docUri,
            pageIndex = targetPage,
            // S1 雙寫：docY 錨點同步存。
            docY = targetPage * docStride + modelY,
            uri = fileUri,
            modelX = modelX,
            modelY = modelY,
            modelWidth = modelW,
            modelHeight = modelH
        )
        launchEdit {
            try {
                repos.images.insert(ann)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image ${ann.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.AddImageAnnotation(ann)) }
        }
    }

    // ── 文字流（Word 式自動排版）────────────────────────────────────────────
    //
    // 同一個 flowId 的格子是一份「會自己排版的文字」：改一格（文字／字級／框寬），
    // 下面幾格照原本的間距重新落位；改短時往上拉，不留洞。實作在
    // `:shared` 的 reflowTextFlowY（純函數、有單測），行高由 androidFlowLineMetrics
    // 注入——那顆字體必須與畫布同一顆（DEFAULT_BOLD），否則誤差會一格一格累積。

    /** 一條流這次要動的格子：改動前 → 改動後（同一格 undo 全撤）。 */
    private data class TextFlowReflow(
        val originals: List<TextAnnotation>,
        val updated: List<TextAnnotation>
    )

    /** 把一格的基線搬到 [y]，順手把 S1 的 docY 一起算（只寫不讀，但漏寫會失同步）。 */
    private fun shiftTextTo(ann: TextAnnotation, y: Float): TextAnnotation =
        ann.copy(modelY = y, docY = ann.pageIndex * docStride + y)

    /** 同一頁上屬於 [flowId] 的可排版格子，由上而下。 */
    private fun flowMembersOf(pageTexts: List<TextAnnotation>, flowId: String): List<TextAnnotation> =
        pageTexts
            .filter { it.flowId == flowId && !it.isStamp && (it.boxWidth ?: 0f) > 0f }
            .sortedWith(compareBy({ it.modelY }, { it.id }))

    private fun flowBoxOf(ann: TextAnnotation): TextFlowBox =
        TextFlowBox(
            id = ann.id,
            text = ann.text,
            fontSize = ann.fontSize,
            boxWidth = ann.boxWidth ?: 0f,
            modelY = ann.modelY
        )

    /**
     * 算出「[edited] 改了之後，同一條流每一格應該落在哪裡」。
     *
     * 回傳 null = 這不是一條流（沒有 flowId、或同一頁只有一格）→ 呼叫端照舊只寫自己。
     * 讀頁面在 IO 執行緒；失敗就當作沒有流（寧可維持舊行為，也不要讓一次編輯整個失敗）。
     */
    private suspend fun planFlowReflow(edited: TextAnnotation): TextFlowReflow? {
        val flowId = edited.flowId ?: return null
        val pageTexts = try {
            repos.texts.getForPageSync(documentUri, edited.pageIndex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("EditorViewModel", "flow reflow: cannot read page texts", e)
            return null
        }
        val members = flowMembersOf(pageTexts, flowId)
        if (members.size < 2 || members.none { it.id == edited.id }) return null
        val currentBoxes = members.map(::flowBoxOf)
        val updatedBoxes = members.map { if (it.id == edited.id) flowBoxOf(edited) else flowBoxOf(it) }
        val newY = reflowTextFlowY(currentBoxes, updatedBoxes, ::androidFlowLineMetrics)
        val originals = ArrayList<TextAnnotation>()
        val updated = ArrayList<TextAnnotation>()
        members.forEachIndexed { i, ann ->
            val isEdited = ann.id == edited.id
            if (isEdited || kotlin.math.abs(ann.modelY - newY[i]) > 0.01f) {
                originals.add(ann)
                updated.add(shiftTextTo(if (isEdited) edited else ann, newY[i]))
            }
        }
        return TextFlowReflow(originals, updated)
    }

    /**
     * 刪掉流的一格之後，把下面的格子收回來（含「被刪那格與下一格之間的間距」）。
     *
     * 必須在寫墓碑**之前**呼叫：墓碑後 `getForPageSync` 就看不到那一列，量不到它原本佔的高度。
     */
    private suspend fun planFlowCollapse(removed: TextAnnotation): TextFlowReflow? {
        val flowId = removed.flowId ?: return null
        val pageTexts = try {
            repos.texts.getForPageSync(documentUri, removed.pageIndex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("EditorViewModel", "flow collapse: cannot read page texts", e)
            return null
        }
        val members = flowMembersOf(pageTexts, flowId)
        if (members.size < 2 || members.none { it.id == removed.id }) return null
        val kept = members.filter { it.id != removed.id }
        val newY = reflowTextFlowY(
            current = members.map(::flowBoxOf),
            updated = kept.map(::flowBoxOf),
            metricsOf = ::androidFlowLineMetrics,
            // kept 是 members 去掉一格 → 索引會跳號，間距要對回原本的鄰居。
            sourceIndex = { i -> members.indexOfFirst { it.id == kept[i].id } }
        )
        val originals = ArrayList<TextAnnotation>()
        val updated = ArrayList<TextAnnotation>()
        kept.forEachIndexed { i, ann ->
            if (kotlin.math.abs(ann.modelY - newY[i]) > 0.01f) {
                originals.add(ann)
                updated.add(shiftTextTo(ann, newY[i]))
            }
        }
        if (updated.isEmpty()) return null
        return TextFlowReflow(originals, updated)
    }

    fun commitTextAnnotationContent(id: String, newText: String) {
        val old = findTextAnnotation(id) ?: return
        if (old.text == newText || newText.isBlank()) return
        val updated = old.copy(text = newText)
        launchEdit {
            val flow = try {
                val planned = planFlowReflow(updated)
                if (planned == null) {
                    repos.texts.updateAndBump(updated)
                } else {
                    repos.transaction { planned.updated.forEach { repos.texts.updateAndBump(it) } }
                }
                planned
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist text edit ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) {
                pushUndo(
                    if (flow == null) DrawCommand.EditTextAnnotation(old, updated)
                    else DrawCommand.TextFlowEdit(flow.originals, flow.updated)
                )
            }
        }
    }
    fun deleteTextAnnotation(id: String) {
        val ann = findTextAnnotation(id) ?: return
        hideIds(listOf(id))
        launchEdit {
            try {
                // 先量收合（要在墓碑之前，見 planFlowCollapse），再寫墓碑。
                val collapse = planFlowCollapse(ann)
                // 走墓碑而非硬刪除：同筆跡刪除的理由（§15.4）。
                repos.texts.tombstoneByIds(listOf(id))
                if (collapse != null) {
                    repos.transaction { collapse.updated.forEach { repos.texts.updateAndBump(it) } }
                }
                withContext(Dispatchers.Main) {
                    pushUndo(
                        if (collapse == null) DrawCommand.RemoveTextAnnotation(ann)
                        else DrawCommand.TextFlowDelete(ann, collapse.originals, collapse.updated)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 失敗不記 undo（沒刪掉的東西不需要恢復格），只放回畫面。
                showIds(listOf(id))
                android.util.Log.e("EditorViewModel", "deleteText failed, unhidden", e)
            }
        }
    }

    /**
     * 拖曳移動。文字流的成員是**整條一起搬**（Word 裡拖一個段落不會只有那一行跑掉），
     * 位移夾在紙面內；獨立文字框走原本的單顆行為。
     */
    fun commitTextAnnotationMove(id: String, canvasDeltaX: Float, canvasDeltaY: Float) {
        if (canvasDeltaX == 0f && canvasDeltaY == 0f) return
        val old = findTextAnnotation(id) ?: return
        val scaleX = DocTransform.invScaleXUnchecked(canvasW, modelWidth)
        val scaleY = DocTransform.invScaleYUnchecked(canvasH, modelHeight)
        val modelDx = canvasDeltaX * scaleX
        val modelDy = canvasDeltaY * scaleY
        launchEdit {
            try {
                val flowId = old.flowId
                val members = if (flowId == null) emptyList()
                else flowMembersOf(repos.texts.getForPageSync(documentUri, old.pageIndex), flowId)
                if (flowId == null || members.size < 2 || members.none { it.id == old.id }) {
                    val newModelY = old.modelY + modelDy
                    val updated = old.copy(
                        modelX = old.modelX + modelDx,
                        modelY = newModelY,
                        // S1 雙寫：docY 與座標同步算。
                        docY = old.pageIndex * docStride + newModelY
                    )
                    // 一定要 bump 版本：這是同步的合併依據，也是畫面熱流重發的訊號。
                    // 只寫 update() 的話，UI 收不到新位置（預覽差值永遠清不掉、文字看起來亂跳），
                    // 桌面端同步也會把它當成沒改過。
                    repos.texts.updateAndBump(updated)
                    withContext(Dispatchers.Main) { pushUndo(DrawCommand.MoveTextAnnotation(old, updated)) }
                    return@launchEdit
                }
                // 整條流共用同一個位移：格與格之間的間距不變，就不會被重排拉走。
                val ddx = clampShift(
                    modelDx,
                    -members.minOf { it.modelX },
                    modelWidth - members.maxOf { it.modelX + (it.boxWidth ?: 0f) }
                )
                val ddy = clampShift(
                    modelDy,
                    -members.minOf { it.modelY },
                    modelHeight - members.maxOf { it.modelY }
                )
                val moved = members.map { m ->
                    val y = m.modelY + ddy
                    m.copy(
                        modelX = m.modelX + ddx,
                        modelY = y,
                        docY = m.pageIndex * docStride + y
                    )
                }
                repos.transaction { moved.forEach { repos.texts.updateAndBump(it) } }
                withContext(Dispatchers.Main) {
                    pushUndo(DrawCommand.TextFlowEdit(members, moved))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 沒寫成就沒有這一格（文字停在原位，下一次 Flow 重發會拉回真相）。
                Log.e("EditorViewModel", "Failed to persist text move ${old.id}", e)
            }
        }
    }

    /** 夾住位移量；上下界反了就當作不能動（避免 `coerceIn` 直接丟例外）。 */
    private fun clampShift(delta: Float, lo: Float, hi: Float): Float =
        if (lo <= hi) delta.coerceIn(lo, hi) else 0f

    /**
     * 跨頁拖曳落點提交：文字整顆搬到 targetPage 的 (modelX, modelY)。
     * MoveTextAnnotation 存完整實體（含 pageIndex），undo/redo 天然支援跨頁。
     */
    fun commitTextAnnotationMoveToPage(id: String, targetPage: Int, modelX: Float, modelY: Float) {
        val old = findTextAnnotation(id) ?: return
        // S1 雙寫：docY 與座標同步算。
        val newPage = targetPage.coerceAtLeast(0)
        val newModelX = modelX.coerceIn(0f, modelWidth)
        val newModelY = modelY.coerceIn(0f, modelHeight)
        val updated = old.copy(
            pageIndex = newPage,
            modelX = newModelX,
            modelY = newModelY,
            docY = newPage * docStride + newModelY,
            // 換頁＝離開那條流的排序鏈（重排只能在同一頁內算）。留在原頁的格子不會被拉扯，
            // 也不會出現「跨頁的半條流」——那種狀態沒有錨點可量。
            flowId = if (newPage == old.pageIndex) old.flowId else null
        )
        if (updated == old) return
        launchEdit {
            try {
                repos.texts.updateAndBump(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist text page move ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.MoveTextAnnotation(old, updated)) }
        }
    }

    fun commitTextAnnotationResize(id: String, newX: Float, newY: Float, newFontSizeModel: Float) {
        val old = findTextAnnotation(id) ?: return
        val clamped = newFontSizeModel.coerceAtLeast(4f)
        val updated = old.copy(
            modelX = newX,
            modelY = newY,
            fontSize = clamped,
            // S1 雙寫：docY 與座標同步算。
            docY = old.pageIndex * docStride + newY
        )
        launchEdit {
            // 字級變了 → 行高變了 → 流裡下面的格子要跟著讓位。
            val flow = try {
                val planned = planFlowReflow(updated)
                if (planned == null) {
                    repos.texts.updateAndBump(updated)
                } else {
                    repos.transaction { planned.updated.forEach { repos.texts.updateAndBump(it) } }
                }
                planned
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist text resize ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) {
                pushUndo(
                    if (flow == null) DrawCommand.ResizeTextAnnotation(old, updated)
                    else DrawCommand.TextFlowEdit(flow.originals, flow.updated)
                )
            }
        }
    }

    /**
     * 文字框寬調整（拖曳右緣把手）：框內重新折行，**流裡下面的格子跟著上下移動**。
     * undo 走 ResizeTextAnnotation（單格）／TextFlowEdit（整條流）。
     */
    fun commitTextAnnotationWidth(id: String, newBoxWidthModel: Float) {
        val old = findTextAnnotation(id) ?: return
        val clamped = newBoxWidthModel.coerceAtLeast(TEXT_BOX_MIN_WIDTH)
        if (kotlin.math.abs((old.boxWidth ?: 0f) - clamped) < 0.01f) return
        val updated = old.copy(boxWidth = clamped)
        launchEdit {
            // 字級／框寬變了 → 行高變了 → 流裡下面的格子要跟著讓位。
            val flow = try {
                val planned = planFlowReflow(updated)
                if (planned == null) {
                    repos.texts.updateAndBump(updated)
                } else {
                    repos.transaction { planned.updated.forEach { repos.texts.updateAndBump(it) } }
                }
                planned
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist text resize ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) {
                pushUndo(
                    if (flow == null) DrawCommand.ResizeTextAnnotation(old, updated)
                    else DrawCommand.TextFlowEdit(flow.originals, flow.updated)
                )
            }
        }
    }

    /** 對齊變更（左/中/右）：只影響 render/hit/export，不改座標。undo 走 EditTextAnnotation。 */
    fun commitTextAnnotationAlignment(id: String, alignment: Int) {
        val old = findTextAnnotation(id) ?: return
        val a = alignment.coerceIn(TEXT_ALIGN_LEFT, TEXT_ALIGN_RIGHT)
        if (old.alignment == a) return
        val updated = old.copy(alignment = a)
        launchEdit {
            try {
                repos.texts.updateAndBump(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist text alignment ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.EditTextAnnotation(old, updated)) }
        }
    }

    fun addImageAnnotation(
        uri: String,
        canvasX: Float,
        canvasY: Float,
        canvasWidth: Float,
        canvasHeight: Float,
        targetPage: Int? = null
    ) {
    val scaleX = DocTransform.invScaleXUnchecked(canvasW, modelWidth)
    val scaleY = DocTransform.invScaleYUnchecked(canvasH, modelHeight)
    // S1 雙寫：docY 錨點同步存。
    val imgPage = targetPage ?: pageIndex.value
    val imgModelY = canvasY * scaleY
    val ann = ImageAnnotation(
        id = UUID.randomUUID().toString(),
        documentUri = documentUri,
        pageIndex = imgPage,
        docY = imgPage * docStride + imgModelY,
        uri = uri,
        modelX = canvasX * scaleX,
        modelY = imgModelY,
            modelWidth = canvasWidth * scaleX,
            modelHeight = canvasHeight * scaleY
        )
        launchEdit {
            try {
                repos.images.insert(ann)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image ${ann.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.AddImageAnnotation(ann)) }
        }
    }

    private fun computeInitialImageSize(imagePixelWidth: Int, imagePixelHeight: Int): Pair<Float, Float> {
        return if (imagePixelWidth > 0 && imagePixelHeight > 0) {
            val aspectRatio = imagePixelHeight.toFloat() / imagePixelWidth.toFloat()
            var w = modelWidth * 0.8f
            var h = w * aspectRatio
            if (h > modelHeight * 0.9f) {
                h = modelHeight * 0.9f
                w = h / aspectRatio
            }
            Pair(w, h)
        } else {
            Pair(modelWidth * 0.8f, modelHeight * 0.5f)
        }
    }

    private fun buildPlacedImageAnnotation(
        uri: String,
        targetPageIndex: Int,
        imagePixelWidth: Int,
        imagePixelHeight: Int,
        anchorModel: Offset? = null
    ): ImageAnnotation {
        val (initW, initH) = computeInitialImageSize(imagePixelWidth, imagePixelHeight)
        // 插入由工具列觸發（不再靠點紙面帶錨點）→ 無錨點時置中在頁面中央，
        // 位置可預期；有錨點仍以它為圖心（相容舊路徑）。
        // 見 centeredImageOrigin（純函數，有回歸測試）。
        val origin = if (anchorModel != null) {
            Offset(
                (anchorModel.x - initW / 2f).coerceIn(0f, maxOf(0f, modelWidth - initW)),
                (anchorModel.y - initH / 2f).coerceIn(0f, maxOf(0f, modelHeight - initH))
            )
        } else {
            centeredImageOrigin(modelWidth, modelHeight, initW, initH)
        }
        return ImageAnnotation(
            id = UUID.randomUUID().toString(),
            documentUri = documentUri,
            pageIndex = targetPageIndex,
            // S1 雙寫：docY 錨點同步存。
            docY = targetPageIndex * docStride + origin.y,
            uri = uri,
            modelX = origin.x,
            modelY = origin.y,
            modelWidth = initW,
            modelHeight = initH
        )
    }

    suspend fun placeImageAnnotationOnPage(
        uri: String,
        targetPageIndex: Int,
        imagePixelWidth: Int = 0,
        imagePixelHeight: Int = 0,
        anchorModel: Offset? = null
    ): String {
        val ann = buildPlacedImageAnnotation(uri, targetPageIndex, imagePixelWidth, imagePixelHeight, anchorModel)
        // 這是 suspend 函式（呼叫端在自己的 coroutine 裡等它）：用 begin/end 包住整段，
        // undo 才等得到「圖插好了、undo 格也推了」。
        beginEdit()
        try {
            withContext(Dispatchers.IO) {
                repos.images.insert(ann)
            }
            withContext(Dispatchers.Main) {
                pushUndo(DrawCommand.AddImageAnnotation(ann))
            }
        } finally {
            endEdit()
        }
        return ann.id
    }

    /**
     * 一次性「選中剛插進來的圖」通道。
     *
     * 插圖流程現在整條住在 EditorScreen（launcher 只宣告一次），但「選取」是每頁
     * InkCanvas 的私選狀態（selectedImageAnnotationId），要由擁有該 id 的那頁取走。
     *
     * 放 ViewModel 而不是 Compose state：InkCanvas 掛在 LazyColumn item 上，捲出視窗就會
     * 被 dispose；記在畫面層的令牌在頁面回來時會重播（舊 bug：imagePickRequest 只增不減
     * → 捲頁／開側欄第 3 階網格後系統圖庫自己彈出來）。這裡取走即清空，語意是「一次」。
     */
    private val _pendingImageSelectId = MutableStateFlow<String?>(null)
    val pendingImageSelectId: StateFlow<String?> = _pendingImageSelectId.asStateFlow()

    fun requestImageSelect(id: String) {
        _pendingImageSelectId.value = id
    }

    fun consumeImageSelectRequest() {
        _pendingImageSelectId.value = null
    }

    /** Places an image at the center of the model canvas (used when picked via gallery). Returns the new annotation ID. */
    fun placeImageAnnotation(
        uri: String,
        imagePixelWidth: Int = 0,
        imagePixelHeight: Int = 0,
        targetPage: Int? = null
    ): String {
        val ann = buildPlacedImageAnnotation(uri, targetPage ?: pageIndex.value, imagePixelWidth, imagePixelHeight)
        launchEdit {
            try {
                repos.images.insert(ann)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image ${ann.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.AddImageAnnotation(ann)) }
        }
        return ann.id
    }

    fun commitImageAnnotationMove(id: String, canvasDeltaX: Float, canvasDeltaY: Float) {
        if (canvasDeltaX == 0f && canvasDeltaY == 0f) return
        val old = findImageAnnotation(id) ?: return
        val scaleX = DocTransform.invScaleXUnchecked(canvasW, modelWidth)
        val scaleY = DocTransform.invScaleYUnchecked(canvasH, modelHeight)
        val newModelY = old.modelY + canvasDeltaY * scaleY
        val updated = old.copy(
            modelX = old.modelX + canvasDeltaX * scaleX,
            modelY = newModelY,
            // S1 雙寫：docY 與座標同步算。
            docY = old.pageIndex * docStride + newModelY
        )
        launchEdit {
            try {
                repos.images.update(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image move ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.MoveImageAnnotation(old, updated)) }
        }
    }

    /**
     * 跨頁拖曳落點提交：圖片整顆搬到 targetPage，左上角落在 (modelX, modelY)。
     * MoveImageAnnotation 存完整實體（含 pageIndex），undo/redo 天然支援跨頁。
     */
    fun commitImageAnnotationMoveToPage(
        id: String,
        targetPage: Int,
        modelX: Float,
        modelY: Float
    ) {
    val old = findImageAnnotation(id) ?: return
    // S1 雙寫：docY 與座標同步算。
    val newImgPage = targetPage.coerceAtLeast(0)
    val newImgModelY = modelY.coerceIn(0f, modelHeight)
    val updated = old.copy(
        pageIndex = newImgPage,
        modelX = modelX.coerceIn(0f, modelWidth),
        modelY = newImgModelY,
        docY = newImgPage * docStride + newImgModelY
    )
    if (updated == old) return
        launchEdit {
            try {
                repos.images.update(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image move ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.MoveImageAnnotation(old, updated)) }
        }
    }

    fun commitImageAnnotationResize(id: String, newX: Float, newY: Float, newModelWidth: Float, newModelHeight: Float) {
        val old = findImageAnnotation(id) ?: return
        val updated = old.copy(
            modelX = newX,
            modelY = newY,
            modelWidth  = newModelWidth.coerceAtLeast(30f),
            modelHeight = newModelHeight.coerceAtLeast(30f),
            // S1 雙寫：docY 與座標同步算。
            docY = old.pageIndex * docStride + newY
        )
        launchEdit {
            try {
                repos.images.update(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image resize ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.ResizeImageAnnotation(old, updated)) }
        }
    }

    /** M5: commits a rotation (clockwise degrees). Rides ResizeImageAnnotation for undo/redo. */
    fun commitImageAnnotationRotation(id: String, degrees: Float) {
        val old = findImageAnnotation(id) ?: return
        val normalized = ((degrees % 360f) + 360f) % 360f
        if (old.rotation == normalized) return
        val updated = old.copy(rotation = normalized)
        launchEdit {
            try {
                repos.images.update(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("EditorViewModel", "Failed to persist image resize ${old.id}", e)
                return@launchEdit
            }
            withContext(Dispatchers.Main) { pushUndo(DrawCommand.ResizeImageAnnotation(old, updated)) }
        }
    }

    fun deleteImageAnnotation(id: String) {
        val ann = findImageAnnotation(id) ?: return
        hideIds(listOf(id))
        launchEdit {
            try {
                repos.images.deleteById(id)
                withContext(Dispatchers.Main) { pushUndo(DrawCommand.RemoveImageAnnotation(ann)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showIds(listOf(id))
                android.util.Log.e("EditorViewModel", "deleteImage failed, unhidden", e)
            }
        }
    }

    /**
     * 復原。
     *
     * 命令的「取用」留在呼叫端（Main），所以連點兩下的取用順序＝點擊順序；
     * 「套用＋回推」由 [undoJob] 串接保證次序、[undoMutex] 保證互斥（見兩者的說明）。
     *
     * 失敗一律把命令放回原棧：`takeUndo()` 已經把它彈出，寫入失敗若不管，這一格就
     * 從歷史裡消失——使用者看到的是「按了沒反應」，因為棧頂已經被吃掉。
     */
    fun undo() {
        // 選取快照指向舊資料，undo 後一律作廢（不然框還在、內容已經回滾）。
        invalidateSelection()
        val previous = undoJob
        undoJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            undoMutex.withLock {
                // 先等飛行中的編輯落定：命令是「寫入成功後」才入棧，不等就會 undo
                // 到上一筆（或棧空→按了沒反應）。等完才取命令＝取的永遠是最新那一格。
                awaitPendingEdits()
                val command = withContext(Dispatchers.Main) { undoRedo.takeUndo() } ?: return@withLock
                try {
                    val redoCommand = applyUndo(command)
                    withContext(Dispatchers.Main) { undoRedo.pushRedo(redoCommand) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) { undoRedo.pushUndo(command) }
                    Log.e("EditorViewModel", "undo failed; command returned to the undo stack", e)
                }
            }
        }
    }

    /**
     * [undo] 的實作：把 [command] 反向套用一次，回傳該放進 redo 分支的命令。
     *
     * 只在 [undoMutex] 內被呼叫。`coroutineScope` 只負責結構化取消（不換執行緒），
     * 也讓這一整段維持原本的縮排層級。
     */
    private suspend fun applyUndo(command: DrawCommand): DrawCommand {
        // R3：默認 redo 原樣奉還；提取守衛留頁時改記 pageKept 版（redo 不再建頁）。
        var redoCommand: DrawCommand = command
        coroutineScope {
            when (command) {
                is DrawCommand.AddStroke -> {
                    // 剛畫的拿掉：先藏（它從沒被 show 過，不在集合裡也無害）。
                    hideIds(listOf(command.stroke.stroke.id))
                    repos.strokes.deleteStrokesByIds(listOf(command.stroke.stroke.id))
                }
                is DrawCommand.AddStrokes -> {
                    // 跨頁的一筆＝一個手勢：撤就整筆消失，不能只撤其中一段。
                    hideIds(command.strokes.map { it.stroke.id })
                    repos.strokes.deleteStrokesByIds(command.strokes.map { it.stroke.id })
                }
                is DrawCommand.RemoveStrokes -> {
                    // 恢復：先放回畫面（同 id 之前被 hide 過，不先清會永久隱形）。
                    showIds(command.strokes.map { it.stroke.id })
                    // 整包同一交易：逐筆交易＝N 次提交＋N 次 Flow 重發＋N 次重建，
                    // undo 一大包時就是連發卡頓。Room 失效以交易為單位合併，一次就行。
                    // 走 replaceStrokeSnapshots 漏斗：覆蓋＋bump 同交易。快照帶的是
                    // 讀取時的舊 version，直接蓋回去等於版本倒退——v6 的 incomingWins
                    // 前提是版本只進不退，undo 一次就說謊一次（§15.1）。
                    repos.strokes.replaceStrokeSnapshots(command.strokes)
                }
                is DrawCommand.EraseGesture -> {
                    // R1：一筆擦的整包戰果一次還原（墨＋字）。
                    showIds(command.strokes.map { it.stroke.id })
                    showIds(command.texts.map { it.id })
                    try {
                        repos.transaction {
                            repos.strokes.replaceStrokeSnapshots(command.strokes)
                            command.texts.forEach {
                                repos.texts.insert(it)
                                repos.texts.bumpTextVersion(it.id)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 還原失敗：畫面不能留著「復活了但 DB 沒有」的墨——下一次 Flow
                        // 重發就閃一下不見。藏回去後 rethrow：命令由呼叫端放回 undo 棧，
                        // 使用者可以再按一次重試（舊寫法在這裡吞掉例外＝那格永久消失）。
                        hideIds(command.strokes.map { it.stroke.id })
                        hideIds(command.texts.map { it.id })
                        throw e
                    }
                }
                is DrawCommand.MoveStrokes -> {
                    repos.strokes.replaceStrokeSnapshots(command.originals)
                }
                is DrawCommand.ResizeStrokes -> {
                    repos.strokes.replaceStrokeSnapshots(command.originals)
                }
                is DrawCommand.AddTextAnnotation -> {
                    hideIds(listOf(command.annotation.id))
                    repos.texts.deleteById(command.annotation.id)
                }
                is DrawCommand.RemoveTextAnnotation -> {
                    showIds(listOf(command.annotation.id))
                    repos.texts.insert(command.annotation)
                    repos.texts.bumpTextVersion(command.annotation.id)
                }
                is DrawCommand.MoveTextAnnotation -> {
                    repos.texts.updateAndBump(command.original)
                }
                is DrawCommand.ResizeTextAnnotation -> {
                    repos.texts.updateAndBump(command.original)
                }
                is DrawCommand.EditTextAnnotation -> {
                    repos.texts.updateAndBump(command.original)
                }
                is DrawCommand.TextFlowEdit -> {
                    // 一次編輯連帶移動的格子一起還原（否則文字回去了、位置還疊著）。
                    repos.transaction {
                        command.originals.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.TextFlowDelete -> {
                    showIds(listOf(command.removed.id))
                    repos.transaction {
                        repos.texts.insert(command.removed)
                        repos.texts.bumpTextVersion(command.removed.id)
                        command.originals.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.AddImageAnnotation -> {
                    hideIds(listOf(command.annotation.id))
                    repos.images.deleteById(command.annotation.id)
                }
                is DrawCommand.RemoveImageAnnotation -> {
                    showIds(listOf(command.annotation.id))
                    repos.images.insert(command.annotation)
                }
                is DrawCommand.MoveImageAnnotation -> {
                    repos.images.update(command.original)
                }
                is DrawCommand.ResizeImageAnnotation -> {
                    repos.images.update(command.original)
                }
                is DrawCommand.MoveSelectionMixed -> {
                    // 單一外層交易（內層 withTransaction 同協程自動合併）：三表同生同死。
                    // 拆成兩個交易的話，崩潰在中間會留下「墨回來了、字沒回來」的半包。
                    repos.transaction {
                        repos.strokes.replaceStrokeSnapshots(command.strokeOriginals)
                        command.imageOriginals.forEach { repos.images.update(it) }
                        command.textOriginals.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.ResizeSelectionMixed -> {
                    repos.transaction {
                        repos.strokes.replaceStrokeSnapshots(command.strokeOriginals)
                        command.imageOriginals.forEach { repos.images.update(it) }
                        command.textOriginals.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.AddSelectionCopies -> {
                    hideIds(command.strokes.map { it.stroke.id })
                    hideIds(command.images.map { it.id })
                    hideIds(command.texts.map { it.id })
                    repos.transaction {
                        if (command.strokes.isNotEmpty()) {
                            repos.strokes.deleteStrokesByIds(command.strokes.map { it.stroke.id })
                        }
                        command.images.forEach { repos.images.deleteById(it.id) }
                        command.texts.forEach { repos.texts.deleteById(it.id) }
                    }
                }
                is DrawCommand.RemoveSelectionMixed -> {
                    showIds(command.strokes.map { it.stroke.id })
                    showIds(command.images.map { it.id })
                    showIds(command.texts.map { it.id })
                    repos.transaction {
                        repos.strokes.replaceStrokeSnapshots(command.strokes)
                        command.images.forEach { repos.images.insert(it) }
                        command.texts.forEach {
                            repos.texts.insert(it)
                            repos.texts.bumpTextVersion(it.id)
                        }
                    }
                }
                is DrawCommand.ExtractToNewPage -> {
                    hideIds(listOf(command.image.id))
                    repos.images.deleteById(command.image.id)
                    // 整組撤銷：頁上若無別的內容，連頁一起收掉；否則只拿掉圖、留頁。
                    val hasStrokes = repos.strokes.getStrokesForPageSync(documentUri, command.targetPage).isNotEmpty()
                    val hasTexts = repos.texts.getForPageSync(documentUri, command.targetPage).isNotEmpty()
                    val hasImages = repos.images.getForPageSync(documentUri, command.targetPage).isNotEmpty()
                    if (!hasStrokes && !hasTexts && !hasImages) {
                        withContext(Dispatchers.Main) { extractPageOps?.deletePage(command.targetPage) }
                    } else {
                        redoCommand = command.copy(pageKept = true)
                    }
                }
            }
        }
        return redoCommand
    }

    /**
     * 重做。結構與 [undo] 對稱：取用在呼叫端（Main），套用＋回推由 [undoJob] 串接、
     * [undoMutex] 互斥，失敗把命令放回 redo 棧。
     */
    fun redo() {
        invalidateSelection()
        val previous = undoJob
        undoJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            undoMutex.withLock {
                awaitPendingEdits()
                val command = withContext(Dispatchers.Main) { undoRedo.takeRedo() } ?: return@withLock
                try {
                    applyRedo(command)
                    withContext(Dispatchers.Main) { undoRedo.pushUndo(command) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) { undoRedo.pushRedo(command) }
                    Log.e("EditorViewModel", "redo failed; command returned to the redo stack", e)
                }
            }
        }
    }

    /** [redo] 的實作。只在 [undoMutex] 內被呼叫。 */
    private suspend fun applyRedo(command: DrawCommand) {
        coroutineScope {
            when (command) {
                is DrawCommand.AddStroke -> {
                    // 重畫回來：先放回畫面（undo 時被 hide 過）。
                    showIds(listOf(command.stroke.stroke.id))
                    repos.strokes.replaceStrokeSnapshots(listOf(command.stroke))
                }
                is DrawCommand.AddStrokes -> {
                    // 列已被 undo 硬刪 → 這裡走 INSERT，rowid 依 segments 的頁序遞增。
                    showIds(command.strokes.map { it.stroke.id })
                    repos.strokes.replaceStrokeSnapshots(command.strokes)
                }
                is DrawCommand.RemoveStrokes -> {
                    // redo 重新蓋墓碑，而不是硬刪（undo 是 insertStroke 把列覆蓋回來，
                    // 所以 redo 必須回到「有列但已刪」的狀態才對稱）。
                    hideIds(command.strokes.map { it.stroke.id })
                    repos.strokes.tombstoneStrokesByIds(command.strokes.map { it.stroke.id })
                }
                is DrawCommand.EraseGesture -> {
                    hideIds(command.strokes.map { it.stroke.id })
                    hideIds(command.texts.map { it.id })
                    try {
                        // 筆＋字同一個交易：redo 中途失敗不會留下半套狀態。
                        repos.transaction {
                            if (command.strokes.isNotEmpty()) {
                                repos.strokes.tombstoneStrokesByIds(command.strokes.map { it.stroke.id })
                            }
                            if (command.texts.isNotEmpty()) {
                                repos.texts.tombstoneByIds(command.texts.map { it.id })
                            }
                        }
                    } catch (e: CancellationException) {
                        showIds(command.strokes.map { it.stroke.id })
                        showIds(command.texts.map { it.id })
                        throw e
                    } catch (e: Exception) {
                        // 寫失敗就把畫面放回來：hid 了但 DB 沒刪＝這批墨本 session 永久隱形，
                        // 連重擦都擦不到（命中讀的是過濾後流）。跟 undo 失敗的處置對稱。
                        showIds(command.strokes.map { it.stroke.id })
                        showIds(command.texts.map { it.id })
                        // rethrow：命令由呼叫端放回 redo 棧（舊寫法吞掉例外＋return，
                        // 命令已被 takeRedo() 取走 → 那格就此消失）。
                        throw e
                    }
                }
                is DrawCommand.MoveStrokes -> {
                    // 跨頁移動：updated 帶新 pageIndex，直接恢復快照；
                    // 單頁移動：updated 為 null，走舊 delta 重放。
                    val crossSnap = command.updated
                    if (crossSnap != null) {
                        replaceStrokeSnapshots(crossSnap)
                    } else {
                        // 整包同一交易（同 undo 的理由：N 筆 N 交易＝N 次重發重建）。
                        // 點列純計算先備好，交易裡只做寫（shiftedPoints/Stroke 是 CPU，
                        // 不碰 DB，放外面不影響原子性，還讓交易窗口更短）。
                        val shifted = command.originals.map { swp ->
                            val shiftedPoints = swp.points.map { pt ->
                                Point(strokeId = swp.stroke.id, x = pt.x + command.delta.x, y = pt.y + command.delta.y, width = pt.width)
                            }
                            val shiftedStroke = swp.stroke.copy(
                                boundsLeft   = swp.stroke.boundsLeft   + command.delta.x,
                                boundsTop    = swp.stroke.boundsTop    + command.delta.y,
                                boundsRight  = swp.stroke.boundsRight  + command.delta.x,
                                boundsBottom = swp.stroke.boundsBottom + command.delta.y
                            ).let {
                                // S1 雙寫：redo 重建的實體把 docY 重算。
                                it.copy(docY = it.pageIndex * docStride + it.boundsTop)
                            }
                            shiftedStroke to shiftedPoints
                        }
                        repos.strokes.replaceStrokeSnapshots(shifted.map { (stroke, points) ->
                            StrokeWithSamples(stroke, points)
                        })
                    }
                }
                is DrawCommand.ResizeStrokes -> {
                    repos.strokes.replaceStrokeSnapshots(command.updated)
                }
                is DrawCommand.AddTextAnnotation -> {
                    showIds(listOf(command.annotation.id))
                    repos.texts.insert(command.annotation)
                    repos.texts.bumpTextVersion(command.annotation.id)
                }
                is DrawCommand.RemoveTextAnnotation -> {
                    hideIds(listOf(command.annotation.id))
                    repos.texts.deleteById(command.annotation.id)
                }
                is DrawCommand.MoveTextAnnotation -> {
                    repos.texts.updateAndBump(command.updated)
                }
                is DrawCommand.ResizeTextAnnotation -> {
                    repos.texts.updateAndBump(command.updated)
                }
                is DrawCommand.EditTextAnnotation -> {
                    repos.texts.updateAndBump(command.updated)
                }
                is DrawCommand.TextFlowEdit -> {
                    repos.transaction {
                        command.updated.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.TextFlowDelete -> {
                    hideIds(listOf(command.removed.id))
                    repos.transaction {
                        repos.texts.deleteById(command.removed.id)
                        command.updated.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.AddImageAnnotation -> {
                    showIds(listOf(command.annotation.id))
                    repos.images.insert(command.annotation)
                }
                is DrawCommand.RemoveImageAnnotation -> {
                    hideIds(listOf(command.annotation.id))
                    repos.images.deleteById(command.annotation.id)
                }
                is DrawCommand.MoveImageAnnotation -> {
                    repos.images.update(command.updated)
                }
                is DrawCommand.ResizeImageAnnotation -> {
                    repos.images.update(command.updated)
                }
                is DrawCommand.MoveSelectionMixed -> {
                    repos.transaction {
                        repos.strokes.replaceStrokeSnapshots(command.strokeUpdated)
                        command.imageUpdated.forEach { repos.images.update(it) }
                        command.textUpdated.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.ResizeSelectionMixed -> {
                    repos.transaction {
                        repos.strokes.replaceStrokeSnapshots(command.strokeUpdated)
                        command.imageUpdated.forEach { repos.images.update(it) }
                        command.textUpdated.forEach { repos.texts.updateAndBump(it) }
                    }
                }
                is DrawCommand.AddSelectionCopies -> {
                    showIds(command.strokes.map { it.stroke.id })
                    showIds(command.images.map { it.id })
                    showIds(command.texts.map { it.id })
                    repos.transaction {
                        repos.strokes.replaceStrokeSnapshots(command.strokes)
                        command.images.forEach { repos.images.insert(it) }
                        command.texts.forEach {
                            repos.texts.insert(it)
                            repos.texts.bumpTextVersion(it.id)
                        }
                    }
                }
                is DrawCommand.RemoveSelectionMixed -> {
                    hideIds(command.strokes.map { it.stroke.id })
                    hideIds(command.images.map { it.id })
                    hideIds(command.texts.map { it.id })
                    repos.transaction {
                        if (command.strokes.isNotEmpty()) {
                            repos.strokes.tombstoneStrokesByIds(command.strokes.map { it.stroke.id })
                        }
                        command.images.forEach { repos.images.deleteById(it.id) }
                        command.texts.let { repos.texts.tombstoneByIds(it.map { t -> t.id }) }
                    }
                }
                is DrawCommand.ExtractToNewPage -> {
                    // pageKept（undo 守衛留頁）時不再建頁，只重貼圖。
                    if (!command.pageKept) {
                        withContext(Dispatchers.Main) { extractPageOps?.insertPageAfter(command.targetPage - 1) }
                    }
                    showIds(listOf(command.image.id))
                    repos.images.insert(command.image)
                }
            }
        }
    }

    /**
     * S1 雙寫：把頁空間實體的 docY 重算（docY = pageIndex × stride + 頁內頂邊）。
     * transformStrokes/copy 會攜帶陳舊 docY，所有落庫前必經此處（replaceStrokeSnapshots
     * 是移動提交的唯一 choke；新建在構造時直接填）。
     */
    private suspend fun replaceStrokeSnapshots(strokes: List<StrokeWithSamples>) {
        // 走 repository 的漏斗：覆蓋＋bump 在同一交易里。自己拼三步會漏 bump，
        // 序號被蓋回舊值，仲裁就看不出這筆被改過（§15.1）。
        repos.strokes.replaceStrokeSnapshots(strokes.map { it.redocWith(docStride) })
    }
    // ── 套索選取 ──────────────────────────────────────────────────────────────
    // 唯一狀態、純 reducer、管線執行端都在 [com.vic.inkflow.ui.selection]。
    // 這裡只做接線：對外不暴露 13 條流，只暴露一個 SelectionState。
    private val selection = SelectionController(
        repos = repos,
        scope = viewModelScope,
        modelWidth = { modelWidth },
        modelHeight = { modelHeight },
        canvasW = { canvasW },
        canvasH = { canvasH },
        docStride = { docStride },
        pageDataFlow = { page -> pageDataFlow(page) },
        pageIndex = { pageIndex.value },
        pushUndo = { command -> pushUndo(command) },
        replaceStrokeSnapshots = { strokes -> replaceStrokeSnapshots(strokes) },
        hideIds = { ids -> hideIds(ids) },
        showIds = { ids -> showIds(ids) },
        beginEdit = { beginEdit() },
        endEdit = { endEdit() }
    )

    /** 圈選唯一狀態：選取內容、區域、框、拖曳草稿、commit preview 全在這裡。 */
    val selectionState: StateFlow<SelectionState> get() = selection.state

    fun selectLassoRegion(region: SelectionRegion) = selection.select(region)

    fun beginSelectionMove() = selection.beginMove()

    fun moveSelectionTo(totalCanvasDelta: Offset) = selection.moveTo(totalCanvasDelta)

    fun beginSelectionResize(anchorCanvas: Offset) = selection.beginResize(anchorCanvas)

    fun scaleSelectionTo(scale: Float) = selection.resizeTo(scale)

    fun commitSelectionMove(maxPageIndex: Int = Int.MAX_VALUE): Int? =
        selection.commitMove(maxPageIndex)

    fun commitSelectionResize() = selection.commitResize()

    fun selectionPage(): Int = selection.selectionPage()

    /** 提取／AI 的來源頁：圈選區域的起手頁。 */
    fun selectionRegionPage(): Int = selection.regionPage()

    /** 提取遮罩：目前圈選區域（model／頁內座標）。 */
    fun selectionRegionPolygon(): List<Offset> = selection.regionPolygon()

    fun deleteSelection() = selection.deleteSelected()

    fun copySelectionInPlace() = selection.copySelected()

    fun clearSelection() = selection.clear()

    /** undo／redo／外部改頁後：選取快照已不可信，直接作廢。 */
    fun invalidateSelection() = selection.invalidate()


    /**
     * 全活頁查找：在常駐熱流裡按 id 找註解（跨紙可用），找不到才退回作用頁流。
     * M1 全活頁基礎：InkCanvas 只認自己的紙，不再假設東西都在作用頁。
     */
    private fun findTextAnnotation(id: String): TextAnnotation? {
        for (flow in pageFlows.values) {
            flow.value.texts.firstOrNull { it.id == id }?.let { return it }
        }
        return currentTextAnnotations.value.firstOrNull { it.id == id }
    }

    private fun findImageAnnotation(id: String): ImageAnnotation? {
        for (flow in pageFlows.values) {
            flow.value.images.firstOrNull { it.id == id }?.let { return it }
        }
        return currentImageAnnotations.value.firstOrNull { it.id == id }
    }


    /**
     * 整頁合成、套索裁切與落檔：見 [com.vic.inkflow.ui.editor.ExportController]。
     *
     * 這裡只做接線。ViewModel 保留同名 public 方法轉發，所以呼叫點
     * （EditorScreen、PageWorkspace）不需要改；會變的是「這件事住在哪個類別」。
     */
    private val exportController = ExportController(
        repos = repos,
        documentUri = documentUri,
        modelWidth = { modelWidth },
        modelHeight = { modelHeight },
        lassoPolygon = { selection.regionPolygon() },
        // R3：整組記一格（圖＋新建頁），復原整組撤銷。
        onRegionExtracted = { image, pageIndex ->
            pushUndo(DrawCommand.ExtractToNewPage(pageIndex, image))
            clearSelection()
            onToolSelected(Tool.PEN)
        },
        onShareFinished = {
            clearSelection()
            onToolSelected(Tool.PEN)
        }
    )

    /** 整頁截圖存分享檔（工具列 AI 區「整頁送 AI」用；不裁剪不遮罩不寫 DB）。 */
    suspend fun capturePageToShareFile(
        context: android.content.Context,
        sourcePageIndex: Int,
        pdfPageBitmap: android.graphics.Bitmap?
    ): java.io.File? = exportController.capturePageToShareFile(context, sourcePageIndex, pdfPageBitmap)

    /** 套索裁切 → 成一張新頁上的圖片註解（並記一格可復原的 undo）。 */
    suspend fun extractRegionToNewPage(
        context: android.content.Context,
        sourcePageIndex: Int,
        targetPageIndex: Int,
        pdfPageBitmap: android.graphics.Bitmap?
    ): Boolean {
        // 整段（渲染 → 插圖 → pushUndo）算一次可復原寫入：undo 才等得到這格。
        beginEdit()
        return try {
            exportController.extractRegionToNewPage(context, sourcePageIndex, targetPageIndex, pdfPageBitmap)
        } finally {
            endEdit()
        }
    }

    /** 套索裁切 → 存成分享用的 PNG（不寫 DB）。 */
    suspend fun extractRegionToShareFile(
        context: android.content.Context,
        sourcePageIndex: Int,
        pdfPageBitmap: android.graphics.Bitmap?
    ): java.io.File? = exportController.extractRegionToShareFile(context, sourcePageIndex, pdfPageBitmap)

    /**
     * 套索裁切 → 原地貼成圖片並選取（不建新頁）。
     *
     * 泡泡的「複製」在沒有筆跡／文字可複製時（例如只圈 PDF 上的公式）走這條：
     * 把圈選區域截成圖片註解放在原位置，接著選取它，使用者可直接拖到別頁／別處。
     * 整段（渲染 → 落庫 → 選取 → 記 undo）算一次可復原寫入，undo 才等得到這格。
     */
    suspend fun copyRegionToImageInPlace(
        context: android.content.Context,
        sourcePageIndex: Int,
        pdfPageBitmap: android.graphics.Bitmap?
    ): Boolean {
        beginEdit()
        return try {
            val image = exportController.copyRegionToImageAnnotation(
                context = context,
                sourcePageIndex = sourcePageIndex,
                pdfPageBitmap = pdfPageBitmap
            ) ?: return false
            withContext(Dispatchers.Main) { selection.adoptCopiedImage(image) }
            true
        } finally {
            endEdit()
        }
    }
}
