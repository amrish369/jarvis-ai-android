package com.amrish.jarvis

import android.net.Uri
import java.util.Locale

/** Safe, user-requested browser intents. This never runs JavaScript or submits a page. */
object BrowserActions {
    fun openUrl(rawUrl: String): Boolean {
        val value = rawUrl.trim().take(2048)
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
            return false
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            JarvisApplicationContext.context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun searchWeb(query: String): Boolean {
        val clean = query.trim().take(500)
        if (clean.isBlank()) return false
        val uri = Uri.parse("https://www.google.com/search")
            .buildUpon().appendQueryParameter("q", clean).build()
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            JarvisApplicationContext.context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
