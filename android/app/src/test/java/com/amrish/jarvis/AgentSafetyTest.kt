package com.amrish.jarvis

import com.amrish.jarvis.autopilot.LoopGuard
import com.amrish.jarvis.autopilot.LoopGuard.Step
import com.amrish.jarvis.autopilot.QuickCommand
import com.amrish.jarvis.learning.Experience
import com.amrish.jarvis.learning.ExperienceMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentSafetyTest {
    @Test fun openAppCommands() {
        assertEquals("YouTube", QuickCommand.openAppName("open YouTube"))
        assertEquals("youtube", QuickCommand.openAppName("youtube kholo"))
        assertEquals("YouTube", QuickCommand.openAppName("Jarvis, YouTube open karo."))
        assertEquals("instagram", QuickCommand.openAppName("instagram app kholo"))
        assertEquals("यूट्यूब", QuickCommand.openAppName("यूट्यूब खोलो"))
        assertNull(QuickCommand.openAppName("open youtube and play lofi"))
        assertNull(QuickCommand.openAppName("whatsapp par rahul ko message bhejo"))
        assertNull(QuickCommand.openAppName("what is the weather"))
    }

    @Test fun stopEchoAndFeedback() {
        assertTrue(QuickCommand.isStop("Ruk jao"))
        assertFalse(QuickCommand.isStop("stop the music on youtube"))
        assertTrue(QuickCommand.isEcho("opening youtube", "Opening YouTube.", 2_000))
        assertTrue(QuickCommand.isEcho("YouTube khol raha hoon", "Theek hai, YouTube khol raha hoon", 3_000))
        assertFalse(QuickCommand.isEcho("open youtube", "Opening YouTube.", 60_000))
        assertFalse(QuickCommand.isEcho("call papa", "Opening YouTube.", 2_000))
        assertTrue(QuickCommand.isWrongFeedback("galat kiya"))
        assertFalse(QuickCommand.isWrongFeedback("open galaxy store"))
    }

    @Test fun loopGuard() {
        val yt = Step("launch_app", "{\"app_name\":\"YouTube\"}", true)
        assertEquals(LoopGuard.Verdict.CONTINUE, LoopGuard.check(listOf(yt)))
        assertEquals(LoopGuard.Verdict.DONE_REPEATED, LoopGuard.check(listOf(yt, yt)))
        val click = Step("click", "{\"index\":3}", true)
        assertEquals(LoopGuard.Verdict.CONTINUE, LoopGuard.check(listOf(click, click)))
        assertEquals(LoopGuard.Verdict.STUCK, LoopGuard.check(listOf(click, click, click)))
        val fail = Step("click_text", "{}", false)
        assertEquals(LoopGuard.Verdict.STUCK, LoopGuard.check(listOf(fail, fail.copy(params = "1"), fail.copy(params = "2"), fail.copy(params = "3"))))
        assertTrue(LoopGuard.repeatsSuccess(listOf(yt), "launch_app", yt.params))
        assertTrue(LoopGuard.isAccessibilityTrap("TalkBack"))
        assertTrue(LoopGuard.isAccessibilityTrap("Use Select to Speak"))
        assertFalse(LoopGuard.isAccessibilityTrap("Wi-Fi"))
        // The YouTube search itself is one-shot, but repeating it must never count as "played".
        val search = Step("youtube", "{\"query\":\"kesariya\"}", true)
        assertTrue(LoopGuard.repeatsSuccess(listOf(search), "youtube", search.params))
    }

    @Test fun experienceHints() {
        val past = listOf(
            Experience("whatsapp par rahul ko hi bhejo", "whatsapp{contact_name:Rahul} → click Send", true, "", 1),
            Experience("set alarm 6 baje", "set_alarm{hour:6}", true, "", 2),
            Experience("whatsapp par rahul ko call karo", "click_text Call", false, "button not found", 3)
        )
        val h = ExperienceMatch.hints("whatsapp par rahul ko hello bhejo", past)
        assertTrue(h.contains("WORKED"))
        assertFalse(h.contains("alarm"))
        assertEquals("", ExperienceMatch.hints("weather today", past))
    }
}
