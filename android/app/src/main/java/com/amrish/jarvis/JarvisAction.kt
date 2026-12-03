package com.amrish.jarvis

import org.json.JSONObject

data class JarvisAction(
    val speechReply: String,
    val action: String,
    val params: JSONObject,
    val done: Boolean = true,
    val sessionId: String? = null,
    val status: String? = null
) {
    companion object {
        private val allowedActions = setOf(
            "launch_app", "open_dialer", "click_text", "type_text", "tap_xy", "global_action", "none"
        )
        fun parse(json: JSONObject): JarvisAction {
            val speech = json.optString("speech_reply").take(500)
            val action = json.optString("action", "none")
            require(action in allowedActions) { "Unsupported action" }
            val params = json.optJSONObject("params") ?: JSONObject()
            return JarvisAction(
                speechReply = speech.ifBlank { "I couldn't understand that command." },
                action = action,
                params = params,
                done = json.optBoolean("done", true),
                sessionId = json.optString("session_id").takeIf { it.isNotBlank() },
                status = json.optString("status").takeIf { it.isNotBlank() }
            )
        }
    }
}