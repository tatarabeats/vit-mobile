package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Test

class GeminiHostTest {
    @Test fun geminiScreenInGoogleAppCountsAsGemini() {
        assertEquals(GeminiHost.GEMINI, GeminiHost.mapPackage(GeminiHost.GOOGLE_APP,
            sequenceOf("com.google.android.googlequicksearchbox:id/assistant_robin_input_collapsed_text_half_sheet")))
    }

    @Test fun plainGoogleSearchStaysGoogleApp() {
        assertEquals(GeminiHost.GOOGLE_APP, GeminiHost.mapPackage(GeminiHost.GOOGLE_APP,
            sequenceOf("com.google.android.googlequicksearchbox:id/search_box")))
    }

    @Test fun otherAppsUnchanged() {
        assertEquals("com.anthropic.claude", GeminiHost.mapPackage("com.anthropic.claude", sequenceOf("x:id/assistant_robin")))
    }
}
