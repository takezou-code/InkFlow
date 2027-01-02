package com.vic.inkflow.ui

import androidx.compose.ui.graphics.Color
import com.vic.inkflow.ui.theme.AccentPresets
import com.vic.inkflow.ui.theme.BrandIndigo
import platform.Foundation.NSUserDefaults

/**
 * Persists the iOS shell's settings with `NSUserDefaults` (survives relaunch).
 * The AI API key lives here too for now — a Keychain-backed store can replace
 * [IosSettingsStore] without touching call sites.
 */
object IosSettingsStore {
    private const val ENDPOINT = "inkflow.ai.endpoint"
    private const val API_KEY = "inkflow.ai.apiKey"
    private const val MODEL = "inkflow.ai.model"
    private const val ACCENT = "inkflow.accent"
    private const val SYNC_HOST = "inkflow.sync.host"
    private const val SYNC_PORT = "inkflow.sync.port"
    private const val SYNC_PSK = "inkflow.sync.psk"

    private val defaults: NSUserDefaults get() = NSUserDefaults.standardUserDefaults

    fun load() {
        defaults.stringForKey(ENDPOINT)?.let { IosAiSettings.endpoint = it }
        defaults.stringForKey(API_KEY)?.let { IosAiSettings.apiKey = it }
        defaults.stringForKey(MODEL)?.let { IosAiSettings.model = it }
        defaults.stringForKey(ACCENT)?.let { name ->
            AccentPresets.firstOrNull { it.label == name }?.let { IosAiSettings.accent = it.color }
        }
        defaults.stringForKey(SYNC_HOST)?.let { IosSyncSettings.host = it }
        defaults.objectForKey(SYNC_PORT)?.let { (it as? Number)?.let { n -> IosSyncSettings.port = n.toInt() } }
        defaults.stringForKey(SYNC_PSK)?.let { IosSyncSettings.psk = it }
        defaults.stringForKey("inkflow.sync.deviceId")?.let { IosSyncSettings.deviceId = it }
    }

    fun saveAi() {
        defaults.setObject(IosAiSettings.endpoint, forKey = ENDPOINT)
        defaults.setObject(IosAiSettings.apiKey, forKey = API_KEY)
        defaults.setObject(IosAiSettings.model, forKey = MODEL)
    }

    fun saveAccent() {
        val name = AccentPresets.firstOrNull { it.color == IosAiSettings.accent }?.label ?: ""
        defaults.setObject(name, forKey = ACCENT)
    }

    fun saveSync() {
        defaults.setObject(IosSyncSettings.host, forKey = SYNC_HOST)
        defaults.setInteger(IosSyncSettings.port.toLong(), forKey = SYNC_PORT)
        defaults.setObject(IosSyncSettings.psk, forKey = SYNC_PSK)
        defaults.setObject(IosSyncSettings.deviceId, forKey = "inkflow.sync.deviceId")
    }
}

/** Session defaults for the sync screen (persisted through [IosSettingsStore]). */
object IosSyncSettings {
    var host: String = "192.168.1.100"
    var port: Int = 53531
    var psk: String = ""
    var deviceId: String = "ios"
}
