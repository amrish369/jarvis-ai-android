package com.amrish.jarvis.auth

import com.amrish.jarvis.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Exchanges the owner's one-time pairing code for a 30-day device token. */
class PairingApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS)
        .build()

    fun pair(code: String, deviceName: String, callback: (Result<Long>) -> Unit) {
        val clean = code.trim()
        if (clean.length < 8 || clean.length > 200) {
            callback(Result.failure(IllegalArgumentException("Pairing code must be at least 8 characters.")))
            return
        }
        val name = deviceName.trim().ifBlank { "android" }.take(80)
        val body = JSONObject().put("code", clean).put("device_name", name).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url(BuildConfig.API_BASE_URL.trimEnd('/') + "/v1/auth/pair").post(body).build()
        client.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) =
                callback(Result.failure(IllegalStateException("Network error. Check internet and try again.")))
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    val raw = it.body?.string().orEmpty()
                    if (!it.isSuccessful) {
                        callback(Result.failure(IllegalStateException(errorMessage(it.code)))); return
                    }
                    runCatching {
                        val json = JSONObject(raw)
                        val token = json.getString("token")
                        val exp = json.getLong("expires_at")
                        AuthStore.save(token, exp, name)
                        exp
                    }.onSuccess { exp -> callback(Result.success(exp)) }
                        .onFailure { callback(Result.failure(IllegalStateException("Server reply was not understood."))) }
                }
            }
        })
    }

    companion object {
        fun errorMessage(code: Int): String = when (code) {
            401 -> "Wrong pairing code."
            422 -> "Pairing code format is invalid."
            429 -> "Too many attempts. Try again in an hour."
            503 -> "Pairing is not switched on at the server yet."
            404 -> "This server does not support pairing yet."
            else -> "Pairing failed (HTTP $code)."
        }
    }
}
