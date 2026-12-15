package com.amrish.jarvis.learning

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Day-by-day self improvement, kept on the phone only.
 * Every finished task is saved with what was done and whether it worked. The next time a similar
 * goal comes, the AI gets these past results as hints (repeat what worked, avoid what failed).
 * App names that worked are remembered so "open X" gets faster. Saying "galat" right after a task
 * marks it as failed. Nothing here leaves the phone except short hint lines sent with agent steps.
 */
object LearningStore {
    private const val FILE = "control_x_learning"
    private const val MAX = 150
    private lateinit var sp: SharedPreferences
    private val lock = Any()

    fun init(c: Context) {
        if (!::sp.isInitialized) sp = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    private fun ready() = ::sp.isInitialized

    private fun load(): MutableList<Experience> {
        if (!ready()) return mutableListOf()
        val arr = try { JSONArray(sp.getString("items", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Experience(it.optString("g"), it.optString("r"), it.optBoolean("s"), it.optString("n"), it.optLong("t"))
            }
        }.toMutableList()
    }

    private fun save(list: List<Experience>) {
        val arr = JSONArray()
        list.takeLast(MAX).forEach {
            arr.put(JSONObject().put("g", it.goal).put("r", it.recipe).put("s", it.success).put("n", it.note).put("t", it.time))
        }
        sp.edit().putString("items", arr.toString()).apply()
    }

    fun record(goal: String, recipe: String, success: Boolean, note: String = "") {
        if (!ready() || goal.isBlank()) return
        synchronized(lock) {
            val list = load()
            list.add(Experience(goal.take(200), recipe.take(400), success, note.take(160), System.currentTimeMillis()))
            save(list)
            bumpDay(success)
        }
    }

    /** "galat" right after a task: the last task is remembered as failed. */
    fun markLastWrong(): Boolean {
        if (!ready()) return false
        synchronized(lock) {
            val list = load()
            val last = list.lastOrNull() ?: return false
            if (System.currentTimeMillis() - last.time > 120_000) return false
            list[list.size - 1] = last.copy(success = false, note = "user said this was wrong")
            save(list)
            return true
        }
    }

    fun hintsFor(goal: String): String = if (!ready()) "" else synchronized(lock) { ExperienceMatch.hints(goal, load()) }

    // ── learned app names ──

    fun appFor(spoken: String): String? = if (!ready()) null else sp.getString("app:" + spoken.lowercase(Locale.ROOT).trim(), null)

    fun rememberApp(spoken: String, appName: String) {
        if (ready()) sp.edit().putString("app:" + spoken.lowercase(Locale.ROOT).trim(), appName).apply()
    }

    // ── daily progress ──

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun bumpDay(success: Boolean) {
        val key = "day:" + today()
        val o = try { JSONObject(sp.getString(key, "{}")) } catch (_: Exception) { JSONObject() }
        o.put("total", o.optInt("total") + 1)
        if (success) o.put("ok", o.optInt("ok") + 1)
        sp.edit().putString(key, o.toString()).apply()
    }

    /** Human summary for the Settings screen: last 7 days and what was learned. */
    fun summary(): String {
        if (!ready()) return "Nothing learned yet."
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val day = 86_400_000L
        val lines = (6 downTo 0).mapNotNull { back ->
            val d = fmt.format(Date(System.currentTimeMillis() - back * day))
            val o = try { JSONObject(sp.getString("day:$d", "{}")) } catch (_: Exception) { JSONObject() }
            val total = o.optInt("total")
            if (total == 0) null else "$d: ${o.optInt("ok")}/$total tasks worked (${o.optInt("ok") * 100 / total}%)"
        }
        val list = load()
        val learned = list.takeLast(6).reversed().joinToString("\n") {
            (if (it.success) "✓ " else "✗ ") + it.goal.take(60) + if (it.note.isNotBlank()) " — ${it.note.take(60)}" else ""
        }
        val apps = sp.all.keys.count { it.startsWith("app:") }
        return buildString {
            append("Tasks remembered: ${list.size}. App names learned: $apps.\n\n")
            append(if (lines.isEmpty()) "No tasks in the last 7 days." else lines.joinToString("\n"))
            if (learned.isNotBlank()) append("\n\nRecent:\n").append(learned)
        }
    }

    fun clear() { if (ready()) sp.edit().clear().apply() }
}
