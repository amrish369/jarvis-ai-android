package com.amrish.jarvis

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class JarvisApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .build()

    private fun authRequest(url: String, body: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (BuildConfig.API_TOKEN.isNotBlank()) {
            builder.header("Authorization", "Bearer ${BuildConfig.API_TOKEN}")
        }
        return builder
    }

    fun startTask(text: String, language: String, callback: (Result<JarvisAction>) -> Unit) {
        val body = JSONObject()
            .put("text", text.take(1500))
            .put("language", language)
            .toString()
        val request = authRequest(
            BuildConfig.API_BASE_URL.trimEnd('/') + "/v1/task",
            body
        ).build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                callback(Result.failure(e))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        callback(Result.failure(IllegalStateException("Server error: HTTP ${it.code}")))
                        return
                    }
                    try {
                        val payload = JSONObject(it.body?.string().orEmpty())
                        callback(Result.success(JarvisAction.parse(payload)))
                    } catch (e: Exception) {
                        callback(Result.failure(e))
                    }
                }
            }
        })
    }

    fun sendFeedback(
        sessionId: String,
        success: Boolean,
        error: String?,
        screenSummary: String?,
        callback: (Result<JarvisAction>) -> Unit
    ) {
        val body = JSONObject()
            .put("success", success)
            .put("error", error ?: JSONObject.NULL)
            .put("screen_summary", screenSummary ?: JSONObject.NULL)
            .toString()
        val request = authRequest(
            BuildConfig.API_BASE_URL.trimEnd('/') + "/v1/task/$sessionId/feedback",
            body
        ).build()

        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                callback(Result.failure(e))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        callback(Result.failure(IllegalStateException("Feedback error: HTTP ${it.code}")))
                        return
                    }
                    try {
                        val payload = JSONObject(it.body?.string().orEmpty())
                        callback(Result.success(JarvisAction.parse(payload)))
                    } catch (e: Exception) {
                        callback(Result.failure(e))
                    }
                }
            }
        })
    }
}