package com.amrish.jarvis.autopilot

import org.json.JSONObject

/** One next step decided by the AI agent (/v1/agent/step). */
data class AgentAction(
    val speechReply: String,
    val action: String,
    val params: JSONObject,
    val done: Boolean,
    val requiresConfirmation: Boolean,
    /** The agent's own plan/progress notes, given back to it next step (Worker v6+). */
    val notepad: String = "",
    /** One-line reasoning, shown in the log only. */
    val thought: String = ""
) {
    companion object {
        val allowedActions = setOf(
            "launch_app", "open_url", "web_search", "youtube", "maps", "research_web",
            "set_alarm", "set_timer", "open_dialer", "call", "compose_sms", "whatsapp",
            "click", "click_text", "long_press", "tap_point", "type_text", "scroll", "global_action",
            "wait", "torch", "volume", "open_settings", "media", "none"
        )

        private val riskyWords = listOf(
            "send", "bhej", "pay", "buy", "order", "purchase", "checkout", "delete", "remove",
            "uninstall", "install", "post", "publish", "submit", "confirm", "transfer", "book",
            "subscribe", "share", "reply", "call", "logout", "log out", "sign out", "reset", "erase"
        )

        fun isRiskyLabel(label: String): Boolean {
            val l = label.lowercase()
            return riskyWords.any { l.contains(it) }
        }

        fun parse(json: JSONObject): AgentAction {
            val action = json.optString("action", "none")
            require(action in allowedActions) { "Unsupported action: $action" }
            return AgentAction(
                speechReply = json.optString("speech_reply").take(400),
                action = action,
                params = json.optJSONObject("params") ?: JSONObject(),
                done = json.optBoolean("done", action == "none") || action == "none",
                requiresConfirmation = json.optBoolean("requires_confirmation", false),
                notepad = json.optString("notepad").take(800),
                thought = json.optString("thought").take(300)
            )
        }
    }
}
