package com.amrish.jarvis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityStatusTest {
    private val pkg = "com.amrish.jarvis"
    private val cls = "com.amrish.jarvis.JarvisAccessibilityService"

    @Test fun settingListFullAndShortForms() {
        assertTrue(AccessibilityStatus.listContains("$pkg/$cls", pkg, cls))
        assertTrue(AccessibilityStatus.listContains("$pkg/.JarvisAccessibilityService", pkg, cls))
        // Samsung lists several services, sometimes with spaces or different case.
        assertTrue(AccessibilityStatus.listContains(
            "com.samsung.accessibility/.universalswitch.UniversalSwitchService: COM.AMRISH.JARVIS/.jarvisaccessibilityservice", pkg, cls))
        assertFalse(AccessibilityStatus.listContains("com.google.android.marvin.talkback/.TalkBackService", pkg, cls))
        assertFalse(AccessibilityStatus.listContains("", pkg, cls))
        assertFalse(AccessibilityStatus.listContains(null, pkg, cls))
        assertFalse(AccessibilityStatus.listContains("$pkg/", pkg, cls))
        assertFalse(AccessibilityStatus.listContains("com.amrish.jarvis.debug/.JarvisAccessibilityService", pkg, cls))
    }

    @Test fun enabledAndConnected() {
        assertEquals(ControlState.CONNECTED, AccessibilityStatus.decide(true, true, 0))
        // A live connection wins even if reading Settings failed.
        assertEquals(ControlState.CONNECTED, AccessibilityStatus.decide(false, true, 0))
    }

    @Test fun enabledButNotConnectedIsNeverOff() {
        assertEquals(ControlState.CONNECTING, AccessibilityStatus.decide(true, false, 0))
        assertEquals(ControlState.CONNECTING, AccessibilityStatus.decide(true, false, AccessibilityStatus.CONNECT_GRACE_MS - 1))
        assertEquals(ControlState.DISCONNECTED, AccessibilityStatus.decide(true, false, AccessibilityStatus.CONNECT_GRACE_MS))
        assertFalse(AccessibilityStatus.unavailableMessage(ControlState.CONNECTING).contains("off"))
        assertFalse(AccessibilityStatus.unavailableMessage(ControlState.DISCONNECTED).contains("is off"))
    }

    @Test fun disabled() {
        assertEquals(ControlState.DISABLED, AccessibilityStatus.decide(false, false, 0))
        assertEquals(ControlState.DISABLED, AccessibilityStatus.decide(false, false, 60_000))
        assertTrue(AccessibilityStatus.unavailableMessage(ControlState.DISABLED).contains("off"))
    }
}
