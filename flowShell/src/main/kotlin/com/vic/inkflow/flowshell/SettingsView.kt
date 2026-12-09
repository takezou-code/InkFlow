package com.vic.inkflow.flowshell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Windows 殼設定頁（M4e）。目前：主題覆寫、筆寬、DB 路徑、 about。 */
@Composable
fun SettingsView(
    settings: AppSettings,
    store: SettingsStore,
    onBack: () -> Unit,
    onChanged: (AppSettings) -> Unit,
    onRestore: (java.io.File) -> Unit,
    pdfs: PdfRepository,
    pdfStrokes: JdbcPdfStrokeRepository,
    pdfAnnotations: JdbcPdfAnnotationRepository
) {
    var draft by remember(settings) { mutableStateOf(settings) }
    var syncInfo by remember { mutableStateOf("配對碼：${DesktopSync.identity().psk}") }
    var devices by remember { mutableStateOf(emptyList<com.vic.inkflow.sync.DiscoveryResponse>()) }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回書庫")
            }
            Text("設定", style = MaterialTheme.typography.headlineSmall)
        }

        Spacer(Modifier.height(20.dp))
        Text("外觀", style = MaterialTheme.typography.titleMedium)
        for (mode in ThemeMode.entries) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = draft.mode() == mode,
                    onClick = { draft = draft.copy(theme = mode.name) }
                )
                Text(
                    when (mode) {
                        ThemeMode.SYSTEM -> "跟隨系統"
                        ThemeMode.LIGHT -> "淺色"
                        ThemeMode.DARK -> "深色"
                    }
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        Text("手寫筆寬：${draft.penWidth.toInt()} px", style = MaterialTheme.typography.titleMedium)
        Slider(
            value = draft.penWidth,
            onValueChange = { draft = draft.copy(penWidth = it) },
            valueRange = 1f..8f,
            steps = 6,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(16.dp))
        Text("書寫進階", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Switch(checked = draft.fastEraser, onCheckedChange = { draft = draft.copy(fastEraser = it) })
            Text("快劃橡皮擦（拖曳直接擦除）")
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Switch(checked = draft.autoSwitchBack, onCheckedChange = { draft = draft.copy(autoSwitchBack = it) })
            Text("擦除後自動切回畫筆")
        }
        Text("提筆變細強度：${draft.pressureTaper.toInt()}%", style = MaterialTheme.typography.bodySmall)
        Slider(value = draft.pressureTaper, onValueChange = { draft = draft.copy(pressureTaper = it) },
            valueRange = 0f..100f, steps = 9, modifier = Modifier.fillMaxWidth())
        Text("手指落筆校正 X：${draft.fingerOffsetX.toInt()} dp / Y：${draft.fingerOffsetY.toInt()} dp",
            style = MaterialTheme.typography.bodySmall)
        Slider(value = draft.fingerOffsetX, onValueChange = { draft = draft.copy(fingerOffsetX = it) },
            valueRange = -20f..20f, steps = 10, modifier = Modifier.fillMaxWidth())
        Slider(value = draft.fingerOffsetY, onValueChange = { draft = draft.copy(fingerOffsetY = it) },
            valueRange = -20f..20f, steps = 10, modifier = Modifier.fillMaxWidth())
        Text("螢光筆寬度：${draft.highlighterWidth.toInt()} px", style = MaterialTheme.typography.bodySmall)
        Slider(value = draft.highlighterWidth, onValueChange = { draft = draft.copy(highlighterWidth = it) },
            valueRange = 4f..48f, steps = 10, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("螢光筆顏色 / 重點色：")
            for ((label, color) in listOf("黃" to "#ffd33d", "綠" to "#7ee787", "藍" to "#79c0ff", "紅" to "#ff7b72")) {
                OutlinedButton(onClick = {
                    draft = draft.copy(highlighterColor = color, accentColor = color)
                }, modifier = Modifier.padding(start = 6.dp)) { Text(label) }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text("外觀進階", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Switch(checked = draft.auroraEnabled, onCheckedChange = { draft = draft.copy(auroraEnabled = it) })
            Text("背景流光效果")
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            for (style in listOf("BUBBLE", "SCENE", "IMAGE")) {
                OutlinedButton(onClick = { draft = draft.copy(backgroundStyle = style) },
                    modifier = Modifier.padding(end = 6.dp)) { Text(style) }
            }
        }
        Text("垃圾桶保留天數：${draft.trashRetentionDays} 天", style = MaterialTheme.typography.bodySmall)
        Slider(value = draft.trashRetentionDays.toFloat(),
            onValueChange = { draft = draft.copy(trashRetentionDays = it.toInt()) },
            valueRange = 0f..90f, steps = 17, modifier = Modifier.fillMaxWidth())

        Spacer(Modifier.height(20.dp))
        Text("資料庫：${FlowDb.defaultDbFile().absolutePath}", style = MaterialTheme.typography.bodySmall)
        Text("InkFlow Flow · JCEF / Chromium 152", style = MaterialTheme.typography.bodySmall)

        Spacer(Modifier.height(20.dp))
        Text("電腦同步（平板 → Windows）", style = MaterialTheme.typography.titleMedium)
        Text(syncInfo, style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth()) {
            Button(onClick = {
                devices = DesktopSync.discover()
                syncInfo = if (devices.isEmpty()) "找不到平板（請確認平板上的同步伺服器已開啟）"
                else "找到 ${devices.size} 台：${devices.joinToString { it.deviceName }}"
            }) { Text("搜尋平板") }
            Spacer(Modifier.padding(8.dp))
            Button(onClick = {
                val d = devices.firstOrNull()
                if (d == null) syncInfo = "請先搜尋平板"
                else {
                    val r = DesktopSync.pull(d, pdfs, pdfStrokes, pdfAnnotations)
                    syncInfo = "同步完成：清單 ${r.manifest}、下載 ${r.downloaded}、略過 ${r.skipped}${r.error?.let { "（$it）" } ?: ""}"
                }
            }) { Text("拉取文件") }
        }

        Text("粗細跟手速度：${draft.velocityWidth.toInt()}%", style = MaterialTheme.typography.bodySmall)
        Slider(value = draft.velocityWidth, onValueChange = { draft = draft.copy(velocityWidth = it) },
            valueRange = 0f..100f, steps = 9, modifier = Modifier.fillMaxWidth())

        Spacer(Modifier.height(16.dp))
        Text("自訂 AI 來源", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(value = draft.customAiName, onValueChange = { draft = draft.copy(customAiName = it) },
            label = { Text("名稱") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(value = draft.customAiUrl, onValueChange = { draft = draft.copy(customAiUrl = it) },
            label = { Text("網址（https://…）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)

        Spacer(Modifier.height(16.dp))
        Text("調色盤管理", style = MaterialTheme.typography.titleMedium)
        val palette = draft.paletteCsv.split(',').filter { it.isNotBlank() }
        Row(modifier = Modifier.fillMaxWidth()) {
            for (c in palette.take(8)) {
                OutlinedButton(onClick = { draft = draft.copy(paletteCsv = palette.filterNot { it == c }.joinToString(",")) },
                    modifier = Modifier.padding(end = 4.dp)) { Text(c) }
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Button(onClick = {
                val next = (palette + listOf(draft.highlighterColor)).distinct().take(8)
                draft = draft.copy(paletteCsv = next.joinToString(","))
            }) { Text("加入目前色") }
            Spacer(Modifier.padding(6.dp))
            OutlinedButton(onClick = { draft = draft.copy(paletteCsv = "#1f2328,#cf222e,#0969da,#9a6700") }) { Text("重設預設") }
        }

        Spacer(Modifier.height(20.dp))
        Text("備份與還原", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Switch(checked = draft.autoBackup, onCheckedChange = { draft = draft.copy(autoBackup = it) })
            Text("每日自動備份")
        }
        Text("保留份數：${draft.backupKeepCount}", style = MaterialTheme.typography.bodySmall)
        Slider(value = draft.backupKeepCount.toFloat(),
            onValueChange = { draft = draft.copy(backupKeepCount = it.toInt().coerceIn(1, 20)) },
            valueRange = 1f..20f, steps = 18, modifier = Modifier.fillMaxWidth())
        Row(modifier = Modifier.fillMaxWidth()) {
            Button(onClick = {
                val path = try { BackupService.create() } catch (e: Exception) { "備份失敗：${e.message}" }
                javax.swing.JOptionPane.showMessageDialog(null, "備份完成：\n$path", "InkFlow Flow", javax.swing.JOptionPane.INFORMATION_MESSAGE)
            }) { Text("立即備份") }
            Spacer(Modifier.padding(8.dp))
            Button(onClick = {
                val chooser = javax.swing.JFileChooser().apply {
                    dialogTitle = "選擇 .inkbak 備份檔"
                    fileFilter = javax.swing.filechooser.FileNameExtensionFilter("InkFlow 備份 (*.inkbak)", "inkbak")
                }
                if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                    val db = try { BackupService.restore(chooser.selectedFile) } catch (e: Exception) { null }
                    if (db != null) onRestore(db)
                    else javax.swing.JOptionPane.showMessageDialog(null, "還原失敗，備份檔可能已損毀。", "InkFlow Flow", javax.swing.JOptionPane.ERROR_MESSAGE)
                }
            }) { Text("還原備份") }
        }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = {
                store.save(draft)
                onChanged(draft)
                onBack()
            }
        ) { Text("儲存並返回") }
    }
}
