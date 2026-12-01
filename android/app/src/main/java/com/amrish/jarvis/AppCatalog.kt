package com.amrish.jarvis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.Locale
import com.amrish.jarvis.security.ActionPolicy

/** Discovers launchable apps at runtime; no per-app script/package alias is required. */
object AppCatalog {
    data class AppEntry(val label: String, val packageName: String)

    // Defense-in-depth denylist. This is intentionally conservative; it is not an
    // exhaustive registry of every financial app in every country.
    private val blockedPackages = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app", "net.one97.paytm", "com.paytmmall", "in.org.npci.upiapp",
        "com.sbi.SBIFreedomPlus", "com.sbi.lotusintouch", "com.icicibank.imobile",
        "com.axis.mobile", "com.csam.icici.bank.imobile", "com.hdfcbank.mobilebanking",
        "com.dbs.in",
        "com.cred.club", "com.phonepe.app",
        "com.upstox.app", "com.zerodha.kite3",
        "com.angelbroking.android", "com.nextbillion.groww",
        "in.amazon.mShop.android.shopping"
    )

    private val blockedNameHints = listOf(
        "bank", "banking", "wallet", "upi", "paytm", "phonepe", "gpay", "google pay",
        "credit card", "debit card", "investment", "trading", "broker", "finance",
        "cred", "groww", "zerodha", "upstox", "angel one",
        "mobikwik", "freecharge", "bhim", "jupiter", "slice"
    )

    fun isBlocked(label: String, packageName: String): Boolean {
        val pkg = packageName.lowercase(Locale.ROOT)
        val name = label.lowercase(Locale.ROOT)
        val blockedPackageHints = listOf("bank", "banking", "wallet", "upi", "phonepe", "paytm", "gpay", "paisa", "trading", "broker", "investment")
        return pkg in blockedPackages ||
            blockedNameHints.any { name.contains(it) } ||
            blockedPackageHints.any { pkg.contains(it) } ||
            ActionPolicy.isFinancialPackage(pkg)
    }

    fun installedLaunchableApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isBlank() || isBlocked(label, pkg) || pkg == context.packageName) null
                else AppEntry(label, pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
    }

    fun launchByName(context: Context, query: String): Boolean {
        val clean = query.trim().take(100)
        if (clean.isBlank()) return false
        val apps = installedLaunchableApps(context)
        val match = apps.firstOrNull { it.packageName.equals(clean, true) }
            ?: apps.firstOrNull { it.label.equals(clean, true) }
            ?: apps.firstOrNull { it.label.contains(clean, true) }
            ?: return false
        if (isBlocked(match.label, match.packageName)) return false
        val launch = context.packageManager.getLaunchIntentForPackage(match.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { context.startActivity(launch); true } catch (_: Exception) { false }
    }

    /** Opens the system dialer only; it never places a call. */
    fun openDialer(context: Context, number: String?): Boolean {
        val uri = number?.trim()?.takeIf { it.isNotEmpty() }?.let { Uri.fromParts("tel", it, null) }
        val intent = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { context.startActivity(intent); true } catch (_: Exception) { false }
    }
}
