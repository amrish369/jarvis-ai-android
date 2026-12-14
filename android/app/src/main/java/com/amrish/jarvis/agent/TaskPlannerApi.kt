package com.amrish.jarvis.agent

import com.amrish.jarvis.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class TaskPlannerApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    fun createPlan(text: String, language: String, callback: (Result<TaskPlan>) -> Unit) {
        val payload = JSONObject().put("text", text.take(1500)).put("language", language)
            .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(BuildConfig.API_BASE_URL.trimEnd('/') + "/v1/plan")
            .post(payload)
            .apply {
                com.amrish.jarvis.auth.AuthStore.bearer()?.let { header("Authorization", "Bearer $it") }
            }
            .build()
        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) = callback(Result.failure(e))
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (it.code == 401) com.amrish.jarvis.auth.AuthStore.onUnauthorized()
                        callback(Result.failure(IllegalStateException("Planner HTTP ${it.code}")))
                        return
                    }
                    runCatching { TaskPlan.parse(JSONObject(it.body?.string().orEmpty())) }
                        .onSuccess { callback(Result.success(it)) }
                        .onFailure { error -> callback(Result.failure(error)) }
                }
            }
        })
    }
}
