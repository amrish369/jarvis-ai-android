package com.amrish.jarvis

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Checks GitHub Releases. Installation is always confirmed by the user in a browser. */
class ReleaseUpdateChecker {
    data class Release(val version: String, val pageUrl: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    fun check(callback: (Result<Release?>) -> Unit) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/amrish369/jarvis-ai-android/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        client.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                callback(Result.failure(e))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                response.use {
                    if (!it.isSuccessful) {
                        callback(Result.failure(IOException("GitHub returned HTTP ${it.code}")))
                        return
                    }
                    try {
                        val json = JSONObject(it.body?.string().orEmpty())
                        val tag = json.optString("tag_name").removePrefix("v")
                        val page = json.optString("html_url")
                        require(tag.isNotBlank() && page.startsWith("https://github.com/"))
                        callback(Result.success(
                            if (isNewer(tag, BuildConfig.VERSION_NAME)) Release(tag, page) else null
                        ))
                    } catch (e: Exception) {
                        callback(Result.failure(e))
                    }
                }
            }
        })
    }

    private fun isNewer(latest: String, current: String): Boolean {
        fun parts(value: String): List<Int>? {
            val numbers = Regex("\\d+").findAll(value).mapNotNull { it.value.toIntOrNull() }.take(4).toList()
            return numbers.takeIf { it.isNotEmpty() }
        }
        val remote = parts(latest) ?: return false
        val installed = parts(current) ?: return false
        for (index in 0 until maxOf(remote.size, installed.size)) {
            val comparison = (remote.getOrElse(index) { 0 }).compareTo(installed.getOrElse(index) { 0 })
            if (comparison != 0) return comparison > 0
        }
        return false
    }
}
