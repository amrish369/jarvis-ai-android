package com.amrish.jarvis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.text.Normalizer
import java.util.Locale
import com.amrish.jarvis.security.ActionPolicy

object AppCatalog {
    data class AppEntry(val label: String, val packageName: String)

    private val blockedPackages = setOf(
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app", "net.one97.paytm", "com.paytmmall",
        "in.org.npci.upiapp", "com.sbi.SBIFreedomPlus",
        "com.sbi.lotusintouch", "com.icicibank.imobile",
        "com.axis.mobile", "com.hdfcbank.mobilebanking",
        "com.cred.club", "com.upstox.app", "com.zerodha.kite3",
        "com.angelbroking.android", "com.nextbillion.groww"
    )

    private val blockedHints = listOf(
        "bank", "banking", "wallet", "upi", "paytm", "phonepe",
        "gpay", "google pay", "investment", "trading", "broker",
        "finance", "cred", "groww", "zerodha", "upstox",
        "mobikwik", "freecharge", "bhim", "jupiter", "slice"
    )

    private val aliases = mapOf(
        "gallery" to listOf("com.sec.android.gallery3d"),
        "photos" to listOf("com.google.android.apps.photos"),
        "instagram" to listOf("com.instagram.android"),
        "whatsapp" to listOf("com.whatsapp"),
        "youtube" to listOf("com.google.android.youtube"),
        "chrome" to listOf("com.android.chrome"),
        "camera" to listOf("com.sec.android.app.camera"),
        "settings" to listOf("com.android.settings"),
        "maps" to listOf("com.google.android.apps.maps"),
        "gmail" to listOf("com.google.android.gm"),
        "messages" to listOf("com.samsung.android.messaging",
            "com.google.android.apps.messaging"),
        "files" to listOf("com.sec.android.app.myfiles",
            "com.google.android.documentsui")
    )

    private val hindiAliases = mapOf(
        "गैलरी" to "gallery", "फोटो" to "photos", "फोटोज" to "photos",
        "इंस्टाग्राम" to "instagram", "व्हाट्सएप" to "whatsapp",
        "व्हाट्सऐप" to "whatsapp", "यूट्यूब" to "youtube",
        "कैमरा" to "camera", "सेटिंग्स" to "settings",
        "मैप्स" to "maps", "जीमेल" to "gmail",
        "फाइल" to "files", "मैसेज" to "messages"
    )

    private fun normalize(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]"), "")

    fun isBlocked(label: String, packageName: String): Boolean {
        val pkg = packageName.lowercase(Locale.ROOT)
        val name = label.lowercase(Locale.ROOT)
        return pkg in blockedPackages ||
            blockedHints.any { name.contains(it) || pkg.contains(it) } ||
            ActionPolicy.isFinancialPackage(pkg)
    }

    fun installedLaunchableApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)

        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isBlank() || pkg == context.packageName ||
                    isBlocked(label, pkg)) null
                else AppEntry(label, pkg)
            }
            .distinctBy { it.packageName }
    }

    private fun launchPackage(context: Context, pkg: String): Boolean {
        if (pkg.isBlank() || isBlocked("", pkg)) return false
        val intent = try {
            context.packageManager.getLaunchIntentForPackage(pkg)
        } catch (_: Exception) {
            null
        } ?: return false

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun launchByName(context: Context, query: String): Boolean {
        val clean = query.trim().take(100)
        if (clean.isBlank()) return false

        // Try a package ID returned by the AI first.
        if (clean.contains('.') && launchPackage(context, clean)) return true

        val spoken = hindiAliases[clean.lowercase(Locale.ROOT)] ?: clean
        val key = normalize(spoken)
        val alias = aliases.keys.firstOrNull { normalize(it) == key }

        // Resolve common Hindi and English names to known package IDs.
        if (alias != null) {
            for (pkg in aliases[alias].orEmpty()) {
                if (launchPackage(context, pkg)) return true
            }
        }

        // Fallback: discover installed launcher apps and match their labels.
        val apps = installedLaunchableApps(context)
        val match = apps.firstOrNull {
            normalize(it.packageName) == key
        } ?: apps.firstOrNull {
            normalize(it.label) == key
        } ?: apps.firstOrNull {
            normalize(it.label).startsWith(key)
        } ?: apps.firstOrNull {
            val label = normalize(it.label)
            key.length >= 3 && label.contains(key)
        } ?: return false

        return launchPackage(context, match.packageName)
    }

    fun openDialer(context: Context, number: String?): Boolean {
        val uri = number?.trim()?.takeIf { it.isNotEmpty() }?.let {
            Uri.fromParts("tel", it, null)
        }
        val intent = Intent(Intent.ACTION_DIAL, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
