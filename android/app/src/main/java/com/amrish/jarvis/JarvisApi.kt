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
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()


    fun research(
        query: String,
        language: String,
        history: List<Pair<String, String>>,
        callback: (Result<String>) -> Unit
    ) {
        val historyJson = org.json.JSONArray()
        history.takeLast(8).forEach { (role, content) ->
            historyJson.put(JSONObject().put("role", role).put("content", content.take(1200)))
        }

        val body = JSONObject()
            .put("query", query.take(1000))
            .put("language", language)
            .put("history", historyJson)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val requestBuilder = Request.Builder()
            .url(BuildConfig.API_BASE_URL.trimEnd('/') + "/v1/research")
            .post(body)

        if (BuildConfig.API_TOKEN.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer " + BuildConfig.API_TOKEN)
        }

        client.newCall(requestBuilder.build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                callback(Result.failure(e))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        callback(Result.failure(
                            IllegalStateException("Research server error: HTTP ${it.code}")
                        ))
                        return
                    }
                    try {
                        val json = JSONObject(it.body?.string().orEmpty())
                        callback(Result.success(json.optString("answer")))
                    } catch (e: Exception) {
                        callback(Result.failure(e))
                    }
                }
            }
        })
    }

    fun decide(text: String, language: String, callback: (Result<JarvisAction>) -> Unit) {
        val body = JSONObject()
            .put("text", text.take(1500))
            .put("language", language)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val requestBuilder = Request.Builder()
            .url(BuildConfig.API_BASE_URL.trimEnd('/') + "/v1/command")
            .post(body)

        if (BuildConfig.API_TOKEN.isNotBlank()) {
            requestBuilder.header(
                "Authorization",
                "Bearer " + BuildConfig.API_TOKEN
            )
        }

        client.newCall(requestBuilder.build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                callback(Result.failure(e))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        callback(Result.failure(
                            IllegalStateException("AI server error: HTTP ${it.code}")
                        ))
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
