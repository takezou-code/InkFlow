package com.vic.inkflow.flowshell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 設定頁分類。keywords 給搜尋用（使用者不會背分類名）。 */
private enum class SettingsCategory(
    val label: String,
    val icon: ImageVector,
    val keywords: String
) {
    APPEARANCE("外觀", Icons.Filled.Palette, "主題 深色 淺色 系統 背景 流光 調色盤 垃圾桶 保留 顏色"),
    WRITING("手寫", Icons.Filled.Edit, "筆寬 橡皮 自動切回 壓力 提筆 手指 校正 螢光筆 速度 跟手"),
    SYNC("同步", Icons.Filled.Sync, "平板 配對碼 拉取 同步 TCP UDP 電腦"),
    BACKUP("備份", Icons.Filled.Backup, "備份 還原 自動 保留 份數"),
    AI("AI", Icons.Filled.SmartToy, "自訂 來源 網址 名稱 模型"),
    ADVANCED("進階", Icons.Filled.Tune, "資料庫 路徑 版本 匯出 匯入 設定檔 診斷 JCEF Chromium")
}

/**
 * 桌面設定頁 v2：左側分類＋搜尋，右側只顯示該分類。
 *
 * 與 v1 的差別：不再是 49 個字串擠在一頁長捲軸；「重設本區」只重設該分類；
 * 設定可匯出／匯入 JSON；備份等結果走 toast 而不是阻塞對話框。
 */
@Composable
fun SettingsView(
    settings: AppSettings,
    store: SettingsStore,
    onBack: () -> Unit,
    onChanged: (AppSettings) -> Unit,
    onRestore: (java.io.File) -> Unit,
    pdfs: PdfRepository,
    pdfStrokes: JdbcPdfStrokeRepository,
    pdfAnnotations: JdbcPdfAnnotationRepository,
    db: SerialDb,
    /** 非阻塞回饋（備份結果等），由殼層顯示。 */
    onToast: (String) -> Unit = {}
) {
    var draft by remember(settings) { mutableStateOf(settings) }
    var syncInfo by remember { mutableStateOf("配對碼：${DesktopSync.identity().psk}") }
    var devices by remember { mutableStateOf(emptyList<com.vic.inkflow.sync.DiscoveryResponse>()) }
    // 網路探索與同步可能各花數秒到數十秒：一律離開 UI 執行緒，且不允許重入。
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(SettingsCategory.APPEARANCE) }

    val matches = SettingsCategory.entries.filter {
        query.isBlank() || it.label.contains(query, true) || it.keywords.contains(query, true)
    }
    val current = if (category in matches) category else (matches.firstOrNull() ?: category)

    fun saveAndBack() {
        store.save(draft)
        onChanged(draft)
        onBack()
    }

    /** 只重設這個分類的欄位，其他分類的草稿不動。 */
    fun resetCategory(cat: SettingsCategory) {
        val d = AppSettings()
        draft = when (cat) {
            SettingsCategory.APPEARANCE -> draft.copy(
                theme = d.theme, auroraEnabled = d.auroraEnabled,
                backgroundStyle = d.backgroundStyle, trashRetentionDays = d.trashRetentionDays,
                paletteCsv = d.paletteCsv
            )
            SettingsCategory.WRITING -> draft.copy(
                penWidth = d.penWidth, fastEraser = d.fastEraser,
                autoSwitchBack = d.autoSwitchBack, pressureTaper = d.pressureTaper,
                fingerOffsetX = d.fingerOffsetX, fingerOffsetY = d.fingerOffsetY,
                highlighterColor = d.highlighterColor, highlighterWidth = d.highlighterWidth,
                velocityWidth = d.velocityWidth
            )
            SettingsCategory.SYNC -> draft
            SettingsCategory.BACKUP -> draft.copy(
                autoBackup = d.autoBackup, backupKeepCount = d.backupKeepCount
            )
            SettingsCategory.AI -> draft.copy(
                customAiName = d.customAiName, customAiUrl = d.customAiUrl,
                aiProvider = d.aiProvider
            )
            SettingsCategory.ADVANCED -> draft
        }
    }

    Column(Modifier.fillMaxSize()) {
        // ── 標頭 ──────────────────────────────────────────────
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("設定", style = MaterialTheme.typography.titleLarge)
            if (draft != settings) {
                Spacer(Modifier.width(10.dp))
                Text(
                    "• 未儲存",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = { saveAndBack() }) { Text("儲存並返回") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

        Row(Modifier.weight(1f)) {
            // ── 左：搜尋＋分類 ────────────────────────────────
            Column(
                Modifier
                    .width(220.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(10.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null, Modifier.size(16.dp))
                    },
                    placeholder = { Text("搜尋設定", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                for (cat in matches) {
                    CategoryRow(cat, cat == current) { category = cat }
                }
                if (matches.isEmpty()) {
                    Text(
                        "沒有符合的設定",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            // ── 右：分類內容 ────────────────────────────────
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 28.dp, vertical = 16.dp)
            ) {
                when (current) {
                    SettingsCategory.APPEARANCE -> SettingsCard { AppearanceSettings(draft) { draft = it } }
                    SettingsCategory.WRITING -> SettingsCard { WritingSettings(draft) { draft = it } }
                    SettingsCategory.SYNC -> SettingsCard { SyncSettings(
                        syncInfo = syncInfo,
                        syncing = syncing,
                        onDiscover = {
                            scope.launch {
                                syncing = true
                                try {
                                    val found = withContext(Dispatchers.IO) { DesktopSync.discover() }
                                    devices = found
                                    syncInfo = if (found.isEmpty()) {
                                        "找不到平板（請確認平板上的同步伺服器已開啟）"
                                    } else {
                                        "找到 ${found.size} 台：${found.joinToString { it.deviceName }}"
                                    }
                                } finally {
                                    syncing = false
                                }
                            }
                        },
                        onPull = {
                            val d = devices.firstOrNull()
                            if (d == null) {
                                syncInfo = "請先搜尋平板"
                            } else {
                                scope.launch {
                                    syncing = true
                                    try {
                                        // 同步會寫 DB：必須在 SerialDb 的 DB 執行緒上，且離開 UI 執行緒。
                                        val r = withContext(Dispatchers.IO) {
                                            db.io { DesktopSync.pull(d, pdfs, pdfStrokes, pdfAnnotations) }
                                        }
                                        syncInfo = "同步完成：清單 ${r.manifest}、下載 ${r.downloaded}、" +
                                            "略過 ${r.skipped}${r.error?.let { "（$it）" } ?: ""}"
                                    } finally {
                                        syncing = false
                                    }
                                }
                            }
                        }
                    ) }
                    SettingsCategory.BACKUP -> SettingsCard { BackupSettings(
                        draft = draft,
                        onChange = { draft = it },
                        onBackup = {
                            val msg = try {
                                "備份完成：${BackupService.create()}"
                            } catch (e: Exception) {
                                "備份失敗：${e.message}"
                            }
                            onToast(msg)
                        },
                        onRestore = {
                            val chooser = javax.swing.JFileChooser().apply {
                                dialogTitle = "選擇 .inkbak 備份檔"
                                fileFilter = javax.swing.filechooser.FileNameExtensionFilter(
                                    "InkFlow 備份 (*.inkbak)", "inkbak"
                                )
                            }
                            if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                                val dbFile = try {
                                    BackupService.restore(chooser.selectedFile)
                                } catch (e: Exception) {
                                    null
                                }
                                if (dbFile != null) onRestore(dbFile)
                                else onToast("還原失敗，備份檔可能已損毀。")
                            }
                        }
                    ) }
                    SettingsCategory.AI -> SettingsCard { AiSettings(draft) { draft = it } }
                    SettingsCategory.ADVANCED -> SettingsCard {
                        AdvancedSettings(
                            draft = draft,
                            onImport = { draft = it },
                            onToast = onToast
                        )
                    }
                }

                if (current != SettingsCategory.SYNC && current != SettingsCategory.ADVANCED) {
                    Spacer(Modifier.height(8.dp))
                    Row {
                        OutlinedButton(onClick = { resetCategory(current) }) { Text("重設本區") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { draft = AppSettings() }) { Text("重設全部") }
                    }
                }
            }
        }
    }
}

// ───────────────────────── 各分類內容 ─────────────────────────

@Composable
private fun CategoryRow(cat: SettingsCategory, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            cat.icon, contentDescription = null, Modifier.size(16.dp),
            tint = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(10.dp))
        Text(
            cat.label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 每個分類一張主題卡片：與殼層同一套 surface／outline／圓角。 */
@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary
    )
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun AppearanceSettings(draft: AppSettings, onChange: (AppSettings) -> Unit) {
    SectionTitle("主題")
    for (mode in ThemeMode.entries) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = draft.mode() == mode, onClick = { onChange(draft.copy(theme = mode.name)) })
            Text(
                when (mode) {
                    ThemeMode.SYSTEM -> "跟隨系統"
                    ThemeMode.LIGHT -> "淺色"
                    ThemeMode.DARK -> "深色"
                }
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Switch(checked = draft.auroraEnabled, onCheckedChange = { onChange(draft.copy(auroraEnabled = it)) })
        Text("背景流光效果")
    }
    Row(modifier = Modifier.fillMaxWidth()) {
        for (style in listOf("BUBBLE", "SCENE", "IMAGE")) {
            OutlinedButton(
                onClick = { onChange(draft.copy(backgroundStyle = style)) },
                modifier = Modifier.padding(end = 6.dp)
            ) { Text(style) }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text("垃圾桶保留天數：${draft.trashRetentionDays} 天", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = draft.trashRetentionDays.toFloat(),
        onValueChange = { onChange(draft.copy(trashRetentionDays = it.toInt())) },
        valueRange = 0f..90f, steps = 17, modifier = Modifier.fillMaxWidth()
    )

    Spacer(Modifier.height(16.dp))
    SectionTitle("調色盤")
    val palette = draft.paletteCsv.split(',').filter { it.isNotBlank() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        for (c in palette.take(8)) {
            OutlinedButton(
                onClick = { onChange(draft.copy(paletteCsv = palette.filterNot { it == c }.joinToString(","))) },
                modifier = Modifier.padding(end = 4.dp)
            ) { Text(c) }
        }
    }
    Row(modifier = Modifier.fillMaxWidth()) {
        Button(onClick = {
            val next = (palette + listOf(draft.highlighterColor)).distinct().take(8)
            onChange(draft.copy(paletteCsv = next.joinToString(",")))
        }) { Text("加入目前色") }
        Spacer(Modifier.padding(6.dp))
        OutlinedButton(onClick = { onChange(draft.copy(paletteCsv = "#1f2328,#cf222e,#0969da,#9a6700")) }) {
            Text("重設預設")
        }
    }
}

@Composable
private fun WritingSettings(draft: AppSettings, onChange: (AppSettings) -> Unit) {
    SectionTitle("筆")
    Text("手寫筆寬：${draft.penWidth.toInt()} px", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = draft.penWidth, onValueChange = { onChange(draft.copy(penWidth = it)) },
        valueRange = 1f..8f, steps = 6, modifier = Modifier.fillMaxWidth()
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Switch(checked = draft.fastEraser, onCheckedChange = { onChange(draft.copy(fastEraser = it)) })
        Text("快劃橡皮擦（拖曳直接擦除）")
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Switch(checked = draft.autoSwitchBack, onCheckedChange = { onChange(draft.copy(autoSwitchBack = it)) })
        Text("擦除後自動切回畫筆")
    }
    Text("提筆變細強度：${draft.pressureTaper.toInt()}%", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = draft.pressureTaper, onValueChange = { onChange(draft.copy(pressureTaper = it)) },
        valueRange = 0f..100f, steps = 9, modifier = Modifier.fillMaxWidth()
    )
    Text("粗細跟手速度：${draft.velocityWidth.toInt()}%", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = draft.velocityWidth, onValueChange = { onChange(draft.copy(velocityWidth = it)) },
        valueRange = 0f..100f, steps = 9, modifier = Modifier.fillMaxWidth()
    )

    Spacer(Modifier.height(12.dp))
    SectionTitle("手指落筆校正")
    Text(
        "X：${draft.fingerOffsetX.toInt()} dp / Y：${draft.fingerOffsetY.toInt()} dp",
        style = MaterialTheme.typography.bodySmall
    )
    Slider(
        value = draft.fingerOffsetX, onValueChange = { onChange(draft.copy(fingerOffsetX = it)) },
        valueRange = -20f..20f, steps = 10, modifier = Modifier.fillMaxWidth()
    )
    Slider(
        value = draft.fingerOffsetY, onValueChange = { onChange(draft.copy(fingerOffsetY = it)) },
        valueRange = -20f..20f, steps = 10, modifier = Modifier.fillMaxWidth()
    )

    Spacer(Modifier.height(12.dp))
    SectionTitle("螢光筆")
    Text("寬度：${draft.highlighterWidth.toInt()} px", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = draft.highlighterWidth, onValueChange = { onChange(draft.copy(highlighterWidth = it)) },
        valueRange = 4f..48f, steps = 10, modifier = Modifier.fillMaxWidth()
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("顏色：")
        for ((label, color) in listOf(
            "黃" to "#ffd33d", "綠" to "#7ee787", "藍" to "#79c0ff", "紅" to "#ff7b72"
        )) {
            OutlinedButton(
                onClick = { onChange(draft.copy(highlighterColor = color, accentColor = color)) },
                modifier = Modifier.padding(start = 6.dp)
            ) { Text(label) }
        }
    }
}

@Composable
private fun SyncSettings(
    syncInfo: String,
    syncing: Boolean,
    onDiscover: () -> Unit,
    onPull: () -> Unit
) {
    SectionTitle("電腦同步（平板 → Windows）")
    Text(syncInfo, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(8.dp))
    Row(modifier = Modifier.fillMaxWidth()) {
        Button(enabled = !syncing, onClick = onDiscover) { Text("搜尋平板") }
        Spacer(Modifier.padding(8.dp))
        Button(enabled = !syncing, onClick = onPull) { Text("拉取文件") }
        if (syncing) {
            Spacer(Modifier.padding(8.dp))
            Text("處理中…", style = MaterialTheme.typography.bodySmall)
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        "目前是單向 pull：平板是真相來源，桌面不會把修改推回平板。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun BackupSettings(
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit
) {
    SectionTitle("備份與還原")
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Switch(checked = draft.autoBackup, onCheckedChange = { onChange(draft.copy(autoBackup = it)) })
        Text("每日自動備份")
    }
    Text("保留份數：${draft.backupKeepCount}", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = draft.backupKeepCount.toFloat(),
        onValueChange = { onChange(draft.copy(backupKeepCount = it.toInt().coerceIn(1, 20))) },
        valueRange = 1f..20f, steps = 18, modifier = Modifier.fillMaxWidth()
    )
    Row(modifier = Modifier.fillMaxWidth()) {
        Button(onClick = onBackup) { Text("立即備份") }
        Spacer(Modifier.padding(8.dp))
        Button(onClick = onRestore) { Text("還原備份") }
    }
}

@Composable
private fun AiSettings(draft: AppSettings, onChange: (AppSettings) -> Unit) {
    SectionTitle("預設 AI 網站")
    Text(
        "AI 分頁只顯示這個網站；提示詞直接打在網站裡。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(6.dp))
    for (p in AI_PROVIDERS) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(
                selected = draft.aiProvider == p.label,
                onClick = { onChange(draft.copy(aiProvider = p.label)) }
            )
            Text(p.label)
            Spacer(Modifier.weight(1f))
            Text(
                p.url.removePrefix("https://").take(32),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(
            selected = draft.aiProvider == CUSTOM_AI_LABEL,
            onClick = { onChange(draft.copy(aiProvider = CUSTOM_AI_LABEL)) }
        )
        Text(CUSTOM_AI_LABEL)
    }
    OutlinedTextField(
        value = draft.customAiName, onValueChange = { onChange(draft.copy(customAiName = it)) },
        label = { Text("自訂名稱") }, modifier = Modifier.fillMaxWidth(), singleLine = true
    )
    OutlinedTextField(
        value = draft.customAiUrl, onValueChange = { onChange(draft.copy(customAiUrl = it)) },
        label = { Text("自訂網址（https://…）") }, modifier = Modifier.fillMaxWidth(), singleLine = true
    )
}

@Composable
private fun AdvancedSettings(
    draft: AppSettings,
    onImport: (AppSettings) -> Unit,
    onToast: (String) -> Unit
) {
    // ── Log 檢視器（不必跳出 App 去找檔案）────────────────────
    var logText by remember { mutableStateOf("載入中…") }
    val scope = rememberCoroutineScope()
    fun refreshLog() {
        scope.launch {
            logText = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(FlowDb.inkflowDir, "webui-debug.log")
                    if (!f.isFile) "（還沒有 log 檔）"
                    else f.readLines().takeLast(200).joinToString("\n")
                }.getOrDefault("讀取失敗")
            }
        }
    }
    LaunchedEffect(Unit) { refreshLog() }

    SectionTitle("Log")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { refreshLog() }) { Text("重新整理") }
        Spacer(Modifier.width(6.dp))
        OutlinedButton(onClick = {
            val clip = java.awt.Toolkit.getDefaultToolkit().systemClipboard
            clip.setContents(java.awt.datatransfer.StringSelection(logText), null)
            onToast("Log 已複製")
        }) { Text("複製") }
        Spacer(Modifier.width(6.dp))
        OutlinedButton(onClick = {
            runCatching { java.awt.Desktop.getDesktop().open(FlowDb.inkflowDir) }
        }) { Text("開啟資料夾") }
    }
    Spacer(Modifier.height(6.dp))
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier.fillMaxWidth()
    ) {
        SelectionContainer {
            Text(
                logText,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp)
            )
        }
    }

    Spacer(Modifier.height(18.dp))
    SectionTitle("環境資訊")
    Text("資料庫：${FlowDb.defaultDbFile().absolutePath}", style = MaterialTheme.typography.bodySmall)
    Text("InkFlow Flow · JCEF / Chromium 152", style = MaterialTheme.typography.bodySmall)

    Spacer(Modifier.height(16.dp))
    SectionTitle("設定檔")
    Row(modifier = Modifier.fillMaxWidth()) {
        Button(onClick = {
            val target = DesktopDialogs.pickSaveFile("inkflow-settings.json", "匯出設定")
            if (target != null) {
                runCatching { target.writeText(Gson().toJson(draft), Charsets.UTF_8) }
                    .onSuccess { onToast("設定已匯出：${target.path}") }
                    .onFailure { onToast("匯出失敗：${it.message}") }
            }
        }) { Text("匯出設定") }
        Spacer(Modifier.padding(8.dp))
        OutlinedButton(onClick = {
            val source = DesktopDialogs.pickJsonFile() ?: return@OutlinedButton
            runCatching {
                val text = source.readText(Charsets.UTF_8)
                // Gson 對缺欄位不會套 Kotlin 預設值 → 先驗證是完整設定檔再套用。
                val obj = JsonParser.parseString(text).asJsonObject
                val required = listOf(
                    "theme", "penWidth", "fastEraser", "autoSwitchBack", "pressureTaper",
                    "fingerOffsetX", "fingerOffsetY", "highlighterColor", "highlighterWidth",
                    "accentColor", "backgroundStyle", "auroraEnabled", "trashRetentionDays",
                    "autoBackup", "backupKeepCount", "paletteCsv", "velocityWidth",
                    "customAiName", "customAiUrl", "aiProvider"
                )
                val missing = required.filterNot { obj.has(it) }
                check(missing.isEmpty()) { "設定檔缺少欄位：${missing.joinToString()}" }
                val imported = Gson().fromJson(text, AppSettings::class.java)
                onImport(imported)
                onToast("設定已匯入（尚未儲存）")
            }.onFailure { onToast("匯入失敗：${it.message}") }
        }) { Text("匯入設定") }
    }
}
