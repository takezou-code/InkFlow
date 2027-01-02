package com.vic.inkflow.flowshell

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 桌面版 .inkbak 的 settings.json 備份前必須洗掉任何 API key／token 欄位。 */
class BackupServiceSanitizeTest {

    @Test
    fun `備份 settings 會遞迴移除所有 API key 與憑證欄位`() {
        val raw = """
            {
              "theme": "DARK",
              "customAiUrl": "https://example.com",
              "apiKey": "nvapi-SECRET-1",
              "nvidia_api_key": "nvapi-SECRET-2",
              "local_ai_api_key": "nvapi-SECRET-3",
              "nested": { "accessToken": "tok-SECRET", "keep": true },
              "list": [ { "api_key": "nvapi-SECRET-4", "name": "n" } ]
            }
        """.trimIndent()
        val out = sanitizeSettingsJsonForBackup(raw)
        assertFalse(out.contains("nvapi-SECRET"))
        assertFalse(out.contains("tok-SECRET"))
        assertFalse(out.contains("apiKey"))
        assertFalse(out.contains("api_key"))
        assertFalse(out.contains("accessToken"))
        assertTrue(out.contains("DARK"))
        assertTrue(out.contains("https://example.com"))
        assertTrue(out.contains("true"))
        assertTrue(out.contains("\"name\":\"n\""))
    }

    @Test
    fun `欄位名稱判斷涵蓋常見 key 命名且不誤傷一般設定`() {
        assertTrue(isSecretSettingsFieldName("apiKey"))
        assertTrue(isSecretSettingsFieldName("nvidia_api_key"))
        assertTrue(isSecretSettingsFieldName("local_ai_api_key"))
        assertTrue(isSecretSettingsFieldName("accessToken"))
        assertTrue(isSecretSettingsFieldName("password"))
        assertFalse(isSecretSettingsFieldName("theme"))
        assertFalse(isSecretSettingsFieldName("customAiUrl"))
        assertFalse(isSecretSettingsFieldName("customAiName"))
        assertFalse(isSecretSettingsFieldName("autoBackup"))
    }
}
