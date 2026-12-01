package com.amrish.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.amrish.jarvis.security.ActionPolicy
import java.util.Locale

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }

    @Volatile
    private var foregroundPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.packageName?.toString()?.let {
            foregroundPackage = it
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        foregroundPackage = null
        super.onDestroy()
    }

    private fun isFinancialScreen(): Boolean =
        ActionPolicy.isFinancialPackage(foregroundPackage.orEmpty())

    fun clickText(target: String): Boolean {
        if (target.isBlank() || isFinancialScreen()) return false

        val root = rootInActiveWindow ?: return false
        try {
            val nodes = root.findAccessibilityNodeInfosByText(target)
            try {
                for (node in nodes) {
                    val clickable = findClickableAncestor(node) ?: continue
                    try {
                        if (clickable.performAction(
                                AccessibilityNodeInfo.ACTION_CLICK
                            )
                        ) return true
                    } finally {
                        if (clickable !== node) clickable.recycle()
                    }
                }
            } finally {
                nodes.forEach { it.recycle() }
            }
        } finally {
            root.recycle()
        }
        return false
    }

    fun typeText(value: String): Boolean {
        if (value.isBlank() || isFinancialScreen()) return false

        val root = rootInActiveWindow ?: return false
        try {
            val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return false
            try {
                if (!focus.isEditable || !focus.isEnabled) return false

                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        value.take(4000)
                    )
                }
                return focus.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    args
                )
            } finally {
                focus.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    private fun findClickableAncestor(
        start: AccessibilityNodeInfo
    ): AccessibilityNodeInfo? {
        var current = start
        var ownsCurrent = false

        repeat(8) {
            if (current.isClickable && current.isEnabled) {
                return if (ownsCurrent) current else AccessibilityNodeInfo.obtain(current)
            }

            val parent = current.parent
            if (ownsCurrent) current.recycle()
            current = parent ?: return null
            ownsCurrent = true
        }

        if (ownsCurrent) current.recycle()
        return null
    }

    private fun isInsideScreen(x: Int, y: Int): Boolean {
        val metrics = resources.displayMetrics
        return x in 0 until metrics.widthPixels &&
            y in 0 until metrics.heightPixels
    }

    fun tap(x: Int, y: Int): Boolean {
        if (isFinancialScreen() || !isInsideScreen(x, y)) return false

        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()

        return dispatchGesture(gesture, null, null)
    }

    fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long = 350
    ): Boolean {
        if (isFinancialScreen()) return false
        if (!isInsideScreen(x1, y1) || !isInsideScreen(x2, y2)) return false

        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(
                GestureDescription.StrokeDescription(
                    path, 0, durationMs.coerceIn(100, 1500)
                )
            )
            .build()

        return dispatchGesture(gesture, null, null)
    }

    fun global(type: String): Boolean =
        when (type.uppercase(Locale.ROOT)) {
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "POWER_DIALOG" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            else -> false
        }

    fun launchPackage(packageName: String): Boolean {
        val safe = packageName.trim().take(180)
        if (safe.isBlank() || ActionPolicy.isFinancialPackage(safe)) return false

        val intent: Intent =
            packageManager.getLaunchIntentForPackage(safe) ?: return false

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
