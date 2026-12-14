package com.amrish.jarvis

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Locale

object BrowserAutomation {
    private val blocked = listOf(
        "bank", "banking", "upi", "phonepe", "paytm", "gpay",
        "wallet", "trading", "broker", "investment", "demat",
        "stock", "groww", "zerodha", "angelone", "upstox", "cred"
    )

    fun openHttps(context: Context, rawUrl: String): Boolean {
        val uri = try { Uri.parse(rawUrl.trim().take(2048)) }
        catch (_: Exception) { return false }

        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
            ?: return false

        if (!uri.scheme.equals("https", true)) return false
        if (host.isBlank() || host.contains("..")) return false
        if (uri.userInfo != null) return false
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))) return false
        if (blocked.any { host.contains(it) }) return false

        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
