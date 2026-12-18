package com.vic.inkflow.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vic.inkflow.MainActivity

/**
 * AI 執行中的前景服務：只負責「讓 process 活著」與「顯示／停止」。
 *
 * ## 為什麼需要它
 * AI 的協程原本掛在編輯器的 composition scope。切到背景時協程雖然還會跑，
 * 但 Android 12+ 的 cached app freezer／OEM 省電會把 process 凍結或殺掉，
 * 而且沒有任何通知。前景服務（dataSync）給 process 前景優先級：切 app、
 * 鎖螢幕都繼續跑，通知上也能直接停止。
 *
 * ## 邊界
 * 這裡刻意不搬 agent 邏輯：run 仍由 UI 層啟動，服務只是一個可存活的殼與通知。
 * （把 run 抽成 process-level runner 是下一個里程碑，見 docs 內的背景 AI 計畫。）
 *
 * ## Android 15+ 的硬限制
 * `dataSync` 每 24 小時有 6 小時上限；收到 [onTimeout] 必須在幾秒內 `stopSelf()`，
 * 否則系統丟 `RemoteServiceException`（是崩潰，不是警告）。AI 一輪是分鐘級，
 * 正常碰不到，但契約仍要遵守。
 */
class AiRunService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // 通知上的停止：叫回 UI 層目前這一輪（run 不在服務裡）。
                AiRunBus.requestStop()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            else -> {
                startForegroundCompat(
                    buildNotification(
                        this,
                        intent?.getStringExtra(EXTRA_TITLE).orEmpty(),
                        intent?.getStringExtra(EXTRA_PHASE).orEmpty()
                    )
                )
            }
        }
        // NOT_STICKY：被系統殺掉後不要自己爬起來，6 小時額度是 per-app 的。
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        Log.w(TAG, "dataSync foreground budget exhausted; stopping (id=$startId, type=$fgsType)")
        AiRunBus.requestStop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    companion object {
        private const val TAG = "AiRunService"
        private const val CHANNEL_ID = "inkflow_ai_run"
        private const val CHANNEL_NAME = "AI 執行"
        private const val CHANNEL_DESCRIPTION = "AI 在背景處理時顯示進度與停止"
        private const val NOTIFICATION_ID = 4712
        private const val ACTION_STOP = "com.vic.inkflow.ai.STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PHASE = "phase"

        private fun createChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    // LOW：不發聲、不浮動。這是背景中的工作，不是事件。
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = CHANNEL_DESCRIPTION
                    setShowBadge(false)
                }
            )
        }

        private fun buildNotification(context: Context, title: String, phase: String): Notification {
            val open = PendingIntent.getActivity(
                context,
                0,
                // 等同點 app 圖示：有現成 task 就帶回原畫面，不會另開一個新實例
                // （新實例＝新的 NavHost＝使用者回來看到首頁）。
                context.packageManager.getLaunchIntentForPackage(context.packageName)
                    ?: Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val stop = PendingIntent.getService(
                context,
                1,
                Intent(context, AiRunService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val text = listOf(title, phase)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { "正在處理" }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("AI 正在工作")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .addAction(0, "停止", stop)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true)
                .setShowWhen(false)
                .build()
        }

        /** 開始一輪：前景服務＋通知。必須在 app 還在前景時呼叫（Android 的啟動限制）。 */
        fun start(context: Context, title: String, phase: String) {
            AiRunBus.active = true
            val intent = Intent(context, AiRunService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PHASE, phase)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                // 少數情況（Android 14+ 從背景啟動）會被拒；退回「只在前景跑」，
                // 不要讓整輪 AI 因為通知起不來而消失。
                Log.w(TAG, "startForegroundService failed; running without foreground service", t)
            }
        }

        /** 更新通知文字（只改通知，不再啟動服務）。 */
        fun update(context: Context, title: String, phase: String) {
            if (!AiRunBus.active) return
            val manager = NotificationManagerCompat.from(context)
            if (!manager.areNotificationsEnabled()) return
            runCatching { manager.notify(NOTIFICATION_ID, buildNotification(context, title, phase)) }
        }

        /** 結束一輪：收通知與服務。 */
        fun stop(context: Context) {
            AiRunBus.active = false
            AiRunBus.onStop = null
            context.stopService(Intent(context, AiRunService::class.java))
        }
    }
}

/**
 * 前景服務與 UI 的橋。
 *
 * 停止鈕在通知上，按下去要叫回「目前這一輪」；run 仍由 UI 啟動，
 * 所以這裡只放一個回呼。UI 結束時清掉，不會留著指向已死的 composition。
 */
object AiRunBus {
    /** 這一輪是否還在跑（服務活著且 UI 沒收尾）。 */
    var active: Boolean = false

    /** 通知「停止」要叫回的動作。 */
    var onStop: (() -> Unit)? = null

    /** SharedPreferences key：process 被殺時留下的「執行中」標記，開 app 時用來補中斷訊息。 */
    const val KEY_IN_FLIGHT = "ai_run_in_flight"

    fun requestStop() {
        val action = onStop
        onStop = null
        action?.invoke()
    }
}
