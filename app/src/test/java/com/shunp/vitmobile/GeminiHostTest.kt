package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Test

/** 部品の名前は 2026-12-02 に実機の画面（uiautomator）で見た物 */
class GeminiHostTest {
    private val g = GeminiHost.GOOGLE_APP

    @Test fun geminiScreenInGoogleAppCountsAsGemini() {
        assertEquals(GeminiHost.GEMINI, GeminiHost.mapPackage(g,
            sequenceOf("com.google.android.googlequicksearchbox:id/assistant_robin_input_collapsed_text_half_sheet")))
    }

    @Test fun aiModeInputCountsAsGemini() {
        assertEquals(GeminiHost.GEMINI, GeminiHost.mapPackage(g,
            sequenceOf("com.google.android.googlequicksearchbox:id/searchbox_aim_autocomplete_text_input")))
    }

    @Test fun googleHomeWithAiModeChipStaysGoogleApp() {
        // ふつうの検索の画面にも AI モードの入口（aim の名前）はあるが、送らない
        assertEquals(g, GeminiHost.mapPackage(g,
            sequenceOf("com.google.android.googlequicksearchbox:id/googleapp_facade_search_box"),
            sequenceOf("com.google.android.googlequicksearchbox:id/googleapp_sbn_aim_chip", "aimThreadsIconButton")))
    }

    @Test fun grokTabInXCountsAsGrok() {
        assertEquals(GeminiHost.GROK, GeminiHost.mapPackage(GeminiHost.X_APP,
            sequenceOf("com.twitter.android:id/chat_text_input", "GrokNativeChat")))
    }

    @Test fun xComposerStaysX() {
        assertEquals(GeminiHost.X_APP, GeminiHost.mapPackage(GeminiHost.X_APP,
            sequenceOf("com.twitter.android:id/tweet_text"), sequenceOf("scaffold_home_tabbed")))
    }

    @Test fun otherAppsUnchanged() {
        assertEquals("com.anthropic.claude", GeminiHost.mapPackage("com.anthropic.claude", sequenceOf("assistant_robin")))
    }
}
