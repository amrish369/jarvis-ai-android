package com.amrish.jarvis.agent

import org.json.JSONArray
import org.json.JSONObject

data class PlannedStep(
    val action: String,
    val params: JSONObject,
    val requiresConfirmation: Boolean
)

data class TaskPlan(
    val speechReply: String,
    val steps: List<PlannedStep>
) {
    companion object {
        private val allowed = setOf(
            "launch_app", "open_dialer", "click_text", "type_text",
            "tap_xy", "global_action", "open_url", "none"
        )

        fun parse(json: JSONObject): TaskPlan {
            require(json.length() == 2 && json.has("speech_reply") && json.has("plan")) {
                "Invalid task plan envelope"
            }
            val reply = json.optString("speech_reply").take(500)
            val array: JSONArray = json.optJSONArray("plan") ?: error("plan must be an array")
            require(array.length() in 1..8) { "Task plan must have 1 to 8 steps" }
            val steps = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                require(item.length() == 3) { "Unexpected step fields" }
                val action = item.getString("action")
                require(action in allowed) { "Unsupported action" }
                val params = item.getJSONObject("params")
                val confirm = item.getBoolean("requires_confirmation")
                require(action !in setOf("click_text", "type_text", "tap_xy") || confirm) {
                    "This action requires confirmation"
                }
                PlannedStep(action, params, confirm)
            }
            return TaskPlan(reply, steps)
        }
    }
}
