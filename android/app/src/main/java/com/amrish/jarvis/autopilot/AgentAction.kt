package com.amrish.jarvis.autopilot

import org.json.JSONObject

/** One next step decided by the AI agent (/v1/agent/step). */
data class AgentAction(
    val speechReply: String,
    val action: String,
    val params: JSONObject,
    val done: Boolean,
    val requiresConfirmation: Boolean
) {
    companion object {
        val allowedActions = setOf(
            "launch_app", "open_url", "web_search", "youtube", "maps", "research_web",
            "set_alarm", "set_timer", "open_dialer", "call", "compose_sms", "whatsapp",
            "click", "click_text", "long_press", "type_text", "scroll", "global_action",
            "wait", "torch", "volume", "open_settings", "media", "none"
        )

        /** Kept for callers; the rule itself lives in [ConfirmationPolicy]. */
        fun isRiskyLabel(label: String): Boolean = ConfirmationPolicy.isRiskyLabel(label)

        fun parse(json: JSONObject): AgentAction {
            val action = json.optString("action", "none")
            require(action in allowedActions) { "Unsupported action: $action" }
            return AgentAction(
                speechReply = json.optString("speech_reply").take(400),
                action = action,
                params = json.optJSONObject("params") ?: JSONObject(),
                done = json.optBoolean("done", action == "none") || action == "none",
                requiresConfirmation = json.optBoolean("requires_confirmation", false)
            )
        }
    }
}
