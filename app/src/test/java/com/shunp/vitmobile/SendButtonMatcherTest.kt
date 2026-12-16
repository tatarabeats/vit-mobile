package com.shunp.vitmobile

import com.shunp.vitmobile.SendButtonMatcher.Box
import com.shunp.vitmobile.SendButtonMatcher.SendCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendButtonMatcherTest {
    private val density = 3.0f
    private val screenH = 2340

    private fun cand(
        key: String,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
        send: Boolean = false,
        bad: Boolean = false,
        enabled: Boolean = true,
        visible: Boolean = true,
        editable: Boolean = false
    ) = SendCandidate(key, Box(l, t, r, b), send, bad, enabled, visible, editable)

    @Test
    fun tallInputDoesNotHitTopGoogleAccountButton() {
        // 21:43:48 実機再現: 長文入力欄 [63, 639 - 1017, 1119] のとき最上部 Google Account を誤タップしない
        val input = Box(63, 639, 1017, 1119)
        val account = cand("acc", 960, 135, 1044, 219, bad = SendButtonMatcher.isBadLabel("Google Account: ミツハシ"))
        val send = cand("send", 870, 1030, 978, 1110, send = true)
        val picked = SendButtonMatcher.pick(input, listOf(account, send), emptySet(), density, screenH, allowGuess = true)
        assertEquals("send", picked?.key)

        // もし send がまだ無い状態でも Google Account は絶対に選ばない
        val none = SendButtonMatcher.pick(input, listOf(account), emptySet(), density, screenH, allowGuess = true)
        assertNull(none)
    }

    @Test
    fun rejectsScrollToBottomAndFeedbackAboveInput() {
        // 21:35:53 & 21:43:12 実機再現
        val input = Box(108, 1807, 792, 1882)
        val scrollDown = cand("scroll", 909, 544, 1017, 655, bad = SendButtonMatcher.isBadLabel("一番下までスクロール"))
        val moreOptions = cand("opts", 582, 1690, 726, 1837, bad = SendButtonMatcher.isBadLabel("回答に関するその他のオプション: ジェダイ"))
        val aboveRight = cand("above", 870, 1500, 980, 1600)
        val realSend = cand("real", 870, 1800, 978, 1890)
        val picked = SendButtonMatcher.pick(
            input,
            listOf(scrollDown, moreOptions, aboveRight, realSend),
            beforeEnabledKeys = setOf("scroll", "opts", "above"),
            density = density,
            screenHeight = screenH,
            allowGuess = false
        )
        assertEquals("real", picked?.key)
    }

    @Test
    fun skipsZeroHeightButtonAndPicksRealButton() {
        // 21:46:40 実機再現: Rect(870, 1218 - 978, 1218) の高さ 0px 送信ボタンを除外
        val input = Box(90, 1630, 990, 1711)
        val zeroSend = cand("zero", 870, 1218, 978, 1218, send = true)
        val realSend = cand("real", 870, 1762, 978, 1873, send = true)
        val picked = SendButtonMatcher.pick(input, listOf(zeroSend, realSend), emptySet(), density, screenH, allowGuess = false)
        assertEquals("real", picked?.key)
    }

    @Test
    fun emptyInputBoundsDoesNotGuessRandomButtons() {
        val emptyInput = Box(63, 1302, 1017, 1302)
        val topAcc = cand("acc", 960, 135, 1044, 219)
        val midBtn = cand("mid", 900, 900, 1000, 1000)
        val picked = SendButtonMatcher.pick(emptyInput, listOf(topAcc, midBtn), emptySet(), density, screenH, allowGuess = true)
        assertNull(picked)
    }

    @Test
    fun compactAiModeRightIconPickedOnGuess() {
        val input = Box(108, 1810, 792, 1885)
        val mic = cand("mic", 800, 1805, 880, 1890, bad = SendButtonMatcher.isBadLabel("音声で検索"))
        val submitIcon = cand("submitIcon", 890, 1805, 978, 1890)
        val picked = SendButtonMatcher.pick(input, listOf(mic, submitIcon), emptySet(), density, screenH, allowGuess = true)
        assertEquals("submitIcon", picked?.key)
    }

    @Test
    fun badLabelsCoverObservedFalsePositives() {
        listOf(
            "一番下までスクロール",
            "回答に関するその他のオプション: テスト",
            "Google Account: ミツハシ",
            "検索をクリア",
            "音声で検索",
            "画像をアップロード",
            "新しいチャット"
        ).forEach {
            assertTrue("expected bad label: $it", SendButtonMatcher.isBadLabel(it))
        }
    }
}
