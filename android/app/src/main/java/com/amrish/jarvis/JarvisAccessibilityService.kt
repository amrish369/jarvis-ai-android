package com.amrish.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class JarvisAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun getScreenSummary(): String {
        val root = rootInActiveWindow ?: return "No active window"
        val texts = mutableListOf<String>()
        collectTexts(root, texts, 0)
        return texts.take(40).joinToString(" | ").take(1500)
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, list: MutableList<String>, depth: Int) {
        if (node == null || depth > 12 || list.size > 40) return
        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (!text.isNullOrBlank()) list.add(text)
        else if (!desc.isNullOrBlank()) list.add(desc)
        for (i in 0 until node.childCount) {
            collectTexts(node.getChild(i), list, depth + 1)
        }
    }

    fun clickText(target: String): Boolean {
        if (target.isBlank()) return false
        val roots = listOfNotNull(rootInActiveWindow)
        for (root in roots) {
            val nodes = root.findAccessibilityNodeInfosByText(target)
            for (node in nodes) {
                val clickable = findClickableAncestor(node)
                if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    nodes.forEach { if (it !== node) it.recycle() }
                    return true
                }
            }
        }
        return false
    }

    fun typeText(value: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!focus.isEditable) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value.take(4000))
        }
        return focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findClickableAncestor(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var node: AccessibilityNodeInfo? = start
        repeat(8) {
            if (node == null) return null
            if (node!!.isClickable && node!!.isEnabled) return node
            node = node!!.parent
        }
        return null
    }

    fun tap(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x > resources.displayMetrics.widthPixels ||
            y > resources.displayMetrics.heightPixels) return false
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    fun global(type: String): Boolean = when (type.uppercase(Locale.ROOT)) {
        "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "NOTIFICATIONS" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "QUICK_SETTINGS" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        "POWER_DIALOG" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        else -> false
    }

    fun launchPackage(packageName: String): Boolean {
        val safe = packageName.take(180)
        val intent: Intent = packageManager.getLaunchIntentForPackage(safe) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}