package com.amrish.jarvis.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class MemoryItem(val id: Long, val createdAt: Long, val category: String, val content: String)

class MemoryStore(context: Context) {
    private val db = MemoryDb(context.applicationContext)
    private val crypto = KeystoreCrypto()
    private val secretPattern = Regex("(?i)(password|passwd|otp|one.time.password|cvv|pin|api.?key|token|secret)")

    fun remember(category: String, content: String): Boolean {
        val cleanCategory = category.trim().take(40)
        val clean = content.trim().take(2000)
        if (clean.isBlank() || cleanCategory.isBlank() || secretPattern.containsMatchIn(clean)) return false
        val encrypted = crypto.encrypt(clean)
        val values = ContentValues().apply {
            put("created_at", System.currentTimeMillis())
            put("category", cleanCategory)
            put("ciphertext", encrypted.first)
            put("iv", encrypted.second)
        }
        db.writableDatabase.insert("memories", null, values)
        return true
    }

    fun recent(limit: Int = 30): List<MemoryItem> {
        val result = mutableListOf<MemoryItem>()
        db.readableDatabase.query(
            "memories", arrayOf("id", "created_at", "category", "ciphertext", "iv"),
            null, null, null, null, "created_at DESC", limit.coerceIn(1, 100).toString()
        ).use { c ->
            while (c.moveToNext()) {
                val plain = runCatching { crypto.decrypt(c.getString(3), c.getString(4)) }.getOrNull() ?: continue
                result += MemoryItem(c.getLong(0), c.getLong(1), c.getString(2), plain)
            }
        }
        return result
    }

    fun delete(id: Long): Boolean =
        db.writableDatabase.delete("memories", "id=?", arrayOf(id.toString())) > 0

    fun clear() { db.writableDatabase.delete("memories", null, null) }

    private class MemoryDb(context: Context) : SQLiteOpenHelper(context, "jarvis_memory.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE memories(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at INTEGER NOT NULL,
                category TEXT NOT NULL,
                ciphertext TEXT NOT NULL,
                iv TEXT NOT NULL
            )""")
            db.execSQL("CREATE INDEX idx_memories_created ON memories(created_at DESC)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // No destructive automatic migration. Add explicit migrations when schema changes.
        }
    }

    private class KeystoreCrypto {
        private val alias = "amrish_voice_os_memory_v1"
        private fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            return generator.generateKey()
        }
        fun encrypt(value: String): Pair<String, String> {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val bytes = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(bytes, Base64.NO_WRAP) to
                Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        }
        fun decrypt(ciphertext: String, iv: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            return String(cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)), Charsets.UTF_8)
        }
    }
}
