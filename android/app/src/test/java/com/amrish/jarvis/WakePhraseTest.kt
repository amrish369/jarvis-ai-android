package com.amrish.jarvis

import com.amrish.jarvis.voice.WakePhrase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakePhraseTest {
    @Test fun matchesEnglishAndHindi() {
        assertTrue(WakePhrase.matches("hey jarvis"))
        assertTrue(WakePhrase.matches("JARVIS"))
        assertTrue(WakePhrase.matches("हे जार्विस"))
    }

    @Test fun ignoresOtherSpeech() {
        assertFalse(WakePhrase.matches("[unk]"))
        assertFalse(WakePhrase.matches("hello"))
        assertFalse(WakePhrase.matches(""))
    }
}
