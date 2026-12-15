package com.amrish.jarvis.autopilot

import com.amrish.jarvis.BuildConfig
import com.amrish.jarvis.auth.AuthStore

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Talks to the jarvis-ai-gateway Cloudflare Worker. */
class AgentApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .build()

    private fun post(path: String, body: JSONObject, callback: (Result<JSONObject>) -> Unit) {
        val builder = Request.Builder()
            .url(BuildConfig.API_BASE_URL.trimEnd('/') + path)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        AuthStore.bearer()?.let { builder.header("Authorization", "Bearer $it") }
        client.newCall(builder.build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) = callback(Result.failure(e))
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    val text = it.body?.string().orEmpty()
                    if (!it.isSuccessful) {
                        if (it.code == 401) AuthStore.onUnauthorized()
                        val reason = when (it.code) {
                            401 -> "Not authorised. Settings → Pair this device (HTTP 401)"
                            404 -> "Server par ye feature nahi hai (HTTP 404)"
                            429 -> "Bahut zyada requests, thoda ruko (HTTP 429)"
                            503 -> "AI abhi busy hai (HTTP 503)"
                            else -> "Server error HTTP ${it.code}"
                        }
                        callback(Result.failure(IllegalStateException(reason)))
                        return
                    }
                    try { callback(Result.success(JSONObject(text))) } catch (e: Exception) { callback(Result.failure(e)) }
                }
            }
        })
    }

    /** Asks the agent for the next action. */
    fun agentStep(
        goal: String,
        language: String,
        steps: JSONArray,
        screen: String,
        foregroundApp: String,
        screenshot: String?,
        experience: String,
        notepad: String,
        taskState: JSONObject? = null,
        callback: (Result<AgentAction>) -> Unit
    ) {
        val body = JSONObject()
            .put("goal", goal.take(1500))
            .put("language", language)
            .put("steps", steps)
            .put("screen", screen.take(6000))
            .put("foreground_app", foregroundApp.take(120))
            .put("accessibility_on", screen.startsWith("Control X accessibility service: ON"))
        // Past results of similar tasks from this phone (self-improvement); the gateway shows them to the AI.
        if (experience.isNotBlank()) body.put("experience", experience.take(1200))
        // The agent's plan and progress from the previous step (Worker v6 gives it back each turn).
        if (notepad.isNotBlank()) body.put("notepad", notepad.take(1200))
        // Task facts kept on the phone across retries and provider fallback (e.g. playback must be verified).
        taskState?.let { if (it.has("playback_required")) body.put("playback_required", it.optBoolean("playback_required")) }
        // Small JPEG (base64) only when vision is needed; the gateway sends it to a vision model.
        if (!screenshot.isNullOrEmpty() && screenshot.length <= MAX_SCREENSHOT_CHARS) body.put("screenshot", screenshot)
        post("/v1/agent/step", body) { r -> callback(r.mapCatching { AgentAction.parse(it) }) }
    }

    private companion object { const val MAX_SCREENSHOT_CHARS = 1_400_000 }

    /** Web research with a spoken answer. */
    fun research(query: String, language: String, callback: (Result<String>) -> Unit) {
        val body = JSONObject().put("query", query.take(1000)).put("language", language)
        post("/v1/research", body) { r -> callback(r.mapCatching { it.getString("answer") }) }
    }
}
