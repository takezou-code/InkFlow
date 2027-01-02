package com.vic.inkflow.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

/**
 * 驗證 .inkbak／自動備份不含任何 API key：
 * - 實際用 BackupManager 的備份封裝器寫一份 zip，掃描所有 entry 名稱與內容；
 * - Android 系統自動備份（allowBackup／backup_rules／data_extraction_rules）排除 shared_prefs。
 */
class BackupSecretsTest {

    @Test
    fun `inkbak 封裝只含明示檔案且不含任何 API key`() {
        val dir = Files.createTempDirectory("inkbak-secrets").toFile()
        try {
            val db = File(dir, "database.db").apply { writeText("sqlite-snapshot") }
            val pdf = File(dir, "note.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val img = File(dir, "img.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            // 誘餌：模擬 SharedPreferences（放明文 key）就在旁邊；備份封裝不得撈到它。
            val prefsDir = File(dir, "shared_prefs").apply { mkdirs() }
            File(prefsDir, "inkflow_settings.xml").writeText(
                """<string name="nvidia_api_key">nvapi-SECRET-123</string>"""
            )

            val out = ByteArrayOutputStream()
            BackupManager.writeBackupArchive(
                out = out,
                manifestJson = """{"formatVersion":1,"documents":[]}""",
                dbFile = db,
                files = listOf(
                    BackupManager.BackupArchiveFile("pdfs/${pdf.name}", pdf),
                    BackupManager.BackupArchiveFile("images/${img.name}", img)
                )
            )

            val names = ArrayList<String>()
            val allBytes = ByteArrayOutputStream()
            ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    names += entry.name
                    allBytes.write(zis.readBytes())
                    entry = zis.nextEntry
                }
            }
            val allText = String(allBytes.toByteArray(), Charsets.ISO_8859_1)
            assertEquals(
                setOf("manifest.json", "database.db", "pdfs/note.pdf", "images/img.png"),
                names.toSet()
            )
            assertFalse(names.any { it.contains("shared_pref", ignoreCase = true) || it.endsWith(".xml") })
            assertFalse(allText.contains("nvidia_api_key"))
            assertFalse(allText.contains("local_ai_api_key"))
            assertFalse(allText.contains("nvapi-SECRET-123"))
            assertFalse(allText.contains("enc1:"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `Android 自動備份設定排除 SharedPreferences 與 Keystore`() {
        // Gradle 單元測試的 cwd 是 app/。
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\""))
        listOf("src/main/res/xml/backup_rules.xml", "src/main/res/xml/data_extraction_rules.xml")
            .forEach { path ->
                val xml = File(path).readText()
                assertTrue("$path 應排除 sharedpref", xml.contains("domain=\"sharedpref\""))
                assertTrue("$path 應排除 root", xml.contains("domain=\"root\""))
            }
        // 備份與自動備份流程（BackupManager / AutoBackupWorker）不得引用 settings prefs 或 key 欄位。
        listOf(
            "src/main/java/com/vic/inkflow/util/BackupManager.kt",
            "src/main/java/com/vic/inkflow/util/AutoBackupWorker.kt"
        ).forEach { path ->
            val src = File(path).readText()
            assertFalse("$path 不應讀取 AI API key", src.contains("nvidia_api_key") || src.contains("local_ai_api_key"))
            assertFalse("$path 不應打包 inkflow_settings", src.contains("inkflow_settings"))
        }
    }
}
