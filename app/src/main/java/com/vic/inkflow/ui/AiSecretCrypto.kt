package com.vic.inkflow.ui

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AI API key 的靜態加密（Android Keystore AES-256-GCM）。
 *
 * 金鑰永不離開 Keystore；prefs 只存 `enc1:<base64(iv || ciphertext)>`。
 * 沒有前綴的值視為舊版明文（相容讀取；[migratePlaintextAiSecrets] 啟動時補加密）。
 */
object AiSecretCrypto {
    private const val PREFIX = "enc1:"
    private const val KEY_ALIAS = "inkflow_ai_secret_key"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    fun isEncrypted(stored: String?): Boolean = stored?.startsWith(PREFIX) == true

    /**
     * 加密；Keystore 異常時回傳明文（功能優先，不讓輸入框中斷，舊版讀取路徑仍看得懂）。
     */
    fun encrypt(plain: String): String = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        PREFIX + Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)
    }.getOrElse { plain }

    /** 解密；空值回空字串，無前綴視為舊明文；壞資料／金鑰失效回空字串（視同未設定）。 */
    fun decrypt(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!isEncrypted(stored)) return stored
        return runCatching {
            val raw = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, 12)
            val body = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.getOrElse { "" }
    }

    @Synchronized
    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

/** 讀 AI API key（自動解密舊版明文相容值）。 */
fun SharedPreferences.getAiSecret(key: String): String =
    AiSecretCrypto.decrypt(getString(key, "").orEmpty())

/** 寫 AI API key（Keystore 加密後才進 prefs）；空值就存空字串。 */
fun SharedPreferences.Editor.putAiSecret(key: String, value: String): SharedPreferences.Editor =
    putString(key, if (value.isEmpty()) "" else AiSecretCrypto.encrypt(value))

/**
 * 一次性遷移：把 `inkflow_settings` 內還以明文存的 AI key 換成密文。
 * 在 MainActivity 的 IO scope 呼叫；冪等（已是密文就跳過）。
 */
fun migratePlaintextAiSecrets(prefs: SharedPreferences) {
    val keys = listOf(KEY_LOCAL_AI_API_KEY, KEY_NVIDIA_API_KEY)
    val plain = keys.mapNotNull { key ->
        val value = prefs.getString(key, null)
        value?.takeIf { it.isNotEmpty() && !AiSecretCrypto.isEncrypted(it) }?.let { key to it }
    }
    if (plain.isEmpty()) return
    val editor = prefs.edit()
    plain.forEach { (key, value) -> editor.putString(key, AiSecretCrypto.encrypt(value)) }
    editor.apply()
}
