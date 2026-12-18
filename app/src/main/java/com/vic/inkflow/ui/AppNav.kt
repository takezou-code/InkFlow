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
import androidx.compose.animation.slideInVertically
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.preferredFrameRate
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
import androidx.compose.ui.graphics.toArgb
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
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vic.inkflow.R
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.Document
import com.vic.inkflow.data.Folder
import com.vic.inkflow.data.ImageAnnotation
import com.vic.inkflow.data.StrokeWithSamples
import com.vic.inkflow.data.TextAnnotation
import com.vic.inkflow.ui.backdrop.BackdropScene
import com.vic.inkflow.ui.backdrop.DuneScene
import com.vic.inkflow.ui.backdrop.backdropSceneOf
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

// --- 1. App Navigation ---
/** 靜模式（流光/靜總開關）prefs key，全 App 唯一名。 */
const val KEY_POWER_SAVER = "power_saver"
/** 使用者手動切過靜模式：記住就不再被低電量自動切覆蓋。 */
private const val KEY_POWER_SAVER_MANUAL = "power_saver_manual"
/** 目前這個靜模式是低電量自動切的（不是使用者按的）。 */
private const val KEY_POWER_SAVER_AUTO = "power_saver_auto"
/** 低於此電量自動進靜／高於或等於此電量（且已插電或回升）自動回流光，中間留遲滯不跳。 */
private const val AUTO_QUIET_ENTER = 20
private const val AUTO_QUIET_EXIT = 30
@Composable
fun InkLayerApp(db: AppDatabase) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("inkflow_settings", 0) }
    
    var themeModeStr by rememberSaveable(prefs) { mutableStateOf(prefs.getString("theme_mode", ThemeMode.SYSTEM.name) ?: ThemeMode.SYSTEM.name) }
    val themeMode = ThemeMode.values().find { it.name == themeModeStr } ?: ThemeMode.SYSTEM
    val isSystemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val isDarkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    // 主題重點色（accent）：全 App 唯一來源。存 ARGB，改一次就重建整份 scheme。
    // 這是「所有重點色 UI 共用同一變數」的入口——設定頁只是呼叫 setAccent。
    var accentArgb by rememberSaveable(prefs) {
        mutableIntStateOf(prefs.getInt("theme_accent", com.vic.inkflow.ui.theme.DefaultAccentColor.toArgb()))
    }
    val accentColor = Color(accentArgb)
    fun setAccent(color: Color) {
        accentArgb = color.toArgb()
        prefs.edit().putInt("theme_accent", accentArgb).apply()
    }

    // 流光／輕量渲染總開關：關＝流光（預設），開＝靜。往下透 isPowerSaver，各層內部分支。
    // 預設靜態：backdrop aurora 是解場用的裝飾，不值得用常駐 45fps 渲染去換（見 2026-11-15 閃退調查）。
    // 使用者可在設定裡打開「流光效果」隨時換回來；KEY_POWER_SAVER_MANUAL 不受影響。
    var powerSaver by rememberSaveable(prefs) { mutableStateOf(prefs.getBoolean(KEY_POWER_SAVER, true)) }
    // byUser＝使用者自己按的（記住就不被低電量自動切覆蓋）；自動切不記。
    // 手動改過就順手清掉 auto：否則「低電量自動切進來」的旗標會留著干擾下一次判斷。
    fun setPowerSaver(v: Boolean, byUser: Boolean = true, from: String = "unknown") {
        powerSaver = v
        prefs.edit().putBoolean(KEY_POWER_SAVER, v).apply()
        if (byUser) {
            prefs.edit()
                .putBoolean(KEY_POWER_SAVER_MANUAL, true)
                .putBoolean(KEY_POWER_SAVER_AUTO, false)
                .apply()
        }
        com.vic.inkflow.util.AutoBackupScheduler.setQuiet(context, v)
    }

    // 低電量自動切靜：非充電且 <20% 進靜、充電或 >30% 回流光（遲滯不來回跳）。
    // 使用者手動切過就不再自動接管。
    DisposableEffect(Unit) {
        // 電量與充電狀態一律從同一顆 sticky ACTION_BATTERY_CHANGED 讀。
        // 舊碼用 `registerReceiver(null, ACTION_POWER_CONNECTED)` 當充電偵測，
        // 但那個 action 不是 sticky → 幾乎永遠回 null，等於充電永遠不算數。
        fun batteryState(): Pair<Int, Boolean> {
            val i = context.registerReceiver(
                null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
            ) ?: return -1 to false
            val lv = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val sc = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
            val pct = if (lv >= 0 && sc > 0) lv * 100 / sc else -1
            val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
            val status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val charging = plugged ||
                status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
            return pct to charging
        }
        fun toast(msg: String) {
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, intent: android.content.Intent?) {
                val (pct, chg) = batteryState()
                if (pct < 0) return
                val auto = prefs.getBoolean(KEY_POWER_SAVER_AUTO, false)
                val manual = prefs.getBoolean(KEY_POWER_SAVER_MANUAL, false)
                // 20% 以下進靜、30% 以上或充電回流（20–30% 是遲滯區間，不動作）
                if (!chg && pct <= AUTO_QUIET_ENTER) {
                    if (!powerSaver && !manual && !auto) {
                        prefs.edit().putBoolean(KEY_POWER_SAVER_AUTO, true).apply()
                        setPowerSaver(true, byUser = false, from = "battery-low")
                        toast("電量 $pct%，已切到靜模式")
                    }
                } else if (chg || pct >= AUTO_QUIET_EXIT) {
                    if (powerSaver && auto) {
                        prefs.edit().putBoolean(KEY_POWER_SAVER_AUTO, false).apply()
                        setPowerSaver(false, byUser = false, from = if (chg) "charging" else "battery-recovered")
                        toast("電量回來了，已切回流光")
                    }
                }
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_BATTERY_CHANGED)
            addAction(android.content.Intent.ACTION_POWER_CONNECTED)
            addAction(android.content.Intent.ACTION_POWER_DISCONNECTED)
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    // 背景主題：SOFT 柔光預設，往下透給 AuroraBackground
    var backdropThemeStr by rememberSaveable(prefs) {
        mutableStateOf(prefs.getString("backdrop_theme", BackdropTheme.SOFT.name) ?: BackdropTheme.SOFT.name)
    }
    val backdropTheme = BackdropTheme.values().find { it.name == backdropThemeStr } ?: BackdropTheme.SOFT
    fun setBackdropTheme(t: BackdropTheme) {
        backdropThemeStr = t.name
        prefs.edit().putString("backdrop_theme", t.name).apply()
    }
    // 背景三類：泡泡／特效／圖片＋場景＋圖 URI
    var backdropKindStr by rememberSaveable(prefs) {
        mutableStateOf(prefs.getString("backdrop_kind", BackdropKind.ORB.name) ?: BackdropKind.ORB.name)
    }
    val backdropKind = BackdropKind.values().find { it.name == backdropKindStr } ?: BackdropKind.ORB
    fun setBackdropKind(k: BackdropKind) {
        backdropKindStr = k.name
        prefs.edit().putString("backdrop_kind", k.name).apply()
    }
    // 場景存的是 spec 的 id（不是 enum ordinal）：加場景安全，認不得的值回預設
    var backdropSceneId by rememberSaveable(prefs) {
        mutableStateOf(prefs.getString("backdrop_scene", DuneScene.id) ?: DuneScene.id)
    }
    val backdropScene = backdropSceneOf(backdropSceneId)
    fun setBackdropScene(s: BackdropScene) {
        backdropSceneId = s.id
        prefs.edit().putString("backdrop_scene", s.id).apply()
    }
    var backdropImageStr by rememberSaveable(prefs) {
        mutableStateOf(prefs.getString("backdrop_image", "") ?: "")
    }
    val backdropImageUri = backdropImageStr.ifEmpty { null }?.let { android.net.Uri.parse(it) }
    fun setBackdropImage(uri: android.net.Uri?) {
        backdropImageStr = uri?.toString() ?: ""
        prefs.edit().putString("backdrop_image", uri?.toString() ?: "").apply()
    }

    InkFlowTheme(darkTheme = isDarkTheme, accent = accentColor) {
        val navController = rememberNavController()
    // 靜模式（輕量渲染）旗標由這裡單一提供，全 App（玻璃/動畫/幀率）都讀這一份。
    // 編輯器沒有「流光」這個選項：寫字畫面一律走輕量渲染，否則 PDF 上寫字會被
    // 真折射玻璃＋動態背景拖慢（2026-11 使用者回報）。首頁/設定才跟使用者開關。
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    // 上次停留的位置（冷啟動還原用）。必須在 effects 之前先讀起來：
    // 下面的追蹤 effect 在冷啟動第一幀就會把 "home" 寫回去。
    val lastLocationKey = "last_location"
    val lastLocation = remember { prefs.getString(lastLocationKey, null) }
    // 冷啟動且 backstack 沒有被系統還原（還停在 home）時，回到上次的文件／頁面。
    // 有還原時 currentBackStackEntry 已經不是 home，不要蓋掉。
    LaunchedEffect(Unit) {
        val saved = lastLocation ?: return@LaunchedEffect
        if (saved == "home") return@LaunchedEffect
        if (navController.currentBackStackEntry?.destination?.route != "home") return@LaunchedEffect
        // 文件可能已被刪除／搬走：先驗證，壞路徑不要硬開（否則回來是一個空白編輯器）。
        val stillExists = when {
            saved.startsWith("flow/") -> runCatching {
                db.flowDocumentDao().getById(saved.removePrefix("flow/")) != null
            }.getOrDefault(false)
            saved.startsWith("editor/") -> {
                val uri = Uri.parse(saved.removePrefix("editor/"))
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        when (uri.scheme) {
                            "content" -> context.contentResolver
                                .openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                            "file" -> uri.path?.let { java.io.File(it).exists() } ?: false
                            else -> true
                        }
                    }.getOrDefault(false)
                }
            }
            else -> true
        }
        if (!stillExists) return@LaunchedEffect
        runCatching { navController.navigate(saved) }
    }
    // 記錄目前位置（含參數的實際 route；還原時直接 navigate）。回 home 就清掉，
    // 下次冷啟動不會又自己跳回文件。
    LaunchedEffect(navBackStackEntry) {
        val entry = navBackStackEntry ?: return@LaunchedEffect
        val route = entry.destination.route ?: return@LaunchedEffect
        val location = when (route) {
            "flow/{flowDocId}" -> {
                val id = entry.arguments?.getString("flowDocId") ?: return@LaunchedEffect
                "flow/$id"
            }
            "editor/{pdfUri}" -> {
                val uri = entry.arguments?.getString("pdfUri") ?: return@LaunchedEffect
                "editor/${Uri.encode(uri)}"
            }
            else -> route
        }
        prefs.edit().putString(lastLocationKey, location).apply()
    }
    // Flow 編輯器也是「寫字畫面」：WebView 上頭蓋著動態極光只會掉幀，
    // 和 PDF editor 一樣一律輕量渲染（不能只看 editor 前綴，flow/{id} 會漏）。
    val onEditorScreen = navBackStackEntry?.destination?.route?.let { route ->
        route.startsWith("editor") || route.startsWith("flow/")
    } == true
    val renderQuiet = powerSaver || onEditorScreen
    // 幀率：流光鎖 144（面板上限，要絲滑就認了）；輕量模式降到 60。
    // 注意：MainActivity 另有視窗級 144 偏好，這裡的 modifier 只是第二票；
    // 實際是否採納要在平板量（設定頁也不再拿幀率當賣點）。
    // 啟動進場：冷啟動時整棵樹淡入＋微升（一次，600ms）。靜模式直接現身不播。
    // 用 remember 而非 rememberSaveable：旋轉/回來不重播。
    var launched by remember { mutableStateOf(renderQuiet) }
    LaunchedEffect(Unit) { if (!launched) launched = true }
    val introT by animateFloatAsState(
        targetValue = if (launched) 1f else 0f,
        animationSpec = tween(600, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "LaunchIntro"
    )
    CompositionLocalProvider(LocalQuietMode provides renderQuiet) {
    Box(
        Modifier
            .fillMaxSize()
            .preferredFrameRate(if (renderQuiet) 60f else 144f)
            .graphicsLayer {
                alpha = introT
                scaleX = 0.985f + 0.015f * introT
                scaleY = 0.985f + 0.015f * introT
            }
    ) {
    // 主題切換淡入淡出：整棵樹交叉淡化 350ms，不硬切
    androidx.compose.animation.Crossfade(
        targetState = isDarkTheme,
        animationSpec = tween(350),
        label = "ThemeCrossfade"
    ) {
    NavHost(
        navController = navController,
        startDestination = "home",
        enterTransition = { slideInHorizontally(initialOffsetX = { it }, animationSpec = tween(Motion.DURATION_SLOW)) + fadeIn(animationSpec = tween(Motion.DURATION_SLOW)) },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -it / 4 }, animationSpec = tween(Motion.DURATION_SLOW)) + fadeOut(animationSpec = tween(Motion.DURATION_SLOW)) },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it / 4 }, animationSpec = tween(Motion.DURATION_SLOW)) + fadeIn(animationSpec = tween(Motion.DURATION_SLOW)) },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(Motion.DURATION_SLOW)) + fadeOut(animationSpec = tween(Motion.DURATION_SLOW)) }
    ) {
        composable("home") {
            DocumentLibraryScreen(
                navController = navController,
                db = db,
                isDarkTheme = isDarkTheme,
                isPowerSaver = powerSaver,
                backdropTheme = backdropTheme,
                backdropKind = backdropKind,
                backdropScene = backdropScene,
                backdropImageUri = backdropImageUri,
                onToggleDarkTheme = {
                    val newMode = if (isDarkTheme) ThemeMode.LIGHT else ThemeMode.DARK
                    themeModeStr = newMode.name
                    prefs.edit().putString("theme_mode", newMode.name).apply()
                }
            )
        }
        composable(
            route = "flow/{flowDocId}",
            arguments = listOf(navArgument("flowDocId") { type = NavType.StringType })
        ) { backStackEntry ->
            val flowDocId = backStackEntry.arguments?.getString("flowDocId") ?: return@composable
            FlowEditorScreen(
                navController = navController,
                db = db,
                docId = flowDocId,
                isDarkTheme = isDarkTheme,
                prefs = prefs,
                accentArgb = accentArgb
            )
        }
        composable("settings") {
            GlobalSettingsScreen(
                prefs = prefs,
                onNavigateBack = { navController.popBackStack() },
                currentThemeMode = themeMode,
                onThemeModeChanged = { themeModeStr = it.name },
                onPowerSaverChanged = { setPowerSaver(it, from = "settings") },
                currentPowerSaver = powerSaver,
                backdropTheme = backdropTheme,
                onBackdropThemeChanged = { setBackdropTheme(it) },
                backdropKind = backdropKind,
                onBackdropKindChanged = { setBackdropKind(it) },
                backdropScene = backdropScene,
                onBackdropSceneChanged = { setBackdropScene(it) },
                backdropImageUri = backdropImageUri,
                onBackdropImageChanged = { setBackdropImage(it) },
                accentColor = accentColor,
                onAccentChanged = { setAccent(it) }
            )
        }
        composable(
            route = "editor/{pdfUri}",
            arguments = listOf(navArgument("pdfUri") { type = NavType.StringType })
        ) { backStackEntry ->
            val pdfUri = backStackEntry.arguments?.getString("pdfUri")
                ?.let { Uri.parse(it) }

            if (pdfUri != null) {
                // 與 Flow 編輯器同一個進場元件：統一 200ms 淡入。
                // PDF 沒有 WebView ready 訊號，ready 預設 true；頁碼由 EditorScreen 恢復。
                ReadyFade {
                TabletEditorScreen(
                    navController = navController,
                    uri = pdfUri,
                    db = db,
                    // 編輯器一律走輕量渲染：背景凍結＋玻璃不折射（LocalQuietMode 由外層
                    // 依 route 強制 true）。這裡的參數只負責 backdrop 的 static。
                    isPowerSaver = true,
                    backdropTheme = backdropTheme,
                    backdropKind = backdropKind,
                    backdropScene = backdropScene,
                    backdropImageUri = backdropImageUri
                )
                }
            }
        }       // if (pdfUri != null) ＋ composable editor
        }       // NavHost
    }       // Crossfade
    }       // Box（幀率）
    }       // CompositionLocalProvider(LocalQuietMode)
    }       // InkFlowTheme
}           // InkLayerApp
