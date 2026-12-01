package com.amrish.jarvis.agent

import android.content.Context
import android.content.Intent
import com.amrish.jarvis.AppCatalog
import com.amrish.jarvis.JarvisAccessibilityService
import com.amrish.jarvis.browser.BrowserActivity
import com.amrish.jarvis.security.ActionPolicy

class AndroidStepExecutor(private val context: Context) {
    fun execute(step: PlannedStep): Boolean {
        val p = step.params
        return when (step.action) {
            "none" -> true
            "launch_app" -> {
                val target = p.optString("app_name").ifBlank { p.optString("package") }
                val pkg = p.optString("package")
                if (pkg.isNotBlank() && ActionPolicy.isFinancialPackage(pkg)) false
                else AppCatalog.launchByName(context, target)
            }
            "open_dialer" -> AppCatalog.openDialer(
                context, p.optString("phone_number").takeIf { it.isNotBlank() }
            )
            "click_text" -> JarvisAccessibilityService.instance?.clickText(p.optString("target_text")) ?: false
            "type_text" -> JarvisAccessibilityService.instance?.typeText(p.optString("input_text")) ?: false
            "tap_xy" -> JarvisAccessibilityService.instance?.tap(
                p.optInt("x", -1), p.optInt("y", -1)
            ) ?: false
            "global_action" -> JarvisAccessibilityService.instance?.global(p.optString("global_type")) ?: false
            "open_url" -> {
                val url = p.optString("url")
                if (!ActionPolicy.isSafeHttpsUrl(url)) false
                else {
                    context.startActivity(
                        Intent(context, BrowserActivity::class.java)
                            .putExtra(BrowserActivity.EXTRA_URL, url)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
            }
            else -> false
        }
    }
}
