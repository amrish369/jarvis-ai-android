package com.amrish.jarvis

import android.content.Context
import android.content.SharedPreferences

/** Small persisted user settings shared by the activity and the background services. */
object Prefs {
    private const val FILE = "control_x_settings"
    private fun sp(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun language(c: Context): String = sp(c).getString("language", "hi-IN") ?: "hi-IN"
    fun setLanguage(c: Context, v: String) = sp(c).edit().putString("language", v).apply()

    /** Floating Jarvis bubble on top of other apps (needs the accessibility service). */
    fun bubbleEnabled(c: Context): Boolean = sp(c).getBoolean("bubble_enabled", false)
    fun setBubbleEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("bubble_enabled", v).apply()

    fun bubbleY(c: Context): Int = sp(c).getInt("bubble_y", 600)
    fun bubbleRight(c: Context): Boolean = sp(c).getBoolean("bubble_right", true)
    fun setBubblePosition(c: Context, y: Int, right: Boolean) =
        sp(c).edit().putInt("bubble_y", y).putBoolean("bubble_right", right).apply()

    /** Agent may attach a screenshot when the accessibility text is not enough (Android 11+). */
    fun visionEnabled(c: Context): Boolean = sp(c).getBoolean("vision_enabled", true)
    fun setVisionEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("vision_enabled", v).apply()

    /** Use the on-device Vosk model for "Hey Jarvis" (downloaded once, about 37 MB). */
    fun offlineWakeEnabled(c: Context): Boolean = sp(c).getBoolean("offline_wake", true)
    fun setOfflineWakeEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("offline_wake", v).apply()
}
