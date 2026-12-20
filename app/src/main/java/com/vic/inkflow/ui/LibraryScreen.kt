package com.vic.inkflow.ui

import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.vic.inkflow.ui.theme.Motion
import com.vic.inkflow.ui.theme.ShapeSm
import com.vic.inkflow.ui.theme.ShapeMd
import com.vic.inkflow.ui.theme.ShapeLg
import com.vic.inkflow.ui.theme.ShapeXl

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.BackHand
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vic.inkflow.R
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.Document
import com.vic.inkflow.data.FlowDocumentEntity
import com.vic.inkflow.data.Folder
import com.vic.inkflow.data.ImageAnnotation
import com.vic.inkflow.data.StrokeWithSamples
import com.vic.inkflow.data.TextAnnotation
import com.vic.inkflow.util.TrashSettings
import com.vic.inkflow.ui.backdrop.BackdropScene
import com.vic.inkflow.ui.backdrop.DuneScene
import com.vic.inkflow.ui.theme.InkFlowTheme


import com.vic.inkflow.ui.theme.Slate50
import com.vic.inkflow.ui.theme.Slate100
import com.vic.inkflow.ui.theme.Slate900
import com.vic.inkflow.ui.theme.WorkspaceDeskDark
import com.vic.inkflow.ui.theme.WorkspaceDeskLight
import com.vic.inkflow.util.PdfManager
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Volatile
private var webViewPrewarmed = false

/** 主畫面混合清單項：Flow 與一般 PDF 共存同一格/列，只靠小標註區分。 */
private sealed interface LibraryDocItem {
    val key: String
    val updatedAt: Long

    data class Pdf(val doc: Document) : LibraryDocItem {
        override val key: String = "pdf:${doc.uri}"
        override val updatedAt: Long = doc.lastOpenedAt
    }

    data class Flow(val doc: FlowDocumentEntity) : LibraryDocItem {
        override val key: String = "flow:${doc.id}"
        override val updatedAt: Long = doc.updatedAt
    }
}

@Composable
fun DocumentLibraryScreen(
    navController: NavController,
    db: AppDatabase,
    isDarkTheme: Boolean = false,
    isPowerSaver: Boolean = false,
    backdropTheme: BackdropTheme = BackdropTheme.SOFT,
    backdropKind: BackdropKind = BackdropKind.ORB,
    backdropScene: BackdropScene = DuneScene,
    backdropImageUri: android.net.Uri? = null,
    onToggleDarkTheme: () -> Unit = {}
) {
    val context = LocalContext.current
    val docViewModel: DocumentViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        factory = DocumentViewModelFactory(InkFlowRepositories(db))
    )
    val documents by docViewModel.documents.collectAsState()
    val folders by docViewModel.folders.collectAsState()
    val trashed by docViewModel.trashed.collectAsState()
    val folderOperationMessage by docViewModel.folderOperationMessage.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    // Flow 文件：Room 直連（data flow 獨立於 PDF documents，D4）
    val flowRepos = remember(db) { InkFlowRepositories(db) }
    val flowRepo = flowRepos.flowDocuments
    // Project 講義匯入：開 App 時把上次中斷的 pending 來源續跑完。
    val projectIngester = remember(context, flowRepos) { ProjectIngester(context, flowRepos) }
    val projectOverviewGenerator = remember(context, flowRepos) {
        ProjectOverviewGenerator(flowRepos, context.getSharedPreferences("inkflow_settings", 0))
    }
    LaunchedEffect(projectIngester) { runCatching { projectIngester.resumePending() } }
    // 搜尋結果計數也要算 Flow（Flow 專區在 Home 頁籤與 PDF 並列顯示）。
    val flowDocs by flowRepo.observeAlive().collectAsState(initial = emptyList())
    val trashedFlowDocs by flowRepo.observeTrashed().collectAsState(initial = emptyList())
    val createFlowAndOpen: () -> Unit = {
        scope.launch {
            runCatching { flowRepo.create("未命名") }
                .onSuccess { doc -> navController.navigate("flow/${doc.id}") }
                .onFailure { e ->
                    android.widget.Toast.makeText(context, "建立 Flow 文件失敗：${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
        }
    }
    var showFabMenu by remember { mutableStateOf(false) }
    var showNewDocSizeDialog by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var createFolderInput by rememberSaveable { mutableStateOf("") }
    var isMergingPdfs by remember { mutableStateOf(false) }
    var mergeTotal by remember { mutableStateOf(0) }
    // 多選合併待確認順序：第 1 項在成品最上方。SAF 回傳順序≠點選順序，故合併前讓用戶確認。
    var mergeOrder by remember { mutableStateOf<List<Pair<Uri, String>>>(emptyList()) }
    var showMergeOrderDialog by remember { mutableStateOf(false) }
    // 每屏一個 HazeState（對話框穿窗共用同一個，放前面讓 dialogs 也吃得到）
    val libraryHazeState = rememberHazeState()
    // 畫面內玻璃專屬 state：只餵背景層，玻璃自己不在來源裡 → 沒有 self-feedback。
    // libraryHazeState（root）保留給對話框跨視窗採樣，那條路本來就正常，別動。
    val libraryChromeHaze = rememberHazeState()

    // Chromium 預熱：編輯器 AI 面板首建 WebView 會卡主執行緒數百毫秒，
    // 那幾百毫秒正好把玻璃採樣空窗的那幀凍在蟳幕上 = 黑閃。書庫閒置 2s 後先建一個即丟，
    // 之後編輯器裡就是熱的。一個進程只跑一次。
    val appContext = context.applicationContext
    LaunchedEffect(Unit) {
        delay(2000)
        if (!webViewPrewarmed) {
            webViewPrewarmed = true
            runCatching {
                android.webkit.WebView(appContext).destroy()
            }
        }
    }

    LaunchedEffect(folderOperationMessage) {
        val message = folderOperationMessage ?: return@LaunchedEffect
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        docViewModel.consumeFolderOperationMessage()
    }

    AnimatedDialog(visible = isMergingPdfs) {
        GlassDialogCustom(
            onDismissRequest = {},
            isDark = isDarkTheme,
            hazeState = libraryHazeState,
            title = { Text("合併 PDF") },
            text = { Text("正在按確認順序合併 $mergeTotal 份文件，請稍候…") },
            buttons = {}
        )
    }

    AnimatedDialog(visible = showMergeOrderDialog) {
        GlassDialogCustom(
            onDismissRequest = {
                showMergeOrderDialog = false
                mergeOrder = emptyList()
            },
            isDark = isDarkTheme,
            hazeState = libraryHazeState,
            title = { Text("合併順序") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("第 1 項會在成品最上方。如系統回傳順序不對，請先調好再合併。")
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        mergeOrder.forEachIndexed { index, (_, name) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${index + 1}.",
                                    modifier = Modifier.width(28.dp)
                                )
                                Text(
                                    text = name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                GlassTextButton(
                                    text = "上移",
                                    enabled = index > 0,
                                    onClick = {
                                        mergeOrder = mergeOrder.toMutableList().also {
                                            val tmp = it[index - 1]
                                            it[index - 1] = it[index]
                                            it[index] = tmp
                                        }
                                    }
                                )
                                GlassTextButton(
                                    text = "下移",
                                    enabled = index < mergeOrder.size - 1,
                                    onClick = {
                                        mergeOrder = mergeOrder.toMutableList().also {
                                            val tmp = it[index + 1]
                                            it[index + 1] = it[index]
                                            it[index] = tmp
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            },
            buttons = {
                GlassTextButton(
                    text = "取消",
                    onClick = {
                        showMergeOrderDialog = false
                        mergeOrder = emptyList()
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                GlassTextButton(
                    text = "合併",
                    onClick = {
                        val ordered = mergeOrder.map { it.first }
                        showMergeOrderDialog = false
                        mergeOrder = emptyList()
                        mergeTotal = ordered.size
                        isMergingPdfs = true
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                val (mergedUri, failed, baseName) = PdfManager.mergePdfs(context, ordered)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    isMergingPdfs = false
                                    if (mergedUri != null) {
                                        docViewModel.recordOpened(mergedUri.toString(), baseName ?: "合併筆記")
                                        val encodedUri = URLEncoder.encode(mergedUri.toString(), StandardCharsets.UTF_8.toString())
                                        navController.navigate("editor/$encodedUri")
                                    } else {
                                        android.widget.Toast.makeText(context, "合併失敗，請重試", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    if (failed.isNotEmpty()) {
                                        android.widget.Toast.makeText(context, "有 ${failed.size} 份無法加入已跳過", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            } catch (e: Exception) {
                                // 例外若逃出去，isMergingPdfs 永遠是 true，而這個對話框不可關閉
                                // （onDismissRequest = {}、buttons = {}）→ 整個書庫卡死。
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    isMergingPdfs = false
                                    android.widget.Toast.makeText(
                                        context,
                                        "合併失敗：${e.message ?: e::class.simpleName}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                )
            }
        )
    }

    AnimatedDialog(visible = showCreateFolderDialog) {
        GlassDialogCustom(
            onDismissRequest = { showCreateFolderDialog = false },
            isDark = isDarkTheme,
            hazeState = libraryHazeState,
            title = { Text("建立新專案") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = createFolderInput,
                    onValueChange = { createFolderInput = it },
                    singleLine = true,
                    label = { Text("專案名稱") },
                    colors = glassFieldColors(isDarkTheme),
                    shape = ShapeLg,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            buttons = {
                GlassTextButton(
                    text = "取消",
                    onClick = { showCreateFolderDialog = false },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                GlassTextButton(
                    text = "建立",
                    onClick = {
                        val name = createFolderInput.trim()
                        if (name.isNotEmpty()) {
                            docViewModel.createFolder(name)
                            createFolderInput = ""
                            showCreateFolderDialog = false
                        }
                    },
                    enabled = createFolderInput.trim().isNotEmpty()
                )
            }
        )
    }

    if (showNewDocSizeDialog) {
        NewDocPaperSizeDialog(
            onDismiss = { showNewDocSizeDialog = false },
            hazeState = libraryHazeState,
            onCreate = { widthPt, heightPt ->
                showNewDocSizeDialog = false
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val newUri = PdfManager.createBlankPdf(context, widthPt, heightPt)
                    if (newUri != null) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            docViewModel.recordOpened(newUri.toString(), "未命名筆記")
                            val encodedUri = URLEncoder.encode(newUri.toString(), StandardCharsets.UTF_8.toString())
                            navController.navigate("editor/$encodedUri")
                        }
                    } else {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            android.widget.Toast.makeText(context, "無法建立空白筆記", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        )
    }

    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            if (uris.size == 1) {
                val uri = uris.first()
                val name = context.contentResolver.query(
                    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment ?: "Untitled"
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val copiedUri = PdfManager.copyPdfToAppDir(context, uri)
                    if (copiedUri != null) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            docViewModel.recordOpened(copiedUri.toString(), name)
                            val encodedUri = URLEncoder.encode(copiedUri.toString(), StandardCharsets.UTF_8.toString())
                            navController.navigate("editor/$encodedUri")
                        }
                    } else {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            android.widget.Toast.makeText(context, "無法複製 PDF，請重試", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                return@rememberLauncherForActivityResult
            }
            // 多份：SAF 回傳順序≠點選順序，先讓用戶確認順序再合併。
            // 檔名在主執行緒同步解析（contentResolver.query 很快，幾份而已）。
            mergeOrder = uris.map { uri ->
                val name = context.contentResolver.query(
                    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment ?: "未命名"
                uri to name
            }
            showMergeOrderDialog = true
        }
    )

    // Vivid brand gradient for the FAB / logo (never animated — static)
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val brandGradient = remember(primaryColor, secondaryColor) {
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(primaryColor, secondaryColor)
        )
    }

    var selectedNavIndex by remember { mutableStateOf(0) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // 保留天數在進入垃圾桶時重讀：設定頁改完回來，倒數要立刻正確。
    var trashRetentionDays by remember { mutableStateOf(TrashSettings.retentionDays(context)) }
    LaunchedEffect(selectedNavIndex) {
        if (selectedNavIndex == 3) trashRetentionDays = TrashSettings.retentionDays(context)
    }
    val normalizedQuery = searchQuery.trim()

    fun moveToTrash(uri: String) {
        docViewModel.moveToTrash(uri)
        scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = "已移入垃圾桶",
                actionLabel = "復原",
                withDismissAction = true,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                docViewModel.restoreFromTrash(uri)
            }
        }
    }
    val filteredDocs = remember(documents, normalizedQuery, selectedNavIndex) {
        documents.filter { doc ->
            val matchesQuery = normalizedQuery.isEmpty() || doc.displayName.contains(normalizedQuery, ignoreCase = true)
            val matchesTab = when (selectedNavIndex) {
                1 -> true
                2 -> doc.isFavorite
                else -> true // Home
            }
            matchesQuery && matchesTab
        }
    }
    // Flow 文件：不再獨立成區，與一般文件同清單共存（只在卡片上標註 Flow）。
    val favoriteFlowDocs = remember(flowDocs) { flowDocs.filter { it.isFavorite } }
    val flowDocsForLibrary = remember(flowDocs, normalizedQuery) {
        if (normalizedQuery.isEmpty()) flowDocs
        else flowDocs.filter { it.title.contains(normalizedQuery, ignoreCase = true) }
    }
    val libraryItems = remember(filteredDocs, flowDocsForLibrary, favoriteFlowDocs, selectedNavIndex, normalizedQuery) {
        if (selectedNavIndex == 1 || selectedNavIndex == 3) emptyList()
        else {
            val flows = when (selectedNavIndex) {
                2 -> if (normalizedQuery.isEmpty()) favoriteFlowDocs
                else favoriteFlowDocs.filter { it.title.contains(normalizedQuery, ignoreCase = true) }
                else -> flowDocsForLibrary
            }
            (filteredDocs.map { LibraryDocItem.Pdf(it) } + flows.map { LibraryDocItem.Flow(it) })
                .sortedByDescending { it.updatedAt }
        }
    }
    val knownFolderIds = remember(folders) { folders.map { it.id }.toHashSet() }
    val uncategorizedFlowDocs = remember(flowDocsForLibrary, knownFolderIds) {
        flowDocsForLibrary.filter { it.folderId == null || it.folderId !in knownFolderIds }
    }
    val flowDocsByFolder = remember(flowDocsForLibrary, knownFolderIds) {
        flowDocsForLibrary
            .filter { it.folderId != null && it.folderId in knownFolderIds }
            .groupBy { it.folderId!! }
    }
    // 最上層資料夾＝專案，底下可再巢狀分類資料夾；壞資料（孤兒／成環）用 effectiveFolderParents 收成頂層。
    val folderTree = remember(folders, documents, normalizedQuery, flowDocsByFolder) {
        val docsByFolder = documents.groupBy { it.folderId }
        val parents = effectiveFolderParents(folders)
        val childrenByParent = folders.groupBy { parents[it.id] }
        val order = compareBy<Folder>({ it.sortOrder }, { it.name.lowercase() })
        fun build(folder: Folder): FolderNode? {
            val docs = docsByFolder[folder.id].orEmpty()
            val flowCount = flowDocsByFolder[folder.id].orEmpty().size
            val childNodes = childrenByParent[folder.id].orEmpty()
                .sortedWith(order)
                .mapNotNull { build(it) }
            if (normalizedQuery.isEmpty()) return FolderNode(folder, docs, childNodes)
            val matchedDocs = docs.filter { it.displayName.contains(normalizedQuery, ignoreCase = true) }
            val folderMatches = folder.name.contains(normalizedQuery, ignoreCase = true)
            return if (matchedDocs.isNotEmpty() || flowCount > 0 || folderMatches || childNodes.isNotEmpty()) {
                FolderNode(folder, matchedDocs, childNodes)
            } else {
                null
            }
        }
        childrenByParent[null].orEmpty().sortedWith(order).mapNotNull { build(it) }
    }
    val uncategorizedDocs = remember(folders, documents, normalizedQuery) {
        documents.filter { doc ->
            val matchesQuery = normalizedQuery.isEmpty() || doc.displayName.contains(normalizedQuery, ignoreCase = true)
            val noFolder = doc.folderId == null || doc.folderId !in knownFolderIds
            matchesQuery && noFolder
        }
    }
    val folderDocumentsCount = remember(folderTree, flowDocsByFolder) {
        fun count(nodes: List<FolderNode>): Int = nodes.sumOf { node ->
            node.documents.size +
                flowDocsByFolder[node.folder.id].orEmpty().size +
                count(node.children)
        }
        count(folderTree)
    }
    val visibleDocumentCount = when (selectedNavIndex) {
        1 -> folderDocumentsCount + uncategorizedDocs.size + uncategorizedFlowDocs.size
        2, 0 -> libraryItems.size
        3 -> trashed.count {
            normalizedQuery.isEmpty() || it.document.displayName.contains(normalizedQuery, ignoreCase = true)
        } + trashedFlowDocs.count {
            normalizedQuery.isEmpty() || it.title.contains(normalizedQuery, ignoreCase = true)
        }
        else -> libraryItems.size
    }
    var isGridView by rememberSaveable { mutableStateOf(true) }

    // Outer Box does NOT read any animated State, so it never recomposes at 60 fps.
    // The animated backdrop is the `InkBackdrop` composable at the root, which keeps
    // its per-frame tick inside its own Canvas rather than in this composition.
    //
    // (This used to say the gradient was drawn by "the isolated
    // AnimatedGradientBackground child". No such child existed — the function lived
    // in LibraryBackground.kt with zero call sites, and that file has been deleted.)
    val gridScrollState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val listScrollState = rememberLazyListState()
    // 屏根標記 source：對話框穿窗（Sources）採到整屏，不只背景。
    // 自糊由 haze 排除效果節點（有回授假影就退回只標背景）。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .hazeSource(libraryHazeState)
    ) {
        // 深空單一背景：三類在此分流（泡泡／特效／圖片），靜模式凍結首幀
        InkBackdrop(
            kind = backdropKind,
            orbTheme = backdropTheme,
            scene = backdropScene,
            imageUri = backdropImageUri,
            static = isPowerSaver,
            isDarkTheme = isDarkTheme,
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(libraryHazeState)      // 對話框跨視窗（整屏）
                .hazeSource(libraryChromeHaze),   // 畫面內玻璃（只有背景層）
            orbCount = 12
        )

    // 全蟳幕：狀態列已藏，不再留白
    Row(
        modifier = Modifier.fillMaxSize()
    ) {
        // 左側浮動玻璃 Dock：整顆圓角玻璃膠囊，四周留白透光斑，
        // 跟工具列藥丸同一語言，不再是一整條貼邊深色板
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxHeight()
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp)
                .width(76.dp)
                .glassPanel(libraryChromeHaze, isDarkTheme, ShapeMd)
                .padding(vertical = 8.dp)
        ) {
            Spacer(Modifier.height(8.dp))
            // Brand mark — app 圖示，全白底、放大填滿圓形。
            // 用 foreground（前景圖）而不是 mipmap/ic_launcher：後者被 debug 軌覆寫成
            // 橘底，會讓同一個品牌標記在 debug/release 長相不同；前景圖兩軌一致。
            // 前景圖畫在 108dp 畫布中央約 66%（adaptive icon 安全區），直接塞進 40dp
            // 圓形會讓圖只佔中間約 26dp、看起來很小，所以畫成 60dp 再被圓形裁掉外圈，
            // 圖案才會填滿整顆圓（跟 icon 在啟動器上被遮罩裁切的視覺一致）。
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.White, CircleShape)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(R.mipmap.ic_launcher_foreground),
                    contentDescription = "InkFlow",
                    modifier = Modifier.size(60.dp),
                    contentScale = ContentScale.Fit
                )
            }
            Spacer(Modifier.height(16.dp))
            // Nav items — 自繪玻璃藥丸，取代 M3 實心 indicator
            GlassRailItem(
                selected = selectedNavIndex == 0,
                onClick = { selectedNavIndex = 0 },
                icon = Icons.Outlined.Home,
                label = "首頁",
                hazeState = libraryChromeHaze,
                isDarkTheme = isDarkTheme
            )
            GlassRailItem(
                selected = selectedNavIndex == 1,
                onClick = { selectedNavIndex = 1 },
                icon = Icons.Outlined.Folder,
                label = "專案",
                hazeState = libraryChromeHaze,
                isDarkTheme = isDarkTheme
            )
            GlassRailItem(
                selected = selectedNavIndex == 2,
                onClick = { selectedNavIndex = 2 },
                icon = Icons.Outlined.Star,
                label = "收藏",
                hazeState = libraryChromeHaze,
                isDarkTheme = isDarkTheme
            )
            GlassRailItem(
                selected = selectedNavIndex == 3,
                onClick = { selectedNavIndex = 3 },
                icon = Icons.Outlined.Delete,
                label = "垃圾桶",
                hazeState = libraryChromeHaze,
                isDarkTheme = isDarkTheme
            )
            Spacer(Modifier.weight(1f))
            // 靜模式快捷已移除（跟編輯器工具列同一條理由）：它是設定，不是每天要按的工具；
            // 功能仍在「設定 → 外觀 → 靜模式」。省下的位置留給下面兩顆真正會用的。
            // Dark / Light mode toggle（Dock 自繪無 M3 contentColor，需顯式 tint）
            IconButton(onClick = onToggleDarkTheme) {
                Icon(
                    imageVector = if (isDarkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                    contentDescription = "切換主題",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // Settings
            IconButton(onClick = { navController.navigate("settings") }) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = "設定",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        Scaffold(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                LibraryHeroPanel(
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    isDarkTheme = isDarkTheme,
                    isGridView = isGridView,
                    onToggleGridView = { isGridView = !isGridView },
                    selectedNavIndex = selectedNavIndex,
                    onCreateFolder = { showCreateFolderDialog = true },
                    hazeState = libraryChromeHaze
                )
            },
            floatingActionButton = {
                DocumentLibraryFab(
                    brandGradient = brandGradient,
                    showFabMenu = showFabMenu,
                    onToggleMenu = { showFabMenu = !showFabMenu },
                    onDismissMenu = { showFabMenu = false },
                    isDarkTheme = isDarkTheme,
                    hazeState = libraryChromeHaze,
                    onOpenPdf = {
                        showFabMenu = false
                        pdfLauncher.launch(arrayOf("application/pdf"))
                    },
                    onCreateBlank = {
                        showFabMenu = false
                        showNewDocSizeDialog = true
                    },
                    onCreateFlow = {
                        showFabMenu = false
                        createFlowAndOpen()
                    },
                    onCreateFolder = {
                        showFabMenu = false
                        showCreateFolderDialog = true
                    }
                )
            }
        ) { innerPadding ->
            // 內容層不再當 hazeSource，避免自己糊自己；只有背景 Aurora 是 source
            Column(
                modifier = Modifier
                    .padding(innerPadding)
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
            ) {
                AnimatedVisibility(
                    visible = normalizedQuery.isNotEmpty(),
                    enter = fadeIn(tween(220)) + expandVertically(tween(240)),
                    exit = fadeOut(tween(180)) + shrinkVertically(tween(200))
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 12.dp)
                            .glassPanel(libraryChromeHaze, isDarkTheme, ShapeMd),
                        color = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = ShapeMd,
                        border = null
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "搜尋結果",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "\"$normalizedQuery\" 對應 ${visibleDocumentCount} 份筆記",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { searchQuery = "" }) {
                                Text("清除搜尋")
                            }
                        }
                    }
                }

                // Flow 不再獨立成專區：與 PDF 混在同一個清單/網格，由卡片上的小標註區分。

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (selectedNavIndex == 3) {
                    LibraryTrashView(
                        trashed = trashed,
                        trashedFlows = trashedFlowDocs,
                        searchQuery = normalizedQuery,
                        retentionDays = trashRetentionDays,
                        docViewModel = docViewModel,
                        context = context,
                        onRestore = { uri -> docViewModel.restoreFromTrash(uri) },
                        onPurge = { uri -> docViewModel.purge(context, uri) },
                        onRestoreFlow = { id ->
                            scope.launch { runCatching { flowRepo.restore(id) } }
                        },
                        onPurgeFlow = { id ->
                            scope.launch { runCatching { flowRepo.purge(id) } }
                        },
                        onPurgeAll = {
                            trashed.forEach { docViewModel.purge(context, it.document.uri) }
                            trashedFlowDocs.forEach { flow ->
                                scope.launch { runCatching { flowRepo.purge(flow.id) } }
                            }
                        },
                        isDarkTheme = isDarkTheme,
                        brandGradient = brandGradient,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (selectedNavIndex == 1) {
                    if (folders.isEmpty() && uncategorizedDocs.isEmpty() && uncategorizedFlowDocs.isEmpty()) {
                        LibraryEmptyState(
                            modifier = Modifier.fillMaxSize(),
                            brandGradient = brandGradient,
                            isSearchActive = normalizedQuery.isNotEmpty(),
                            searchQuery = normalizedQuery,
                            onClearSearch = { searchQuery = "" },
                            onOpenPdf = { pdfLauncher.launch(arrayOf("application/pdf")) },
                            onCreateBlank = { showNewDocSizeDialog = true },
                            hazeState = libraryChromeHaze,
                            isDarkTheme = isDarkTheme
                        )
                    } else {
                        FolderGroupedDocumentsView(
                            folderTree = folderTree,
                            uncategorizedDocs = uncategorizedDocs,
                            availableFolders = folders,
                            docViewModel = docViewModel,
                            context = context,
                            onOpenDocument = { uri ->
                                val encodedUri = URLEncoder.encode(uri, StandardCharsets.UTF_8.toString())
                                navController.navigate("editor/$encodedUri")
                            },
                            onDelete = { uri -> moveToTrash(uri) },
                            onFavoriteToggle = { uri, isFav -> docViewModel.toggleFavorite(uri, isFav) },
                            onRename = { uri, newName -> docViewModel.rename(uri, newName) },
                            onMoveToFolder = { uri, folderId -> docViewModel.moveDocumentToFolder(uri, folderId) },
                            onCreateFolder = { folderName, parentId -> docViewModel.createFolder(folderName, parentId) },
                            onRenameFolder = { folderId, newName -> docViewModel.renameFolder(folderId, newName) },
                            onDeleteFolder = { folderId -> docViewModel.deleteFolder(folderId) },
                            onMoveFolder = { folderId, moveUp -> docViewModel.moveFolder(folderId, moveUp) },
                            onMoveFolderToParent = { folderId, targetParentId ->
                                docViewModel.moveFolderToParent(folderId, targetParentId)
                            },
                            hazeState = libraryChromeHaze,
                            isDarkTheme = isDarkTheme,
                            flowRepository = flowRepo,
                            flowDocsByFolder = flowDocsByFolder,
                            uncategorizedFlowDocs = uncategorizedFlowDocs,
                            onOpenFlow = { id -> navController.navigate("flow/$id") },
                            projectIngester = projectIngester,
                            projectSources = flowRepos.projectSources,
                            projectOverviews = flowRepos.projectOverviews,
                            projectOverviewGenerator = projectOverviewGenerator
                        )
                    }
                } else if (libraryItems.isEmpty()) {
                    LibraryEmptyState(
                        modifier = Modifier.fillMaxSize(),
                        brandGradient = brandGradient,
                        isSearchActive = normalizedQuery.isNotEmpty(),
                        searchQuery = normalizedQuery,
                        onClearSearch = { searchQuery = "" },
                        onOpenPdf = { pdfLauncher.launch(arrayOf("application/pdf")) },
                        onCreateBlank = { showNewDocSizeDialog = true },
                        hazeState = libraryChromeHaze,
                        isDarkTheme = isDarkTheme
                    )
                } else {
                    // grid/list：PDF 與 Flow 共存同一清單，只靠卡片上的小標註區分。
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(1f)) {
                    // 入場動畫：一支 screen-level 預算＋每張卡純算式（graphicsLayer 合成器層）。
                    //
                    // 之前是每張卡各開 LaunchedEffect(delay)→visible=true＋AnimatedVisibility。
                    // N 個延遲寫入在 measure/layout 途中觸發 composition，撞上 focus 搜尋
                    // 的預組件就是 ComposeRuntimeError "pending composition has not been
                    // applied"（dropbox 10/09 起 7 次同簽名＝主畫面崩潰）。解法抄
                    // SidebarPageGrid：全程只動 graphicsLayer，不觸發 measure／重排、
                    // 不開逐項協程。參數與舊動畫同（300ms 本體＋60ms stagger，上限 8 張）；
                    // 位移用固定 56px（舊版是半卡高，graphicsLayer 裡量不到卡高，
                    // 取中間值保證 sequential 看得出來）。
                    //
                    // 入場只演一次：rememberSaveable 在 pop 回來（backstack 恢復）時還在，
                    // 所以從文件回來不再重播。重播會跟 pop 轉場＋縮圖重訂閱＋編輯器
                    // teardown（PdfViewModel 的點陣快取整批變垃圾待 GC）擠在同一時刻，
                    // 正是「剛開不卡、回來卡」的那一坨。冷啟動照常演。
                    var entrancePlayed by rememberSaveable { mutableStateOf(false) }
                    val entranceBudget = remember { Animatable(0f) }
                    LaunchedEffect(entranceBudget) {
                        if (entrancePlayed) {
                            entranceBudget.snapTo(1f)
                        } else {
                            entranceBudget.animateTo(1f, tween(LIBRARY_ENTRANCE_WINDOW_MS))
                            entrancePlayed = true
                        }
                    }
                    val entranceShiftPx = with(LocalDensity.current) { 56.dp.toPx() }
                    if (isGridView) {
                        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                            columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(minSize = 180.dp),
                            state = gridScrollState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            items(libraryItems.size, key = { libraryItems[it].key }) { index ->
                                val item = libraryItems[index]
                                val coverBitmap = if (item is LibraryDocItem.Pdf) {
                                    docViewModel.getDocumentThumbnail(context, item.doc.uri).collectAsState().value
                                } else null
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        val t = libraryEntranceT(entranceBudget.value, index)
                                        alpha = t
                                        translationY = (1f - t) * entranceShiftPx
                                        val s = 0.96f + 0.04f * t
                                        scaleX = s
                                        scaleY = s
                                    }
                                ) {
                                    when (item) {
                                        is LibraryDocItem.Pdf -> {
                                            val doc = item.doc
                                            DocumentCard(
                                                document = doc,
                                                coverBitmap = coverBitmap,
                                                availableFolders = folders,
                                                onClick = {
                                                    val encodedUri = URLEncoder.encode(doc.uri, StandardCharsets.UTF_8.toString())
                                                    navController.navigate("editor/$encodedUri")
                                                },
                                                onDelete = { moveToTrash(doc.uri) },
                                                onFavoriteToggle = { isFav -> docViewModel.toggleFavorite(doc.uri, isFav) },
                                                onRename = { newName -> docViewModel.rename(doc.uri, newName) },
                                                onMoveToFolder = { folderId -> docViewModel.moveDocumentToFolder(doc.uri, folderId) },
                                                onCreateFolder = { folderName -> docViewModel.createFolder(folderName) },
                                                // 卡片實底：每卡一個即時模糊是滾動卡頓主因
                                                hazeState = null,
                                                isDarkTheme = isDarkTheme
                                            )
                                        }
                                        is LibraryDocItem.Flow -> {
                                            val flow = item.doc
                                            FlowDocGridCard(
                                                doc = flow,
                                                repository = flowRepo,
                                                availableFolders = folders,
                                                isDarkTheme = isDarkTheme,
                                                onOpen = { navController.navigate("flow/${flow.id}") }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        androidx.compose.foundation.lazy.LazyColumn(
                            state = listScrollState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(top = 6.dp, bottom = 120.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(libraryItems.size, key = { libraryItems[it].key }) { index ->
                                val item = libraryItems[index]
                                val coverBitmap = if (item is LibraryDocItem.Pdf) {
                                    docViewModel.getDocumentThumbnail(context, item.doc.uri).collectAsState().value
                                } else null
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        val t = libraryEntranceT(entranceBudget.value, index)
                                        alpha = t
                                        translationY = (1f - t) * entranceShiftPx
                                        val s = 0.96f + 0.04f * t
                                        scaleX = s
                                        scaleY = s
                                    }
                                ) {
                                    when (item) {
                                        is LibraryDocItem.Pdf -> {
                                            val doc = item.doc
                                            DocumentListRow(
                                                document = doc,
                                                coverBitmap = coverBitmap,
                                                availableFolders = folders,
                                                onClick = {
                                                    val encodedUri = URLEncoder.encode(doc.uri, StandardCharsets.UTF_8.toString())
                                                    navController.navigate("editor/$encodedUri")
                                                },
                                                onDelete = { moveToTrash(doc.uri) },
                                                onFavoriteToggle = { isFav -> docViewModel.toggleFavorite(doc.uri, isFav) },
                                                onRename = { newName -> docViewModel.rename(doc.uri, newName) },
                                                onMoveToFolder = { folderId -> docViewModel.moveDocumentToFolder(doc.uri, folderId) },
                                                onCreateFolder = { folderName -> docViewModel.createFolder(folderName) },
                                                // 列表行實底：同卡片
                                                hazeState = null,
                                                isDarkTheme = isDarkTheme
                                            )
                                        }
                                        is LibraryDocItem.Flow -> {
                                            val flow = item.doc
                                            FlowDocListRow(
                                                doc = flow,
                                                repository = flowRepo,
                                                availableFolders = folders,
                                                isDarkTheme = isDarkTheme,
                                                onOpen = { navController.navigate("flow/${flow.id}") }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                        }
                    }
                }
            }
            }
        }
    }   // close inner Row
    }   // close outer Box (background + gradient overlay)
}


/**
 * 書庫卡片入場錯落的進度函數（純函數，可測）。
 *
 * 預算 0→1 跑完總窗 [LIBRARY_ENTRANCE_WINDOW_MS]；前 [LIBRARY_ENTRANCE_CAP] 張卡
 * 各延遲 [LIBRARY_ENTRANCE_STAGGER_MS]，本體 [LIBRARY_ENTRANCE_BODY_MS]。
 * 參數與舊 AnimatedVisibility（tween 300＋60ms stagger，上限 8 張）同，
 * 所以視覺語言不變，只是驅動方式從「N 個協程寫 state」換成「一支預算純算式」。
 */
internal const val LIBRARY_ENTRANCE_BODY_MS = 300
internal const val LIBRARY_ENTRANCE_STAGGER_MS = 60
internal const val LIBRARY_ENTRANCE_CAP = 8
internal const val LIBRARY_ENTRANCE_WINDOW_MS =
    LIBRARY_ENTRANCE_BODY_MS + LIBRARY_ENTRANCE_CAP * LIBRARY_ENTRANCE_STAGGER_MS

internal fun libraryEntranceT(budget: Float, index: Int): Float {
    val window = LIBRARY_ENTRANCE_WINDOW_MS.toFloat()
    val delay = (index.coerceAtMost(LIBRARY_ENTRANCE_CAP) * LIBRARY_ENTRANCE_STAGGER_MS) / window
    return ((budget - delay) / (LIBRARY_ENTRANCE_BODY_MS / window)).coerceIn(0f, 1f)
}

@Composable
internal fun GlassRailItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    hazeState: dev.chrisbanes.haze.HazeState,
    isDarkTheme: Boolean
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .padding(vertical = 4.dp)
            .then(
                if (selected) Modifier.glassPanel(hazeState, isDarkTheme, CircleShape)
                else Modifier
            )
            .glassClickable(onClick = onClick, shape = CircleShape)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

data class FolderNode(
    val folder: Folder,
    val documents: List<Document>,
    val children: List<FolderNode>
)
