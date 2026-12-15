package com.amrish.jarvis

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import java.util.concurrent.CopyOnWriteArraySet

/** Phone-control state. "Enabled in Settings" and "service actually connected" are tracked separately. */
enum class ControlState { DISABLED, CONNECTING, CONNECTED, DISCONNECTED }

/**
 * Single source of truth for whether Control X can control the phone.
 *
 * Android (and especially Samsung One UI) can show the toggle ON while the service is not bound yet:
 * right after an app update, after the process was put to sleep, or while the system is rebinding.
 * That is CONNECTING (for a grace period) and then DISCONNECTED — never DISABLED/"off".
 */
object AccessibilityStatus {
    /** How long an enabled-but-unbound service is shown as CONNECTING before it counts as DISCONNECTED. */
    const val CONNECT_GRACE_MS = 10_000L

    // Lazy: the pure helpers below are unit-tested on the JVM, where Looper is not available.
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val listeners = CopyOnWriteArraySet<(ControlState) -> Unit>()
    @Volatile private var pendingSince = 0L
    @Volatile private var lastState: ControlState? = null

    // ── pure logic (unit tested) ──

    /**
     * True when [setting] (Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, ':'-separated) contains this service.
     * Accepts the full form `pkg/pkg.Cls` and the short form `pkg/.Cls`, case-insensitively (Samsung writes both).
     */
    fun listContains(setting: String?, pkg: String, cls: String): Boolean {
        if (setting.isNullOrBlank()) return false
        return setting.split(':').map { it.trim() }.any { entry ->
            val slash = entry.indexOf('/')
            if (slash <= 0 || slash == entry.length - 1) return@any false
            val p = entry.substring(0, slash)
            var c = entry.substring(slash + 1)
            if (c.startsWith(".")) c = p + c
            p.equals(pkg, ignoreCase = true) && c.equals(cls, ignoreCase = true)
        }
    }

    /** Decides the state. A live connection always wins, even if reading Settings failed. */
    fun decide(enabledInSettings: Boolean, connected: Boolean, msWaitingForConnection: Long): ControlState = when {
        connected -> ControlState.CONNECTED
        !enabledInSettings -> ControlState.DISABLED
        msWaitingForConnection < CONNECT_GRACE_MS -> ControlState.CONNECTING
        else -> ControlState.DISCONNECTED
    }

    // ── Android ──

    fun isEnabledInSettings(ctx: Context): Boolean {
        val pkg = ctx.packageName
        val cls = JarvisAccessibilityService::class.java.name
        try {
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)?.forEach { info ->
                val si = info.resolveInfo?.serviceInfo ?: return@forEach
                if (si.packageName == pkg && si.name == cls) return true
            }
        } catch (_: Exception) { }
        // Fallback: some One UI builds only list a service in the secure setting until it is bound.
        val setting = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        } catch (_: Exception) { null }
        return listContains(setting, pkg, cls)
    }

    /** Current state; also starts/clears the CONNECTING timer. Safe from any thread. */
    fun current(ctx: Context): ControlState {
        val connected = JarvisAccessibilityService.isConnected()
        val enabled = connected || isEnabledInSettings(ctx.applicationContext ?: ctx)
        val now = SystemClock.elapsedRealtime()
        if (connected || !enabled) pendingSince = 0L
        else if (pendingSince == 0L) pendingSince = now
        val waited = if (pendingSince == 0L) 0L else now - pendingSince
        return decide(enabled, connected, waited).also { lastState = it }
    }

    /** Called by the service on connect / unbind / destroy, and by Settings observers. */
    fun onChanged(ctx: Context, restartGrace: Boolean = false) {
        // A fresh unbind or a Settings toggle restarts the grace period, so it shows CONNECTING, not off.
        if (restartGrace && !JarvisAccessibilityService.isConnected()) pendingSince = 0L
        val s = current(ctx)
        main.post { listeners.forEach { l -> try { l(s) } catch (_: Exception) { } } }
    }

    fun addListener(l: (ControlState) -> Unit) { listeners.add(l) }
    fun removeListener(l: (ControlState) -> Unit) { listeners.remove(l) }

    /**
     * Waits (on the main thread, without blocking) until the service is connected, it is disabled,
     * or [timeoutMs] passes. Calls [done] with the live service or null.
     */
    fun awaitService(ctx: Context, timeoutMs: Long, isCancelled: () -> Boolean = { false }, done: (JarvisAccessibilityService?) -> Unit) {
        val start = SystemClock.elapsedRealtime()
        fun poll() {
            if (isCancelled()) return
            val live = JarvisAccessibilityService.instance
            if (live != null) { done(live); return }
            val state = current(ctx)
            if (state == ControlState.DISABLED || SystemClock.elapsedRealtime() - start >= timeoutMs) { done(null); return }
            main.postDelayed({ poll() }, 250L)
        }
        main.post { poll() }
    }

    /** Short status line for the main screen. */
    fun statusLine(state: ControlState): String = when (state) {
        ControlState.CONNECTED -> "CONTROL ENGINE ONLINE"
        ControlState.CONNECTING -> "PHONE CONTROL CONNECTING…"
        ControlState.DISCONNECTED -> "PHONE CONTROL NOT CONNECTED — OPEN PERMISSIONS"
        ControlState.DISABLED -> "ENABLE ACCESSIBILITY CONTROL"
    }

    /** Message given to the user/AI when a screen action cannot run. */
    fun unavailableMessage(state: ControlState): String = when (state) {
        ControlState.CONNECTED -> "Phone control is connected."
        ControlState.CONNECTING -> "Phone control is still connecting. Try again in a few seconds."
        ControlState.DISCONNECTED -> "Control X Accessibility is ON in Settings but Android has not connected it. " +
            "On Samsung: Settings › Battery › Background usage limits › add Control X to Never sleeping apps, then reopen Control X."
        ControlState.DISABLED -> "Phone control is off. Enable Control X in Accessibility settings."
    }

    /** Longer explanation for the permission centre. */
    fun details(state: ControlState): String = when (state) {
        ControlState.CONNECTED -> "CONNECTED (working)"
        ControlState.CONNECTING -> "ENABLED — CONNECTING… (wait a few seconds)"
        ControlState.DISCONNECTED -> "ENABLED BUT NOT CONNECTED\nSamsung: Battery › Background usage limits › Never sleeping apps › add Control X. " +
            "Then reopen Control X. If it still does not connect, restart the phone."
        ControlState.DISABLED -> "DISABLED"
    }
}
