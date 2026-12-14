package com.amrish.jarvis.voice

import com.amrish.jarvis.autopilot.AgentRunner

/**
 * Who is using the microphone right now. The wake-word listener releases the mic
 * while any of these are active, so two recorders never fight over it.
 */
object VoiceState {
    @Volatile var conversationActive = false
    @Volatile var bubbleListening = false

    fun micBusy(): Boolean =
        conversationActive || bubbleListening || AgentRunner.running || AgentRunner.isSpeaking()
}
