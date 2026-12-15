package com.amrish.jarvis.autopilot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.amrish.jarvis.security.KeystoreCipher
import org.json.JSONArray
import org.json.JSONObject

data class TaskCheckpoint(
    val id: String,
    val goal: String,
    val language: String,
    val steps: JSONArray,
    val status: String,
    val updatedAt: Long,
    val stepCount: Int
)

/**
 * Saves the agent's progress after every step. Goal and steps are encrypted with a Keystore key;
 * only status, time and step count are stored in clear so the app can decide about resuming.
 * Keeps the last [KEEP] tasks as history.
 */
class CheckpointStore(context: Context) {
    private val db = Db(context.applicationContext)
    private val cipher = KeystoreCipher("amrish_voice_os_tasks_v1")

    fun save(cp: TaskCheckpoint) {
        val payload = JSONObject().put("goal", cp.goal).put("language", cp.language).put("steps", cp.steps).toString()
        val (ct, iv) = cipher.encryptString(payload)
        val v = ContentValues().apply {
            put("id", cp.id); put("status", cp.status); put("updated_at", cp.updatedAt)
            put("step_count", cp.stepCount); put("ct", ct); put("iv", iv)
        }
        db.writableDatabase.insertWithOnConflict("tasks", null, v, SQLiteDatabase.CONFLICT_REPLACE)
        prune()
    }

    fun setStatus(id: String, status: String, now: Long = System.currentTimeMillis()) {
        val v = ContentValues().apply { put("status", status); put("updated_at", now) }
        db.writableDatabase.update("tasks", v, "id=?", arrayOf(id))
    }

    /** Most recent task, decrypted, or null. A task that cannot be decrypted is dropped. */
    fun latest(): TaskCheckpoint? {
        db.readableDatabase.query("tasks", arrayOf("id", "status", "updated_at", "step_count", "ct", "iv"),
            null, null, null, null, "updated_at DESC", "1").use { c ->
            if (!c.moveToFirst()) return null
            val id = c.getString(0)
            return runCatching {
                val j = JSONObject(cipher.decryptString(c.getString(4), c.getString(5)))
                TaskCheckpoint(id, j.getString("goal"), j.optString("language", "hi-IN"),
                    j.optJSONArray("steps") ?: JSONArray(), c.getString(1), c.getLong(2), c.getInt(3))
            }.getOrElse { db.writableDatabase.delete("tasks", "id=?", arrayOf(id)); null }
        }
    }

    /** On app start: anything still marked running was killed mid-way. */
    fun markRunningAsInterrupted() {
        val v = ContentValues().apply { put("status", TaskStatus.INTERRUPTED) }
        db.writableDatabase.update("tasks", v, "status IN (?, ?)", arrayOf(TaskStatus.RUNNING, TaskStatus.WAITING_CONFIRMATION))
    }

    fun clearAll() { db.writableDatabase.delete("tasks", null, null) }

    private fun prune() {
        db.writableDatabase.execSQL(
            "DELETE FROM tasks WHERE id NOT IN (SELECT id FROM tasks ORDER BY updated_at DESC LIMIT $KEEP)"
        )
    }

    private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "agent_tasks.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE tasks(
                id TEXT PRIMARY KEY, status TEXT NOT NULL, updated_at INTEGER NOT NULL,
                step_count INTEGER NOT NULL, ct TEXT NOT NULL, iv TEXT NOT NULL)""")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    companion object { const val KEEP = 20 }
}
