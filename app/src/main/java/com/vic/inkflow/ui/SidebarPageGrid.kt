package com.vic.inkflow.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.RotateLeft
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.ui.theme.Motion
import com.vic.inkflow.ui.theme.ShapeLg
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState

/**
 * 第 3 階：頁面網格浮層。
 *
 * 為什麼獨立成檔、而不是側欄寬度的一種取值：
 * 舊碼把 GRID 當成 `targetWidth = totalWidth`，讓 128dp 一路彈到約 800dp。
 * 那是 6.7 倍距離的 spring，加上動畫期間側欄內容每幀重排，動畫必然崩潰。
 * 現在 GRID 是覆蓋在紙之上的獨立層，寬度軸完全不參與。
 *
 * 多選／只看書籤／拖曳排序／刪除確認這些狀態全部屬於網格自己，
 * 不與側欄的 RAIL／PANEL 共用——舊碼把它們混在同一個 `Sidebar()` 裡，
 * 導致切階段時狀態被重建。
 */
@Composable
internal fun SidebarPageGrid(
    pageCount: Int,
    currentPageIndex: Int,
    // 顯示頁（逐幀最大可見頁）：高亮/自動捲列用這個；currentPageIndex 保留給提交語意。
    followPage: Int = currentPageIndex,
    pdfViewModel: PdfViewModel,
    repos: InkFlowRepositories,
    documentUri: String,
    modelWidth: Float,
    modelHeight: Float,
    hazeState: dev.chrisbanes.haze.HazeState,
    isDarkTheme: Boolean,
    onBack: () -> Unit,
    onCollapse: () -> Unit,
    onPageSelected: (Int) -> Unit,
    onDeletePages: (List<Int>) -> Unit,
    onExportSelectedPages: (List<Int>) -> Unit = {},
    isExportingSelection: Boolean = false,
    onStructureChanged: () -> Unit,
    modifier: Modifier = Modifier
) {
    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedPages by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showOnlyBookmarked by remember { mutableStateOf(false) }
    var deleteConfirmIndices by remember { mutableStateOf<List<Int>>(emptyList()) }

    val bookmarkedPages by pdfViewModel.getBookmarkedPages(documentUri)
        .collectAsState(initial = emptyList())
    val liveThumbnailVersion by pdfViewModel.thumbnailVersion.collectAsState()
    val isPageOperationInProgress by pdfViewModel.isPageOperationInProgress.collectAsState()

    val visibleIndices = remember(pageCount, showOnlyBookmarked, bookmarkedPages) {
        if (showOnlyBookmarked) (0 until pageCount).filter { it in bookmarkedPages }
        else (0 until pageCount).toList()
    }
    // 拖曳排序（2026-10-14 換用成熟套件 sh.calvin.reorderable，取代手寫版）。
    // 手寫版六輪全錯在：換位判定、動畫 spec、觸控仲裁、幀序列化、狀態新鮮度、
    // 自捲座標系——每輪錯一件。套件由 Mihon/Lawnchair/ProtonVPN 在用，坑已收乾淨。
    val haptics = LocalHapticFeedback.current
    val autoScrollThresholdPx = with(LocalDensity.current) { 40.dp.toPx() }
    var previewOrder by remember(visibleIndices) { mutableStateOf(visibleIndices) }
    var reorderInitial by remember { mutableStateOf<List<Int>?>(null) }
    var reorderStartPage by remember { mutableStateOf(-1) }
    // 重建套件狀態用的計數（見下方 epoch 說明）。
    var reorderEpoch by remember { mutableIntStateOf(0) }
    // 放手後「等移頁真的落地，才把預覽順序翻回身分順序」的旗標。
    var pendingMoveLanding by remember { mutableStateOf(false) }
    // 翻正那一幀關掉 animateItem：key 換位但內容沒變，不該有滑動。
    var suppressItemAnimation by remember { mutableStateOf(false) }

    // 移頁落地時 **thumbnailVersion 會先跳**（新版縮圖用「新頁碼」當 key），
    // 但畫面此刻還是拖下來的順序；提早換版會有一格閃成別頁的紙，
    // 等我們翻正又換回來——實機看到的那一下閃就是這個。
    // 所以在 pendingMoveLanding 期間把版本凍結在放手當下，翻正那一幀才一起換。
    // 凍結期間卡片沿用舊 flow（bitmap 還在記憶體裡，不會變 spinner）。
    var pinnedThumbnailVersion by remember { mutableIntStateOf(liveThumbnailVersion) }
    val thumbnailVersion = if (pendingMoveLanding) pinnedThumbnailVersion else liveThumbnailVersion

    // 業務邏輯（與手感無關）：起拖拍快照、放手從 key 序列反查目標位置一次 movePage。
    // R2：移頁是結構操作，清棧。
    fun commitReorder() {
        val initial = reorderInitial
        val page = reorderStartPage
        reorderInitial = null
        reorderStartPage = -1
        // 選擇模式／書籤篩選不允許排序；拖到一半狀態被切換也要把預覽收掉。
        if (isExportingSelection || showOnlyBookmarked || initial == null || page < 0) {
            previewOrder = visibleIndices
            reorderEpoch++
            return
        }
        val targetPos = reorderTargetPos(initial, previewOrder, page)
        if (targetPos == null) {
            // 沒有實際換位：預覽順序本來就等於身分順序，翻回去是 no-op。
            // 這裡**不能**重建套件狀態，否則會把剛放手的落定彈簧砍掉。
            previewOrder = visibleIndices
            return
        }
        onStructureChanged()
        // 先凍結畫面（縮圖版本 + 筆跡/圖片/文字快照），再開始搬。
        // 搬頁的 DB 交易可能在下一幀之前就完成並讓 annotation flow 換內容；
        // 晚一步凍結就會看到筆跡先跳到別的卡片上（另一種閃）。
        pinnedThumbnailVersion = pdfViewModel.thumbnailVersion.value
        pendingMoveLanding = true
        pdfViewModel.movePage(documentUri, page, targetPos)
        // movePage 會「同步」把 isPageOperationInProgress 設 true；沒設起來代表被擋掉了
        // （頁碼越界、上一次操作還沒完），那就沒有東西會落地，立刻翻回身分順序。
        if (!pdfViewModel.isPageOperationInProgress.value) {
            suppressItemAnimation = true
            previewOrder = visibleIndices
            reorderEpoch++
            pendingMoveLanding = false
        }
    }

    // 移頁落地（PDF 已重寫、renderer 已重開）之後，才把預覽順序翻回身分順序。
    //
    // 舊碼在放手那一刻就翻：movePage 是背景工作，文件還是舊的，於是
    //   ①每一格用 animateItem 從「拖下來的順序」滑回原位（放手時的「跳一下」）
    //   ②等移頁完成內容再換一次 → 看起來像被彈回去又換人。
    //
    // 新做法：放手後維持使用者放下的順序（每一格都還是它自己的頁），
    // 等文件真的換好再一次翻正。翻正那一刻**每一格顯示的紙其實沒變**
    // （頁碼依位置重編 → 第 j 格還是同一張紙），只有 key 換位、內容位置不變，
    // 所以關掉 animateItem 就是無感換位。
    LaunchedEffect(pendingMoveLanding, isPageOperationInProgress) {
        if (!pendingMoveLanding || isPageOperationInProgress) return@LaunchedEffect
        previewOrder = visibleIndices
        suppressItemAnimation = true
        reorderEpoch++
        pendingMoveLanding = false
    }

    // 翻正後兩幀恢復 animateItem（第一幀讓新排列先以「無動畫」落地）。
    LaunchedEffect(reorderEpoch) {
        if (!suppressItemAnimation) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        suppressItemAnimation = false
    }

    // 套件狀態：onMove 必須在 return 前同步改清單（FAQ 明文，延後會 flicker）。
    //
    // **epoch**：移頁落地後把預覽順序翻回身分順序時，每一格的 key 都換位。
    // 重建一次套件狀態（key(epoch)）順便清掉套件記著的「剛放手的那一格」，
    // 否則它還會把殘餘位移疊在新位置上，看起來像有東西晃一下。
    val reorderState = key(reorderEpoch) {
        rememberReorderableLazyGridState(gridState) { from, to ->
            val newOrder = previewOrder.toMutableList()
            val item = newOrder.removeAt(from.index)
            newOrder.add(to.index, item)
            previewOrder = newOrder
        }
    }
    val orderForGrid = previewOrder

    // 欄數實測，不能寫死。
    // 舊碼寫 `followPage / 4`，欄數一改（現在是 7 欄）就會把當前頁捲到錯的列。
    // 同一列的 item 共用同一個 y offset，取最上面一列數幾個即為欄數。
    val columnCount by remember { derivedStateOf { gridState.measuredColumnCount() } }
    var didInitialScroll by remember { mutableStateOf(false) }
    LaunchedEffect(columnCount) {
        if (!didInitialScroll && columnCount > 0) {
            didInitialScroll = true
            val row = followPage / columnCount
            gridState.scrollToItem(index = (row * columnCount).coerceAtLeast(0))
        }
    }

    if (deleteConfirmIndices.isNotEmpty()) {
        val indices = deleteConfirmIndices
        GlassDialog(
            onDismissRequest = { deleteConfirmIndices = emptyList() },
            isDark = isDarkTheme,
            title = { Text("刪除頁面") },
            text = {
                Text(
                    if (indices.size == 1) "確定要刪除第 ${indices[0] + 1} 頁？此操作無法復原。"
                    else "確定要刪除這 ${indices.size} 頁？此操作無法復原。"
                )
            },
            confirmText = "刪除",
            onConfirm = {
                deleteConfirmIndices = emptyList()
                onDeletePages(indices)
                isSelectionMode = false
                selectedPages = emptySet()
            },
            confirmEnabled = !isPageOperationInProgress && !isExportingSelection,
            confirmColor = MaterialTheme.colorScheme.error
        )
    }

    Column(modifier.fillMaxSize()) {
        // 玻璃頂欄：跟工具列藥丸同一語言
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .glassPanel(hazeState, isDarkTheme, ShapeLg)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSelectionMode) {
                    GridIconButton(
                        onClick = {
                            isSelectionMode = false
                            selectedPages = emptySet()
                        },
                        icon = Icons.Outlined.Close,
                        contentDescription = "取消多選"
                    )
                    Text(
                        text = "已選取 ${selectedPages.size} 頁",
                        style = MaterialTheme.typography.titleSmall,
                        color = glassContentColor(isDarkTheme),
                        modifier = Modifier.weight(1f)
                    )
                    GlassTextButton(
                        text = if (selectedPages.size == pageCount) "取消全選" else "全選",
                        onClick = {
                            if (selectedPages.size == pageCount) selectedPages = emptySet()
                            else selectedPages = (0 until pageCount).toSet()
                        }
                    )
                    // 頁面旋轉（±90°）：與 Windows 的「頁面旋轉」對等。
                    // 只改 /Rotate，不動頁數；旋轉是結構操作，先清 undo 疊。
                    GridIconButton(
                        onClick = {
                            if (selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection) {
                                onStructureChanged()
                                pdfViewModel.rotatePages(documentUri, selectedPages.sorted(), -90)
                            }
                        },
                        enabled = selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection,
                        icon = Icons.Outlined.RotateLeft,
                        contentDescription = "向左旋轉選擇頁"
                    )
                    GridIconButton(
                        onClick = {
                            if (selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection) {
                                onStructureChanged()
                                pdfViewModel.rotatePages(documentUri, selectedPages.sorted(), 90)
                            }
                        },
                        enabled = selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection,
                        icon = Icons.Outlined.RotateRight,
                        contentDescription = "向右旋轉選擇頁"
                    )
                    GridIconButton(
                        onClick = {
                            if (selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection) {
                                onExportSelectedPages(selectedPages.sorted())
                            }
                        },
                        enabled = selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection,
                        icon = Icons.Outlined.FileUpload,
                        contentDescription = "匯出選擇"
                    )
                    GridIconButton(
                        onClick = {
                            if (selectedPages.isNotEmpty() && !isPageOperationInProgress) {
                                deleteConfirmIndices = selectedPages.toList()
                            }
                        },
                        enabled = selectedPages.isNotEmpty() && !isPageOperationInProgress && !isExportingSelection,
                        icon = Icons.Outlined.DeleteOutline,
                        contentDescription = "刪除選擇",
                        tint = MaterialTheme.colorScheme.error
                    )
                } else {
                    GridIconButton(
                        onClick = onBack,
                        icon = Icons.Outlined.ArrowBack,
                        contentDescription = "回預覽條"
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        // 頂欄文字走玻璃內容色，不是 M3 原味 onSurface。
                        // 舊碼用 MaterialTheme.colorScheme，在深色模式下直接變成
                        // 深底＋黑字，整行看不見。
                        Text(
                            text = "所有頁面",
                            style = MaterialTheme.typography.titleSmall,
                            color = glassContentColor(isDarkTheme)
                        )
                        Text(
                            text = "${visibleIndices.size} 頁",
                            style = MaterialTheme.typography.labelSmall,
                            color = glassContentColor(isDarkTheme)
                        )
                    }
                    // 書籤開關：玻璃小丸（取代 M3 FilterChip）
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .then(
                                if (showOnlyBookmarked) Modifier.glassPanel(hazeState, isDarkTheme, CircleShape)
                                else Modifier
                            )
                            .glassClickable(
                                onClick = { showOnlyBookmarked = !showOnlyBookmarked },
                                shape = CircleShape
                            )
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (showOnlyBookmarked) Icons.Outlined.Star
                            else Icons.Outlined.BookmarkBorder,
                            contentDescription = "只看書籤",
                            tint = if (showOnlyBookmarked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    GridIconButton(
                        onClick = { isSelectionMode = true },
                        icon = Icons.Outlined.Checklist,
                        contentDescription = "多選頁面"
                    )
                    // 收合鈕：第 3 階必須有一條直接回 RAIL 的路。
                    // 舊碼只有返回鈕（回第 2 階），而 drag strip 在 GRID 不畫 → 單向門。
                    GridIconButton(
                        onClick = onCollapse,
                        icon = Icons.Outlined.ChevronLeft,
                        contentDescription = "收合側欄"
                    )
                }
            }
        }

        // 欄數：144.dp ＋ 間距 12.dp 在本機橫向（440dpi，可用寬約 1131.6dp）算出
        // ⌊(1131.6 + 12) / (144 + 12)⌋ = 7 欄，單張約 151.4dp。
        // 用 Adaptive 而非 Fixed(7)：視窗變窄時自動退成 6、5，不會把紙壓扁。
        // 全網格統一的頁面比例（A4 寬/高），並夾在合理範圍防止異常值把卡片壓扁。
    val gridAspectRatio = remember(pageCount) {
        pdfViewModel.getPageAspectRatio(0).coerceIn(0.6f, 0.85f)
    }

    // 錯落入場：每張卡錯開一點時間淡入＋收斂。
    // 只在「這次進場的第一個 layout」跑一次，並用上限截斷，
    // 否則頁數一多後面的卡片會等到使用者以為壞掉。
    // 全程只動 graphicsLayer（合成器層），不觸發 measure／重排。
    val staggerBudget = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(staggerBudget) {
        staggerBudget.snapTo(0f)
        staggerBudget.animateTo(1f, tween(Motion.DURATION_SLOW))
    }

    // 拖選自動捲：手指停在上下邊緣照樣捲（寫在 onDrag 裡就停了——手指不動不回調，
    // 官方博客點名的常見 bug）。速度由手勢按距邊距離給，這裡只負責轉。
    val dragAutoScrollSpeed = remember { mutableStateOf(0f) }
    LaunchedEffect(dragAutoScrollSpeed.value) {
        if (dragAutoScrollSpeed.value != 0f) {
            while (true) {
                // 同排序：封頂 20px/步，手指碰邊不飛屏。
                gridState.scrollBy(dragAutoScrollSpeed.value.coerceIn(-20f, 20f))
                delay(10)
            }
        }
    }
    // pointerInput 只 key gridState（不重啟）：集合經 ref 讀新鮮值，否則拖到一半
    // 讀到舊快照，範圍算出來是錯的。
    val dragOrderRef = rememberUpdatedState(orderForGrid)
    val selectedPagesRef = rememberUpdatedState(selectedPages)
    val setSelectedRef = rememberUpdatedState({ s: Set<Int> -> selectedPages = s })

    // 拖排序邊緣自捲：套件內建（scrollThresholdPadding 可調感應區），手寫版整段刪。

    LazyVerticalGrid(
            columns = GridCells.Adaptive(144.dp),
            state = gridState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 64.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                // 選擇模式拖選（Google 相簿／iOS 相簿同款）：點住一頁直接拖。
                // 與排序互斥——排序走每張卡的 longPressDraggableHandle，不掛容器。
                .then(
                    if (isSelectionMode) {
                        Modifier.pageGridDragSelect(
                            gridState = gridState,
                            dragOrder = dragOrderRef,
                            selectedPages = selectedPagesRef,
                            onSelectionChange = setSelectedRef,
                            haptics = haptics,
                            autoScrollSpeed = dragAutoScrollSpeed,
                            autoScrollThresholdPx = autoScrollThresholdPx
                        )
                    } else Modifier
                )
        ) {
            // key 必須是**頁碼**（每一頁一個身分），不能改成位置：套件靠 key 認出「被拖的
            // 那一頁」，位置當 key 時換位就認不出來 → 長按拖不起來（實測）。
            items(count = orderForGrid.size, key = { orderForGrid[it] }) { it ->
                val index = orderForGrid[it]
                val thumbFlow = remember(index, thumbnailVersion) {
                    pdfViewModel.getPageThumbnail(index)
                }
                val thumb by thumbFlow.collectAsState()
                val strokesFlow = remember(index) { repos.strokes.getStrokesForPage(documentUri, index) }
                val strokes by strokesFlow.collectAsState(initial = emptyList())
                val imagesFlow = remember(index) { repos.images.getForPage(documentUri, index) }
                val images by imagesFlow.collectAsState(initial = emptyList())
                val textsFlow = remember(index) { repos.texts.getForPage(documentUri, index) }
                val texts by textsFlow.collectAsState(initial = emptyList())
                // 放手後到翻正前，筆跡/圖片/文字先凍結在放手當下的樣子：
                // movePage 的 DB 交易會讓這些 flow 提早換成「新頁碼」的內容，
                // 但畫面此刻還是拖下來的順序 → 會看到筆跡先跳到別張卡上（另一種閃）。
                // remember(pendingMoveLanding) 只在狀態翻轉那次重組拍一次快照，
                // 之後 flow 再變也不會重拍；翻正（false）時自動回到即時值。
                val frozenStrokes = remember(pendingMoveLanding) { if (pendingMoveLanding) strokes else null }
                val frozenImages = remember(pendingMoveLanding) { if (pendingMoveLanding) images else null }
                val frozenTexts = remember(pendingMoveLanding) { if (pendingMoveLanding) texts else null }
                val strokesShown = frozenStrokes ?: strokes
                val imagesShown = frozenImages ?: images
                val textsShown = frozenTexts ?: texts
                val currentListIndex = it
                val isCurrent = !isSelectionMode && index == followPage
                // 選中放大必須套在「整張卡」（玻璃框＋白紙）上。
                // 舊碼只放大內層白紙 → 白紙溢出框外，看起來像破版。
                // 彈簧參數沿用 PageThumbnail 原本那組，手感才一致。
                val cardScale by animateFloatAsState(
                    targetValue = if (isCurrent) 1.06f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    ),
                    label = "GridCardScale"
                )
                // 套件 ReorderableItem 內部處理 animateItem／zIndex／位移，並回傳 isDragging。
                // 翻正那一幀把 animateItem 關掉（見上方 pendingMoveLanding 說明）：
                // 內容沒變、只有 key 換位，不該讓整片卡片滑回原位。
                ReorderableItem(
                    state = reorderState,
                    key = index,
                    animateItemModifier = if (suppressItemAnimation) Modifier else Modifier.animateItem()
                ) { isDragging ->
                    Box(
                        modifier = Modifier
                            // 觸控框要是**圓角**的：長按把手掛在整張卡上，沒有 clip 的話
                            // 觸控區是方框的四角（邊角上按得到、但看起來不對）。
                            .clip(ShapeLg)
                            // 長按整卡起拖（套件的長按把手；選擇模式/書籤過濾時不啟用）。
                            .then(
                                if (!showOnlyBookmarked && !isSelectionMode && !isPageOperationInProgress &&
                                    !isExportingSelection && !pendingMoveLanding
                                ) {
                                    Modifier.longPressDraggableHandle(
                                        onDragStarted = {
                                            reorderInitial = orderForGrid
                                            reorderStartPage = index
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDragStopped = { commitReorder() },
                                    )
                                } else Modifier
                            )
                            // 錯落入場：前 24 張依 index 延遲，之後的同時淡入（不排隊）。
                            .graphicsLayer {
                                val cap = 24f
                                val delay = (currentListIndex.toFloat().coerceAtMost(cap)) / cap
                                val t = ((staggerBudget.value - delay * 0.45f) / 0.55f).coerceIn(0f, 1f)
                                val enter = 0.92f + 0.08f * t
                                // 拖曳中不疊加選中放大（套件已自己放大），兩個 scale 會疊成 1.11。
                                val s = if (isDragging) enter else enter * cardScale
                                alpha = t
                                scaleX = s
                                scaleY = s
                            }
                            .clickable(enabled = !isDragging) {
                            if (isSelectionMode) {
                                if (index in selectedPages) selectedPages -= index
                                else selectedPages += index
                            } else {
                                coroutineScope.launch {
                                    // 先把列表中心對齊再離開網格，否則舊碼會跳回舊頁。
                                    onPageSelected(index)
                                    onBack()
                                }
                            }
                        }
                ) {
                    // 玻璃卡框 + 內嵌 8dp 白紙，跟文件庫卡片同語言。
                    //
                    // 這裡用 fauxGlassPanel（假玻璃）而不是 glassPanel：
                    // 7 欄之下可見卡片從約 8–12 張變成約 24 張，每張都開真
                    // backdrop blur 就是 24 層同時採樣+模糊，幀率會垮。
                    // ui.md 的決策表本來就寫了 fauxGlassPanel 是給「大量重複卡片」用的。
                    // 視覺差異只在 rim/sheen 的真實折射，卡片框看不出來。
                    // 真模糊留給上面那條頂欄。
                    Box(
                        modifier = Modifier
                            .fauxGlassPanel(isDarkTheme, ShapeLg)
                            .padding(6.dp)
                    ) {
                        Box {
                            PageThumbnail(
                                pageIndex = index,
                                // 拖曳預覽期間顯示**位置**（1..n 依序），放開後頁碼依位置
                                // 重編，兩者一致。書籤篩選時沒有拖曳，位置不等於頁碼 →
                                // 顯示真正的頁碼。
                                pageLabel = if (showOnlyBookmarked) index + 1 else it + 1,
                                bitmap = thumb,
                                strokes = strokesShown,
                                imageAnnotations = imagesShown,
                                textAnnotations = textsShown,
                                isSelected = index in selectedPages ||
                                    (!isSelectionMode && index == followPage),
                                isBookmarked = index in bookmarkedPages,
                                onBookmarkToggle = { newState ->
                                    pdfViewModel.toggleBookmark(documentUri, index, newState)
                                },
                                boxModifier = Modifier
                                    .fillMaxWidth()
                                    // 全網格統一用同一個頁面比例。
                                    //
                                    // 舊碼用 pdfViewModel.getPageAspectRatio(index) 各頁自己的比例，
                                    // 兩個後果（實測畫面確認）：
                                    //  1. 某頁拿到壞比例（例如寬得離譜）→ 卡片高度塌成一條。
                                    //  2. 比例不一致 → 灰邊厚薄不均、整個網格排列參差，很難看。
                                    // 頁面管理要的是「每頁一樣大、排整齊」，所以用統一的 A4 比例，
                                    // 實際頁面差異由白紙內部的 bitmap 自己留白處理。
                                    .aspectRatio(gridAspectRatio),
                                modelWidth = modelWidth,
                                modelHeight = modelHeight,
                                // 放大由整張玻璃卡負責（見上方 graphicsLayer），
                                // 這裡不能再乘一次，否則變 1.08²。
                                applySelectionScale = false
                            )
                            // 選擇態只剩頁碼徽實心化（PageThumbnail 內部）：勾選圓已刪，
                            // 整張卡點哪都一樣是 toggle，不再留第二個點位。
                        }
                    }
                    }
                }
            }
        }
    }
}

/**
 * 網格頂欄的圖示按鈕。
 *
 * 不用 M3 `IconButton`（ui.md 禁原味上屏）。`glassClickable` 已經包好
 * 掃光＋縮放＋無漣漪，所以這裡只負責排版與圖示。
 */
@Composable
private fun GridIconButton(
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    tint: Color? = null
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .glassClickable(onClick = onClick, shape = CircleShape, enabled = enabled),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint ?: glassContentColor(
                MaterialTheme.colorScheme.background.luminance() < 0.5f
            )
        )
    }
}

/**
 * 由實際 layout 量出欄數。
 *
 * 同一列的 item 共用同一個 y offset，所以取最上面一列有幾個 item 即為欄數。
 * layout 還沒量好時回傳 0，呼叫端據此跳過捲動。
 */
private fun LazyGridState.measuredColumnCount(): Int {
    val visible = layoutInfo.visibleItemsInfo
    if (visible.isEmpty()) return 0
    val topOffset = visible.minOf { it.offset.y }
    return visible.count { it.offset.y == topOffset }
}

/**
 * 選擇模式拖選（Google 相簿／iOS 相簿手感，照抄）：
 * 點住一頁直接拖，拖過的全進集合；回拖縮範圍；從已選起拖＝反選；
 * 手指到上下邊緣自動捲（越近越快）；起點給一次長按震動。
 *
 * 位置用「列表位」算範圍、再經 dragOrder 映射到頁號——書籤過濾時位不連號，
 * 直接對頁號取範圍會把藏起來的頁也選進去。
 */
private fun Modifier.pageGridDragSelect(
    gridState: LazyGridState,
    dragOrder: State<List<Int>>,
    selectedPages: State<Set<Int>>,
    onSelectionChange: State<(Set<Int>) -> Unit>,
    haptics: HapticFeedback,
    autoScrollSpeed: androidx.compose.runtime.MutableState<Float>,
    autoScrollThresholdPx: Float
): Modifier = pointerInput(gridState, dragOrder, selectedPages, onSelectionChange, haptics) {
    fun positionAt(hit: Offset): Int? =
        gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
            IntRect(info.offset, info.size).contains(
                androidx.compose.ui.unit.IntOffset(hit.x.toInt(), hit.y.toInt())
            )
        }?.index

    var anchorPos: Int? = null
    var currentPos: Int? = null
    var subtract = false
    // 本筆手勢已經動過的頁：縮範圍時要先退掉，不然只增不減。
    var applied: Set<Int> = emptySet()

    fun applyRange(toPos: Int) {
        val anchor = anchorPos ?: return
        val order = dragOrder.value
        val range = if (anchor <= toPos) anchor..toPos else toPos..anchor
        val pages = range.mapNotNull { order.getOrNull(it) }.toSet()
        var next = selectedPages.value - applied
        next = if (subtract) next - pages else next + pages
        applied = pages
        currentPos = toPos
        onSelectionChange.value(next)
    }

    detectDragGesturesAfterLongPress(
        onDragStart = { offset ->
            val pos = positionAt(offset) ?: return@detectDragGesturesAfterLongPress
            val page = dragOrder.value.getOrNull(pos) ?: return@detectDragGesturesAfterLongPress
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            anchorPos = pos
            subtract = page in selectedPages.value
            applyRange(pos)
        },
        onDragCancel = {
            anchorPos = null
            autoScrollSpeed.value = 0f
        },
        onDragEnd = {
            anchorPos = null
            autoScrollSpeed.value = 0f
        },
        onDrag = { change, _ ->
            if (anchorPos == null) return@detectDragGesturesAfterLongPress
            val distFromBottom = gridState.layoutInfo.viewportSize.height - change.position.y
            val distFromTop = change.position.y
            autoScrollSpeed.value = when {
                distFromBottom < autoScrollThresholdPx -> autoScrollThresholdPx - distFromBottom
                distFromTop < autoScrollThresholdPx -> distFromTop - autoScrollThresholdPx
                else -> 0f
            }
            positionAt(change.position)?.let { pos ->
                if (pos != currentPos) applyRange(pos)
            }
        }
    )
}