package com.amrish.jarvis

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class JarvisApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(75, TimeUnit.SECONDS)
        .callTimeout(85, TimeUnit.SECONDS)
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

        com.amrish.jarvis.auth.AuthStore.bearer()?.let {
            requestBuilder.header("Authorization", "Bearer $it")
        }

        client.newCall(requestBuilder.build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                callback(Result.failure(e))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (it.code == 401) com.amrish.jarvis.auth.AuthStore.onUnauthorized()
                        callback(Result.failure(
                            IllegalStateException(
                                researchErrorMessage(it.code, it.body?.string())
                            )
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


    private fun researchErrorMessage(code: Int, raw: String?): String {
        val detail = try {
            JSONObject(raw.orEmpty()).optString("detail")
        } catch (_: Exception) {
            ""
        }

        return when (code) {
            401 -> "Not authorised. Open Settings → Pair this device."
            429 -> "Research service is busy. Please try again shortly."
            502, 503, 504 -> if (detail.isNotBlank()) detail
                else "Research providers are temporarily unavailable. Please retry."
            else -> if (detail.isNotBlank()) detail
                else "Research server error: HTTP $code"
        }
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

        com.amrish.jarvis.auth.AuthStore.bearer()?.let {
            requestBuilder.header("Authorization", "Bearer $it")
        }

        client.newCall(requestBuilder.build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                callback(Result.failure(e))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        if (it.code == 401) com.amrish.jarvis.auth.AuthStore.onUnauthorized()
                        callback(Result.failure(
                            IllegalStateException(
                                if (it.code == 401) "Not authorised. Open Settings → Pair this device."
                                else "AI server error: HTTP ${it.code}"
                            )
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
