package com.amrish.jarvis

import com.amrish.jarvis.autopilot.AgentHttpException
import com.amrish.jarvis.autopilot.ConfirmationPolicy
import com.amrish.jarvis.autopilot.ResumeRule
import com.amrish.jarvis.autopilot.RetryPolicy
import com.amrish.jarvis.autopilot.ScreenPrivacy
import com.amrish.jarvis.autopilot.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ScreenPrivacyTest {
    private val H = ScreenPrivacy.HIDDEN

    @Test fun hidesOtpOnOtpLines() {
        assertEquals("[3] text \"Your OTP is $H\"", ScreenPrivacy.redact("[3] text \"Your OTP is 482913\""))
        assertEquals("ओटीपी $H", ScreenPrivacy.redact("ओटीपी 1234"))
    }

    @Test fun keepsFaresAndTimes() {
        val s = "[1] text \"Bike ₹1234\"\n[2] text \"Arrives 10:45\""
        assertEquals(s, ScreenPrivacy.redact(s))
    }

    @Test fun masksPhoneNumbers() {
        assertEquals("Call [phone …10]", ScreenPrivacy.redact("Call 9876543210"))
        assertEquals("Captain [phone …10]", ScreenPrivacy.redact("Captain +91 98765 43210"))
    }

    @Test fun hidesAadhaarCardsAndEmail() {
        assertEquals("Aadhaar $H", ScreenPrivacy.redact("Aadhaar 1234 5678 9012"))
        assertEquals("Card $H", ScreenPrivacy.redact("Card 4111 1111 1111 1111"))
        assertEquals("Mail [email hidden]", ScreenPrivacy.redact("Mail amrish.test@example.com"))
    }

    @Test fun hidesSessionSecrets() {
        assertEquals("Name: $H", ScreenPrivacy.redact("Name: Amrish Yadav", listOf("Amrish Yadav", "ab")))
    }
}

class ConfirmationPolicyTest {
    @Test fun bookingAndPaymentButtonsNeedOk() {
        listOf("Book Bike", "Confirm Booking", "Pay ₹56", "Submit", "बुक करें", "भुगतान करें",
            "जमा करें", "Cancel Ride", "Place order", "Proceed to pay").forEach {
            assertTrue(it, ConfirmationPolicy.isRiskyLabel(it))
        }
    }

    @Test fun ordinaryButtonsDoNot() {
        listOf("Search", "Display", "Where to?", "Back", "Settings", "").forEach {
            assertFalse(it, ConfirmationPolicy.isRiskyLabel(it))
        }
    }

    @Test fun modelCannotSkipLocalRules() {
        assertTrue(ConfirmationPolicy.needsConfirmation("click", modelAsked = false, targetLabel = "Book Auto"))
        assertTrue(ConfirmationPolicy.needsConfirmation("call", modelAsked = false, targetLabel = ""))
        assertTrue(ConfirmationPolicy.needsConfirmation("scroll", modelAsked = true, targetLabel = ""))
        assertFalse(ConfirmationPolicy.needsConfirmation("scroll", modelAsked = false, targetLabel = "Book"))
    }
}

class RetryAndResumeTest {
    @Test fun onlyTemporaryErrorsRetry() {
        assertTrue(RetryPolicy.shouldRetry(IOException("timeout"), 1))
        assertTrue(RetryPolicy.shouldRetry(AgentHttpException(429, "busy"), 2))
        assertTrue(RetryPolicy.shouldRetry(AgentHttpException(503, "down"), 1))
        assertFalse(RetryPolicy.shouldRetry(AgentHttpException(401, "auth"), 1))
        assertFalse(RetryPolicy.shouldRetry(AgentHttpException(422, "bad"), 1))
        assertFalse(RetryPolicy.shouldRetry(IllegalArgumentException("parse"), 1))
        assertFalse(RetryPolicy.shouldRetry(IOException("timeout"), RetryPolicy.MAX_ATTEMPTS))
    }

    @Test fun backoffGrows() {
        assertTrue(RetryPolicy.delayMs(1) < RetryPolicy.delayMs(2))
        assertTrue(RetryPolicy.delayMs(2) < RetryPolicy.delayMs(3))
    }

    @Test fun resumeOnlyRecentUnfinished() {
        val now = 10_000_000L
        assertTrue(ResumeRule.canOfferResume(TaskStatus.INTERRUPTED, now - 60_000, now, 3, 20))
        assertFalse(ResumeRule.canOfferResume(TaskStatus.DONE, now - 60_000, now, 3, 20))
        assertFalse(ResumeRule.canOfferResume(TaskStatus.CANCELLED, now - 60_000, now, 3, 20))
        assertFalse(ResumeRule.canOfferResume(TaskStatus.INTERRUPTED, now - ResumeRule.MAX_AGE_MS - 1, now, 3, 20))
        assertFalse(ResumeRule.canOfferResume(TaskStatus.RUNNING, now - 1000, now, 20, 20))
    }
}
