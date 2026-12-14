package com.amrish.jarvis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HybridRouterTest {

    @Test fun explicitSearchUsesBrowser() {
        assertEquals(
            "India technology news",
            HybridRouter.simpleSearchQuery("search for India technology news")
        )
    }

    @Test fun hindiQuestionUsesBrowser() {
        assertEquals(
            "India ka next cricket match kab hai",
            HybridRouter.simpleSearchQuery("India ka next cricket match kab hai?")
        )
    }

    @Test fun latestNewsUsesBrowser() {
        assertEquals(
            "latest technology news",
            HybridRouter.simpleSearchQuery("latest technology news")
        )
    }

    @Test fun complexComparisonUsesAi() {
        assertNull(
            HybridRouter.simpleSearchQuery("Compare Groq and Gemini in detail")
        )
    }

    @Test fun appCommandDoesNotBecomeSearch() {
        assertNull(HybridRouter.simpleSearchQuery("Open Instagram"))
    }

    @Test fun blankInputIsIgnored() {
        assertNull(HybridRouter.simpleSearchQuery("  "))
    }
}
