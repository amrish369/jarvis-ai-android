package com.amrish.jarvis

import org.json.JSONObject

/** A single, allow-listed user-requested action returned by the command gateway. */
data class JarvisAction(
    val speechReply: String,
    val action: String,
    val params: JSONObject
) {
    companion object {
        private val allowedActions = setOf(
            "launch_app", "open_dialer", "click_text", "type_text", "tap_xy",
            "global_action", "open_url", "web_search", "browser_back",
            "browser_forward", "browser_refresh", "none"
        )

        fun parse(json: JSONObject): JarvisAction {
            val speech = json.optString("speech_reply").take(500)
            val action = json.optString("action", "none")
            require(action in allowedActions) { "Unsupported action" }
            val params = json.optJSONObject("params") ?: JSONObject()
            return JarvisAction(
                speechReply = speech.ifBlank { "I couldn't understand that command." },
                action = action,
                params = params
            )
        }
    }
}
