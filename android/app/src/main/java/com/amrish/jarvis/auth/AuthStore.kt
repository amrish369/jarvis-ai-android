package com.amrish.jarvis.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.amrish.jarvis.BuildConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the paired device token encrypted with an Android Keystore AES-GCM key.
 * The key never leaves the Keystore; the prefs file only holds ciphertext.
 * The app sets allowBackup="false", so the token is never copied to another phone via backups.
 */
object AuthStore {
    private const val PREFS = "jarvis_auth"
    private const val KEY_ALIAS = "amrish_voice_os_auth_v1"
    @Volatile private var appContext: Context? = null

    fun init(context: Context) { appContext = context.applicationContext }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(token: String, expiresAt: Long, deviceName: String) {
        require(DeviceToken.looksValid(token)) { "Server returned an unexpected token" }
        val p = prefs() ?: return
        val (ct, iv) = encrypt(token)
        p.edit().putString("ct", ct).putString("iv", iv)
            .putLong("exp", expiresAt).putString("device", deviceName.take(80)).apply()
    }

    fun clear() { prefs()?.edit()?.clear()?.apply() }

    fun expiresAt(): Long = prefs()?.getLong("exp", 0L) ?: 0L

    private fun pairedToken(): String? {
        val p = prefs() ?: return null
        val ct = p.getString("ct", null) ?: return null
        val iv = p.getString("iv", null) ?: return null
        return runCatching { decrypt(ct, iv) }.getOrElse { clear(); null }
    }

    private fun now() = System.currentTimeMillis() / 1000

    fun isPaired(): Boolean = DeviceToken.isUsable(pairedToken(), expiresAt(), now())

    fun daysLeft(): Long = DeviceToken.daysLeft(expiresAt(), now())

    /** Bearer token for every Worker call, or null when the app has no credential at all. */
    fun bearer(): String? = DeviceToken.chooseBearer(pairedToken(), expiresAt(), BuildConfig.API_TOKEN, now())

    /** Called on HTTP 401: a revoked/rotated paired token is dropped so the user is asked to pair again. */
    fun onUnauthorized() { if (pairedToken() != null) clear() }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String): Pair<String, String> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(bytes, Base64.NO_WRAP) to Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    }

    private fun decrypt(ct: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(ct, Base64.NO_WRAP)), Charsets.UTF_8)
    }
}
