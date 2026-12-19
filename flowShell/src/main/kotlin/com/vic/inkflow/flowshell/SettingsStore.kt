package com.vic.inkflow.flowshell

import com.google.gson.Gson
import java.io.File

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 用字串存 enum，Gson 缺欄／壞值時不會塞 null 把 UI 炸掉。 */
data class AppSettings(
    val theme: String = "SYSTEM",
    val penWidth: Float = 2.5f,
    // 書寫（Android GlobalSettingsScreen 對等）
    val fastEraser: Boolean = false,
    val autoSwitchBack: Boolean = false,
    val pressureTaper: Float = 0f,
    val fingerOffsetX: Float = 0f,
    val fingerOffsetY: Float = 0f,
    val highlighterColor: String = "#ffd33d",
    val highlighterWidth: Float = 12f,
    // 外觀
    val accentColor: String = "#7c8cff",
    val backgroundStyle: String = "BUBBLE",
    val auroraEnabled: Boolean = true,
    // 垃圾桶
    val trashRetentionDays: Int = 30,
    // 自動備份（Android AutoBackupScheduler 對等）
    val autoBackup: Boolean = true,
    val backupKeepCount: Int = 3,
    val paletteCsv: String = "#1f2328,#cf222e,#0969da,#9a6700",
    val velocityWidth: Float = 0f,
    val customAiName: String = "自訂 AI",
    val customAiUrl: String = "",
    /** AI 分頁預設網站（AI_PROVIDERS 的 label 或「自訂」）。 */
    val aiProvider: String = "Gemini"
) {
    fun mode(): ThemeMode = runCatching { ThemeMode.valueOf(theme) }.getOrDefault(ThemeMode.SYSTEM)
}

/** 設定檔與 DB 同目錄：~/.inkflow/settings.json。 */
class SettingsStore(private val file: File = File(FlowDb.inkflowDir, "settings.json")) {
    private val gson = Gson()

    fun load(): AppSettings =
        runCatching { gson.fromJson(file.readText(), AppSettings::class.java) }
            .getOrNull()
            ?: AppSettings()

    fun save(settings: AppSettings) {
        file.parentFile.mkdirs()
        file.writeText(gson.toJson(settings))
    }
}
