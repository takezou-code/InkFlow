package com.vic.inkflow.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 自動備份排程器。現在只有公開軌：
 *  - 公開（文件/InkFlow）：每天一次，保留份數由使用者設定（預設 1 份），負責換機遷移。
 *    經 MediaStore（API 29+，免任何儲存權限）寫入／列出／刪除自己的備份 zip。
 *  - 私有軌已停用；舊版留下的 auto_backups 仍可列出／還原，但不再新增
 * 沒變更不寫檔；公開區輪替只砍 auto_*，手動匯出的包永遠保留。
 */
object AutoBackupScheduler {
    const val TARGET_PRIVATE = "private"
    const val TARGET_PUBLIC = "public"
    const val KEY_TARGET = "backup_target"
    const val KEY_FORCE = "backup_force"
    const val SOURCE_PUBLIC = "公開"
    const val SOURCE_LEGACY = "舊私有"

    private const val TAG = "AutoBackupScheduler"
    private val PUBLIC_BACKUP_DIR = Environment.DIRECTORY_DOCUMENTS + "/InkFlow"
    private const val MIME_ZIP = "application/zip"
    private val publicCollection: Uri
        get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    const val PRIVATE_WORK_NAME = "inkflow_auto_backup_private"
    const val PUBLIC_WORK_NAME = "inkflow_auto_backup_public"
    const val ONCE_WORK_NAME = "inkflow_auto_backup_once"
    const val ONCE_PUBLIC_WORK_NAME = "inkflow_auto_backup_once_public"
    const val DIR_NAME = "auto_backups"
    const val MIN_FREE_BYTES = 200L * 1024 * 1024

    const val KEY_ENABLED = "auto_backup_enabled"
    /** 公開備份保留份數（1～5）。舊版固定 2 份，現在預設 1 份。 */
    const val KEY_PUBLIC_KEEP = "auto_backup_keep_public"
    const val DEFAULT_PUBLIC_KEEP = 1
    val PUBLIC_KEEP_CHOICES = listOf(1, 2, 3, 5)
    /** 舊私有軌固定 1 份；只為讀取舊檔保留。 */
    private const val LEGACY_PRIVATE_KEEP = 1

    data class BackupItem(
        val source: String,
        /** 還原用 URI：公開＝MediaStore content URI；舊私有＝file URI。 */
        val uri: Uri,
        val name: String,
        val sizeBytes: Long,
        val lastModified: Long
    )

    private fun constraints() = Constraints.Builder()
        .setRequiresStorageNotLow(true)
        .setRequiresBatteryNotLow(true)
        .build()

    /**
     * App 啟動時呼叫；KEEP 政策保證不會重複排程。
     * [quiet]＝靜模式：暫停排程（回靜時已 cancel 的，這裡直接不排回來）。
     * 每次都順手 cancel 舊私有軌，讓升級前排下的工作不再跑。
     */
    fun ensureScheduled(context: Context, quiet: Boolean = false) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(PRIVATE_WORK_NAME)
        if (!isEnabled(context) || quiet) return
        val publicReq = PeriodicWorkRequestBuilder<AutoBackupWorker>(1, TimeUnit.DAYS)
            .setConstraints(constraints())
            .setInputData(workDataOf(KEY_TARGET to TARGET_PUBLIC))
            .addTag(PUBLIC_WORK_NAME)
            .build()
        wm.enqueueUniquePeriodicWork(
            PUBLIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, publicReq
        )
    }

    /**
     * 靜模式開關：進靜 cancel 排程（背景工作停省電），回流光 ensureScheduled 補回。
     * 與使用者自己的「自動備份」開關正交（那個由 [setEnabled] 管）。
     */
    fun setQuiet(context: Context, quiet: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (quiet) {
            wm.cancelUniqueWork(PRIVATE_WORK_NAME)
            wm.cancelUniqueWork(PUBLIC_WORK_NAME)
        } else {
            ensureScheduled(context)
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        BackupManager.backupPrefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        val wm = WorkManager.getInstance(context)
        // 靜模式中把「自動備份」打開也不該立刻排程（否則靜模式的暫停被繞過）；
        // 等回流光時 setQuiet(false) 會補排。
        if (enabled) ensureScheduled(context, quiet = isQuietMode(context))
        else {
            wm.cancelUniqueWork(PRIVATE_WORK_NAME)
            wm.cancelUniqueWork(PUBLIC_WORK_NAME)
        }
    }

    /** 靜模式目前是否生效：與 AppNav／MainActivity 讀同一把 key（預設 true＝靜）。 */
    private fun isQuietMode(context: Context): Boolean =
        context.getSharedPreferences("inkflow_settings", 0).getBoolean("power_saver", true)

    fun isEnabled(context: Context): Boolean =
        BackupManager.backupPrefs(context).getBoolean(KEY_ENABLED, true)

    /** 設定頁「立即備份」按鈕用：公開軌跑一次，且一定寫檔（不受指紋跳過限制）。 */
    fun runOnce(context: Context) {
        val wm = WorkManager.getInstance(context)
        val pubReq = OneTimeWorkRequestBuilder<AutoBackupWorker>()
            .setConstraints(constraints())
            .setInputData(workDataOf(KEY_TARGET to TARGET_PUBLIC, KEY_FORCE to true))
            .addTag(ONCE_PUBLIC_WORK_NAME)
            .build()
        wm.enqueueUniqueWork(ONCE_PUBLIC_WORK_NAME, ExistingWorkPolicy.REPLACE, pubReq)
        // 舊版可能還留著私有 one-time 工作，一併收掉。
        wm.cancelUniqueWork(ONCE_WORK_NAME)
    }

    fun autoBackupDir(context: Context): File =
        File(BackupManager.workingDir(context), DIR_NAME).also { it.mkdirs() }

    fun publicKeep(context: Context): Int =
        BackupManager.backupPrefs(context)
            .getInt(KEY_PUBLIC_KEEP, DEFAULT_PUBLIC_KEEP)
            .coerceIn(1, 5)

    /** 改保留份數後立刻輪替，讓「選 1 份」真的只剩 1 份。 */
    fun setPublicKeep(context: Context, keep: Int) {
        BackupManager.backupPrefs(context).edit()
            .putInt(KEY_PUBLIC_KEEP, keep.coerceIn(1, 5))
            .apply()
        pruneOldBackups(context, TARGET_PUBLIC)
    }

    fun keepFor(context: Context, target: String): Int =
        if (target == TARGET_PUBLIC) publicKeep(context) else LEGACY_PRIVATE_KEEP

    fun lastRunKey(target: String) = "auto_backup_last_run_ms_$target"
    fun lastStatusKey(target: String) = "auto_backup_last_status_$target"
    fun lastFpKey(target: String) = "auto_backup_last_fingerprint_$target"

    private fun listZips(dir: File): List<File> =
        runCatching {
            dir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()
        }.getOrDefault(emptyList())

    /** 舊私有軌（App 內 auto_backups）；升級後不再新增。 */
    fun listBackups(context: Context): List<File> = listZips(autoBackupDir(context))

    /**
     * 在 MediaStore（文件/InkFlow）建立還未完成的備份項目（IS_PENDING=1）。
     * 免儲存權限；寫完後呼叫 [publishPublicBackup] 才對外可見。
     */
    fun createPendingPublicBackup(context: Context, displayName: String): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME_ZIP)
            put(MediaStore.MediaColumns.RELATIVE_PATH, PUBLIC_BACKUP_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        context.contentResolver.insert(publicCollection, values)
    }.onFailure { Log.w(TAG, "createPendingPublicBackup failed", it) }.getOrNull()

    /** 完成寫入：清掉 IS_PENDING，讓備份出現在清單與檔案管理。 */
    fun publishPublicBackup(context: Context, uri: Uri) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        runCatching { context.contentResolver.update(uri, values, null, null) }
            .onFailure { Log.w(TAG, "publishPublicBackup failed", it) }
    }

    /** 公開區（MediaStore，讀不到就當作沒有，不報錯）。新到舊。 */
    fun listPublicBackups(context: Context): List<BackupItem> = runCatching {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND " +
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("$PUBLIC_BACKUP_DIR%", "auto_%.zip")
        val items = ArrayList<BackupItem>()
        context.contentResolver.query(
            publicCollection, projection, selection, args,
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            while (c.moveToNext()) {
                val name = c.getString(nameCol) ?: continue
                items += BackupItem(
                    source = SOURCE_PUBLIC,
                    uri = android.content.ContentUris.withAppendedId(publicCollection, c.getLong(idCol)),
                    name = name,
                    sizeBytes = if (c.isNull(sizeCol)) 0L else c.getLong(sizeCol),
                    lastModified = c.getLong(dateCol) * 1000L
                )
            }
        }
        items.sortedByDescending { it.lastModified }
    }.onFailure { Log.w(TAG, "listPublicBackups failed", it) }.getOrDefault(emptyList())

    /** 兩邊合併、由新到舊，附來源標籤；私有標成「舊私有」。 */
    fun listAllBackups(context: Context): List<BackupItem> =
        (listPublicBackups(context) + listBackups(context).map { f ->
            BackupItem(SOURCE_LEGACY, Uri.fromFile(f), f.name, f.length(), f.lastModified())
        }).sortedByDescending { it.lastModified }

    /** 刪除超過上限的最舊自動備份（只砍 auto_*，手動匯出的不動）。傳回刪掉的數量。 */
    fun pruneOldBackups(context: Context, target: String): Int {
        val keep = keepFor(context, target)
        if (target == TARGET_PUBLIC) {
            val items = listPublicBackups(context).filter { it.name.startsWith("auto_") }
            if (items.size <= keep) return 0
            var deleted = 0
            items.drop(keep).forEach { item ->
                val ok = runCatching {
                    context.contentResolver.delete(item.uri, null, null) > 0
                }.onFailure { Log.w(TAG, "prune public backup failed", it) }.getOrDefault(false)
                if (ok) deleted++
            }
            return deleted
        }
        val files = listZips(autoBackupDir(context)).filter { it.name.startsWith("auto_") }
        if (files.size <= keep) return 0
        var deleted = 0
        files.drop(keep).forEach { if (it.delete()) deleted++ }
        return deleted
    }

    /** 清掉舊私有軌留下的自動備份。回傳刪掉的份數。 */
    fun clearLegacyPrivateBackups(context: Context): Int {
        var deleted = 0
        listBackups(context)
            .filter { it.name.startsWith("auto_") }
            .forEach { if (it.delete()) deleted++ }
        return deleted
    }

    fun describeBackups(context: Context, target: String): String {
        val keep = keepFor(context, target)
        if (target == TARGET_PUBLIC) {
            val items = listPublicBackups(context)
            val mb = items.sumOf { it.sizeBytes } / 1024.0 / 1024.0
            return "保留${items.size}/$keep 份（共${String.format("%.1f", mb)}MB）"
        }
        val files = listBackups(context)
        val mb = files.sumOf { it.length() } / 1024.0 / 1024.0
        return "保留${files.size}/$keep 份（共${String.format("%.1f", mb)}MB）"
    }
}
