package com.amrish.jarvis.autopilot

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat

/** Finds a phone number for a spoken contact name (needs READ_CONTACTS). */
object ContactResolver {
    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun findNumber(context: Context, name: String): String? {
        val query = name.trim()
        if (query.isBlank() || !hasPermission(context)) return null
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val matches = mutableListOf<Pair<String, String>>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$query%"),
                null
            )?.use { c ->
                while (c.moveToNext() && matches.size < 20) {
                    val n = c.getString(0).orEmpty()
                    val num = c.getString(1).orEmpty()
                    if (num.isNotBlank()) matches.add(n to num)
                }
            }
        } catch (_: Exception) { return null }
        return (matches.firstOrNull { it.first.equals(query, true) }
            ?: matches.firstOrNull { it.first.startsWith(query, true) }
            ?: matches.firstOrNull())?.second
    }

    /** Digits only with country code, as wa.me expects. Assumes India (+91) for 10-digit numbers. */
    fun toWhatsAppNumber(raw: String): String {
        var d = raw.filter { it.isDigit() }
        if (d.startsWith("0")) d = d.trimStart('0')
        if (d.length == 10) d = "91$d"
        return d
    }
}
