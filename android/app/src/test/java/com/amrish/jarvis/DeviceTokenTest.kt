package com.amrish.jarvis

import com.amrish.jarvis.auth.DeviceToken
import com.amrish.jarvis.auth.PairingApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTokenTest {
    private val good = "dv1.eyJkIjoiYSJ9.c2lnX3ZhbHVl-_"
    private val now = 1_800_000_000L

    @Test fun acceptsWellFormedToken() = assertTrue(DeviceToken.looksValid(good))

    @Test fun rejectsMalformedTokens() {
        assertFalse(DeviceToken.looksValid(null))
        assertFalse(DeviceToken.looksValid(""))
        assertFalse(DeviceToken.looksValid("dv2.abc.def"))
        assertFalse(DeviceToken.looksValid("dv1.abc"))
        assertFalse(DeviceToken.looksValid("dv1.ab c.def"))
        assertFalse(DeviceToken.looksValid("dv1.abc.d=f"))
        assertFalse(DeviceToken.looksValid("dv1." + "a".repeat(3000) + ".x"))
    }

    @Test fun expiryUsesSafetyMargin() {
        assertTrue(DeviceToken.isUsable(good, now + 3600, now))
        assertFalse(DeviceToken.isUsable(good, now + 60, now))
        assertFalse(DeviceToken.isUsable(good, now - 1, now))
    }

    @Test fun pairedTokenWinsOverLegacy() =
        assertEquals(good, DeviceToken.chooseBearer(good, now + 86_400, "legacy", now))

    @Test fun expiredPairedFallsBackToLegacy() =
        assertEquals("legacy", DeviceToken.chooseBearer(good, now - 10, "legacy", now))

    @Test fun noCredentialsMeansNoHeader() = assertNull(DeviceToken.chooseBearer(null, 0, "", now))

    @Test fun daysLeftNeverNegative() {
        assertEquals(30L, DeviceToken.daysLeft(now + 30 * 86_400, now))
        assertEquals(0L, DeviceToken.daysLeft(now - 500, now))
    }

    @Test fun pairingErrorsAreHuman() {
        assertEquals("Wrong pairing code.", PairingApi.errorMessage(401))
        assertEquals("Pairing is not switched on at the server yet.", PairingApi.errorMessage(503))
    }
}
