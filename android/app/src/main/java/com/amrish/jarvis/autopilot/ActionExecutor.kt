package com.amrish.jarvis.autopilot

import com.amrish.jarvis.AccessibilityStatus
import com.amrish.jarvis.AppCatalog
import com.amrish.jarvis.JarvisAccessibilityService
import com.amrish.jarvis.security.ActionPolicy

import android.Manifest
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** Runs one validated action on the phone. Returns null on success or a short error for the AI. */
class ActionExecutor(private val app: Context) {

    /** Activities are started from the accessibility service when possible: Android allows that from the background. */
    private val ctx: Context get() = JarvisAccessibilityService.instance ?: app
    private val service get() = JarvisAccessibilityService.instance

    fun execute(action: String, p: JSONObject): String? {
        return try {
        when (action) {
            "none", "wait", "research_web" -> null
            "launch_app" -> if (AppCatalog.launchByName(ctx, p.optString("app_name"))) null else "App not found or blocked: ${p.optString("app_name")}"
            "open_url" -> if (ActionPolicy.isSafeHttpsUrl(p.optString("url"))) view(Uri.parse(p.optString("url"))) else "Only safe https links (finance sites blocked)"
            "web_search" -> webSearch(p.optString("query"))
            "youtube" -> youtube(p.optString("query"))
            "maps" -> maps(p.optString("query"), p.optBoolean("navigate", false))
            "set_alarm" -> start(Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, p.optInt("hour"))
                .putExtra(AlarmClock.EXTRA_MINUTES, p.optInt("minute"))
                .putExtra(AlarmClock.EXTRA_MESSAGE, p.optString("label", "Control X"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            "set_timer" -> start(Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, p.optInt("seconds"))
                .putExtra(AlarmClock.EXTRA_MESSAGE, p.optString("label", "Control X"))
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            "open_dialer" -> if (AppCatalog.openDialer(ctx, p.optString("phone_number").takeIf { it.isNotBlank() })) null else "Dialer not available"
            "call" -> call(p)
            "compose_sms" -> {
                val num = recipient(p) ?: return "Contact not found. Give the number or allow Contacts permission."
                start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num))).putExtra("sms_body", p.optString("message")))
            }
            "whatsapp" -> {
                val num = recipient(p) ?: return "Contact not found. Give the number or allow Contacts permission."
                val msg = p.optString("message")
                val url = "https://wa.me/" + ContactResolver.toWhatsAppNumber(num) + if (msg.isNotBlank()) "?text=" + Uri.encode(msg) else ""
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { installed(it) }
                if (pkg != null) i.setPackage(pkg)
                start(i)
            }
            "click" -> service?.let { if (it.clickIndex(p.optInt("index", -1))) null else "Could not click element ${p.optInt("index")}" } ?: noService()
            "click_text" -> service?.let { if (it.clickText(p.optString("target_text"))) null else "Text not found on screen: ${p.optString("target_text")}" } ?: noService()
            "tap_point" -> service?.let { if (it.tapNormalized(p.optInt("x", -1), p.optInt("y", -1))) null else "Could not tap that point" } ?: noService()
            "long_press" -> service?.let { if (it.longPressIndex(p.optInt("index", -1))) null else "Long press failed" } ?: noService()
            "type_text" -> service?.let {
                val idx = if (p.has("index")) p.optInt("index") else null
                if (it.typeText(p.optString("input_text"), idx)) null else "No text field found"
            } ?: noService()
            "scroll" -> service?.let {
                val idx = if (p.has("index")) p.optInt("index") else null
                if (it.scroll(p.optString("direction"), idx)) null else "Scroll failed"
            } ?: noService()
            "global_action" -> service?.let { if (it.global(p.optString("global_type"))) null else "Global action failed" } ?: noService()
            "torch" -> torch(p.optString("state") == "on")
            "volume" -> volume(p.optString("direction"))
            "media" -> media(p.optString("command"))
            "open_settings" -> start(Intent(settingsAction(p.optString("page"))))
            else -> "Unsupported action $action"
        }
    } catch (e: SecurityException) {
        "Permission denied: ${e.message?.take(100)}"
    } catch (e: Exception) {
        "Error: ${e.message?.take(120) ?: e.javaClass.simpleName}"
    }
    }

    /** Exact reason a screen action cannot run: off, still connecting, or enabled-but-not-connected. */
    private fun noService(): String = AccessibilityStatus.unavailableMessage(AccessibilityStatus.current(app))

    private fun start(intent: Intent): String? {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(intent); null } catch (_: ActivityNotFoundException) { "No app can handle this" }
    }

    private fun view(uri: Uri) = start(Intent(Intent.ACTION_VIEW, uri))

    private fun installed(pkg: String) = try { app.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    private fun webSearch(q: String): String? {
        return start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q))
            ?.let { view(Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))) }
    }

    private fun youtube(q: String): String? {
        if (installed("com.google.android.youtube")) {
            val i = Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q)
            if (start(i) == null) return null
        }
        return view(Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
    }

    private fun maps(q: String, navigate: Boolean): String? {
        val uri = if (navigate) Uri.parse("google.navigation:q=" + Uri.encode(q)) else Uri.parse("geo:0,0?q=" + Uri.encode(q))
        return start(Intent(Intent.ACTION_VIEW, uri))?.let { view(Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(q))) }
    }

    private fun recipient(p: JSONObject): String? =
        p.optString("phone_number").takeIf { it.any(Char::isDigit) }
            ?: p.optString("contact_name").takeIf { it.isNotBlank() }?.let { ContactResolver.findNumber(app, it) }

    private fun call(p: JSONObject): String? {
        val num = recipient(p) ?: return "Contact not found. Give the number or allow Contacts permission."
        val canCall = ContextCompat.checkSelfPermission(app, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        return if (canCall) start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", num, null)))
        else if (AppCatalog.openDialer(ctx, num)) null else "Dialer not available"
    }

    private fun torch(on: Boolean): String? {
        val cm = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "No flashlight"
        cm.setTorchMode(id, on)
        return null
    }

    private fun volume(dir: String): String? {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val s = AudioManager.STREAM_MUSIC
        when (dir) {
            "up" -> repeat(2) { am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI) }
            "down" -> repeat(2) { am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI) }
            "mute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            "unmute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            "max" -> am.setStreamVolume(s, am.getStreamMaxVolume(s), AudioManager.FLAG_SHOW_UI)
            else -> return "Unknown volume direction"
        }
        return null
    }

    private fun media(cmd: String): String? {
        val code = when (cmd) {
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return "Unknown media command"
        }
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return null
    }

    private fun settingsAction(page: String) = when (page) {
        "wifi" -> Settings.ACTION_WIFI_SETTINGS
        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
        "display" -> Settings.ACTION_DISPLAY_SETTINGS
        "sound" -> Settings.ACTION_SOUND_SETTINGS
        "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
        "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
        "apps" -> Settings.ACTION_APPLICATION_SETTINGS
        "notifications" -> Settings.ACTION_SETTINGS
        "date" -> Settings.ACTION_DATE_SETTINGS
        "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
        "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
        "mobile_data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
        "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
        "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
        else -> Settings.ACTION_SETTINGS
    }

    companion object {
        /** Screen actions that need the live accessibility service. */
        val SCREEN_ACTIONS = setOf("click", "click_text", "tap_point", "long_press", "type_text", "scroll", "global_action")
        const val NO_SERVICE = "Phone control is off. Enable Control X in Accessibility settings."
    }
}
