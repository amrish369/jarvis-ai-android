package com.amrish.jarvis.security

import android.net.Uri

/**
 * Local policy is authoritative. The model may propose; this class decides whether
 * a proposed operation is eligible to run on this device.
 */
object ActionPolicy {
    private val blockedPackageFragments = listOf(
        "bank", "banking", "wallet", "upi", "phonepe", "paytm", "gpay",
        "paisa", "trading", "broker", "investment", "stock"
    )
    private val blockedHostFragments = listOf(
        "bank", "banking", "upi", "phonepe", "paytm", "gpay", "wallet",
        "trading", "broker", "investment", "demat", "stock"
    )

    fun isFinancialPackage(packageName: String): Boolean {
        val p = packageName.lowercase()
        return blockedPackageFragments.any { hint -> p.contains(hint) }
    }

    fun isFinancialHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return true
        return h.isBlank() || blockedHostFragments.any { hint -> h.contains(hint) }
    }

    fun isSafeHttpsUrl(raw: String): Boolean {
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            !uri.host.isNullOrBlank() &&
            !isFinancialHost(uri.host)
    }

    fun requiresConfirmation(action: String): Boolean =
        action in setOf("click_text", "type_text", "tap_xy", "open_url")
}
