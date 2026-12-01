package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptEchoTest {
    private val dict = listOf("grok", "グロック", "キオクシア", "ミルトコ")
    private val prompt = WhisperPrompt.build("コンテキストがやばいってさ、どうにかして。", dict)

    @Test fun listOnlySegmentIsEcho() {
        assertTrue(PromptEcho.isEcho("グロック、キオクシア、ミルトコ", dict, prompt))
        assertTrue(PromptEcho.isEcho(" grok、グロック、キオクシア、ミルトコ", dict, prompt))
    }

    @Test fun singleWordIsKept() {
        assertFalse(PromptEcho.isEcho("ミルトコ。", dict, prompt))
    }

    @Test fun promptCopyIsEcho() {
        assertTrue(PromptEcho.isEcho("どうにかして。", dict, prompt))
    }

    @Test fun normalSentenceKept() {
        assertFalse(PromptEcho.isEcho("ミルトコの検索を直して。", dict, prompt))
    }

    @Test fun stripsTrailingList() {
        assertEquals("…イメージしてるね。",
            PromptEcho.stripTrailing("…イメージしてるね。grok、グロック、キオクシア、ミルトコ", dict))
        assertEquals("コンテキストがやばいってさ、どうにかして。",
            PromptEcho.stripTrailing("コンテキストがやばいってさ、どうにかして。 grok、グロック、キオクシア、ミルトコ", dict))
    }

    @Test fun keepsSingleTrailingWord() {
        val t = "それはミルトコ"
        assertEquals(t, PromptEcho.stripTrailing(t, dict))
        val t2 = "検索サイトはミルトコ、キオクシアは会社"
        assertEquals(t2, PromptEcho.stripTrailing(t2, dict))
    }

    @Test fun stripsListInMiddleGluedToNextText() {
        assertEquals("あんまりロソン行かないから大丈夫だわ、それは。みんなが君をどうやって便利に使ってるか",
            PromptEcho.stripList("あんまりロソン行かないから大丈夫だわ、それは。grok、グロック、キオクシア、ミルトコみんなが君をどうやって便利に使ってるか", dict))
        assertEquals("じゃあ本体で設定したから君のアラームは必要ないよ。明日どんな感じで行動するか",
            PromptEcho.stripList("じゃあ本体で設定したから君のアラームは必要ないよ。 grok、グロック、キオクシア、ミルトコ明日どんな感じで行動するか", dict))
        assertEquals("", PromptEcho.stripList("グロック、キオクシア、ミルトコ", dict))
    }

    @Test fun keepsRealUseOfWords() {
        val t = "ミルトコ、キオクシアは会社"
        assertEquals(t, PromptEcho.stripList(t, dict))
        val t2 = "grokで調べて"
        assertEquals(t2, PromptEcho.stripList(t2, dict))
        val t3 = "グロックとキオクシアの話"
        assertEquals(t3, PromptEcho.stripList(t3, dict))
    }
}
