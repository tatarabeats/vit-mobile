package com.shunp.vitmobile

import com.shunp.vitmobile.SendButtonMatcher.Box
import com.shunp.vitmobile.SendButtonMatcher.SendCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            "新しいチャット",
            "Agent permissions preset selector, current: Turbo",
            "保存した住所を表示します",
            "Select model, current: Gemini"
        ).forEach {
            assertTrue("expected bad label: $it", SendButtonMatcher.isBadLabel(it))
        }
    }

    @Test
    fun antigravityRejectsSelectorSavedAddressAndWideLeftPill() {
        // 08:48:43 & 12-19 22:00:55 & 08:51:21 実機再現
        val input = Box(63, 1947, 1017, 2067)
        val preset = cand("preset", 711, 2073, 819, 2181, bad = SendButtonMatcher.isBadLabel("Agent permissions preset selector, current: Turbo"))
        val savedAddr = cand("addr", 936, 2082, 1080, 2226, bad = SendButtonMatcher.isBadLabel("保存した住所を表示します"))
        val wideLeftPill = cand("pill", 72, 1960, 624, 2035)
        val realSend = cand("send", 927, 2085, 1011, 2169, send = true)

        assertEquals(
            "send",
            SendButtonMatcher.pick(input, listOf(preset, savedAddr, wideLeftPill, realSend), setOf("old"), density, screenH, allowGuess = true)?.key
        )
        // 送信ボタン不在・推測有効でもセレクタや保存住所、左側広幅要素は押さない
        assertNull(
            SendButtonMatcher.pick(input, listOf(preset, savedAddr, wideLeftPill), setOf("old"), density, screenH, allowGuess = true)
        )
    }

    @Test
    fun unlabelledMiddleToolbarButtonIsNotPickedByGuessWhenRightEdgeMissing() {
        val input = Box(63, 1947, 1017, 2067)
        val middleToggle = cand("midToggle", 711, 2073, 819, 2181)
        assertNull(
            SendButtonMatcher.pick(input, listOf(middleToggle), emptySet(), density, screenH, allowGuess = true)
        )
        val rightEdgeSend = cand("rightSend", 927, 2085, 1011, 2169)
        assertEquals(
            "rightSend",
            SendButtonMatcher.pick(input, listOf(middleToggle, rightEdgeSend), emptySet(), density, screenH, allowGuess = true)?.key
        )
    }

    @Test
    fun badLabelsCoverCancelAndStopVariants() {
        listOf(
            "Cancel",
            "Cancel generation",
            "キャンセル",
            "中断",
            "中止",
            "abort",
            "interrupt",
            "生成を停止",
            "Stop generating",
            "停止する"
        ).forEach {
            assertTrue("expected bad label: $it", SendButtonMatcher.isBadLabel(it))
            assertTrue("expected stop/cancel label: $it", SendButtonMatcher.isStopOrCancelLabel(it))
            assertFalse("must not be send label: $it", SendButtonMatcher.isSendLabel(it))
        }
    }

    @Test
    fun browserNeverRetapsSameCoordinatesToPreventCancelMisclick() {
        // 18:47:05 実機再現: Rect(927, 1137 - 1011, 1221) を 95ms 後や 1500ms 後に同座標タップすると Cancel を誤爆する
        val sameRect = Box(927, 1137, 1011, 1221)
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = true,
                prevButtonBounds = sameRect,
                currentButtonBounds = sameRect,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 95L,
                retapCount = 0,
                density = density
            )
        )
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = true,
                prevButtonBounds = sameRect,
                currentButtonBounds = Box(929, 1140, 1013, 1224),
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 1500L,
                retapCount = 0,
                density = density
            )
        )
    }

    @Test
    fun browserAllowsSingleRetapOnlyWhenButtonMovedAfterKeyboardAppeared() {
        // 17:59:25 実機再現: 初回タップ時 y=2130..2214 からキーボード退避後 y=1137..1221 へ大きく移動した場合のみ 1 回許容
        val beforeImeHide = Box(927, 2130, 1011, 2214)
        val afterImeHide = Box(927, 1137, 1011, 1221)
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = true,
                prevButtonBounds = beforeImeHide,
                currentButtonBounds = afterImeHide,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 100L,
                retapCount = 0,
                density = density
            )
        )
        assertTrue(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = true,
                prevButtonBounds = beforeImeHide,
                currentButtonBounds = afterImeHide,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 450L,
                retapCount = 0,
                density = density
            )
        )
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = true,
                prevButtonBounds = beforeImeHide,
                currentButtonBounds = afterImeHide,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 900L,
                retapCount = 1,
                density = density
            )
        )
    }

    @Test
    fun neverRetapsWhenStopOrCancelButtonIsNearby() {
        val before = Box(927, 2130, 1011, 2214)
        val after = Box(927, 1137, 1011, 1221)
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = true,
                prevButtonBounds = before,
                currentButtonBounds = after,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = true,
                elapsedSinceTapMs = 700L,
                retapCount = 0,
                density = density
            )
        )
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = false,
                prevButtonBounds = before,
                currentButtonBounds = before,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = true,
                elapsedSinceTapMs = 700L,
                retapCount = 0,
                density = density
            )
        )
    }

    @Test
    fun nativeAppRespectsCooldownBeforeRetap() {
        val sameRect = Box(870, 1800, 978, 1890)
        assertFalse(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = false,
                prevButtonBounds = sameRect,
                currentButtonBounds = sameRect,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 150L,
                retapCount = 0,
                density = density
            )
        )
        assertTrue(
            SendButtonMatcher.shouldAllowRetap(
                isBrowser = false,
                prevButtonBounds = sameRect,
                currentButtonBounds = sameRect,
                currentButtonHasSendLabel = true,
                currentButtonHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                elapsedSinceTapMs = 350L,
                retapCount = 0,
                density = density
            )
        )
    }

    @Test
    fun sakanaLikeRejectsExpandInputAndPicksLowerUnlabelledSend() {
        // Sakana AI 実測再現 (14:04:37): 長文入力直後に右上に「入力欄を広げる」が出現しても誤爆せず、下の無ラベル送信ボタンを押す
        val input = Box(63, 1600, 1017, 2040)
        val beforeLeftBtn = SendButtonMatcher.BeforeSpot(
            key = "null|null|android.view.ViewGroup",
            bounds = Box(90, 2060, 198, 2168),
            enabled = true,
            hasLabel = false
        )
        val expandBtn = cand(
            "null|入力欄を広げる|android.view.ViewGroup",
            885, 1639, 993, 1747,
            bad = SendButtonMatcher.isBadLabel("入力欄を広げる")
        ).copy(hasLabel = true)
        val leftExisting = cand("null|null|android.view.ViewGroup", 90, 2060, 198, 2168)
        val rightSend = cand("null|null|android.view.ViewGroup", 890, 2060, 998, 2168)

        // attempt=0（allowAppearedUnlabelled=false）では無ラベル送信ボタンを即撃ちせず、当然「入力欄を広げる」も選ばない
        val early = SendButtonMatcher.pickWithReason(
            inputBounds = input,
            candidates = listOf(expandBtn, leftExisting, rightSend),
            beforeEnabledKeys = setOf(beforeLeftBtn.key),
            density = density,
            screenHeight = screenH,
            allowGuess = false,
            beforeSpots = listOf(beforeLeftBtn),
            allowAppearedUnlabelled = false
        )
        assertNull(early)

        // attempt>=1 では左側既存無ラベルボタンと座標区別し、右下の無ラベル送信ボタンだけを APPEARED で拾う
        val picked = SendButtonMatcher.pickWithReason(
            inputBounds = input,
            candidates = listOf(expandBtn, leftExisting, rightSend),
            beforeEnabledKeys = setOf(beforeLeftBtn.key),
            density = density,
            screenHeight = screenH,
            allowGuess = false,
            beforeSpots = listOf(beforeLeftBtn),
            allowAppearedUnlabelled = true
        )
        assertEquals(rightSend.bounds, picked?.candidate?.bounds)
        assertEquals(SendButtonMatcher.PickReason.APPEARED, picked?.reason)
    }

    @Test
    fun unlabelledUpperRightExpandIconBlockedByGeometryGuard() {
        // 未知アプリでラベル無しの「広げる」アイコンが長文欄の右上に出ても、上半分ガードで除外し下側送信を選ぶ
        val input = Box(63, 1600, 1017, 2040)
        val upperRightExpand = cand("exp", 885, 1639, 993, 1747)
        val lowerRightSend = cand("snd", 890, 2060, 998, 2168)

        val picked = SendButtonMatcher.pickWithReason(
            inputBounds = input,
            candidates = listOf(upperRightExpand, lowerRightSend),
            beforeEnabledKeys = emptySet(),
            density = density,
            screenHeight = screenH,
            allowGuess = true,
            beforeSpots = emptyList(),
            allowAppearedUnlabelled = true
        )
        assertEquals("snd", picked?.candidate?.key)

        // 下側送信がまだ無くても、上半分にある無ラベル右上アイコンは絶対に押さない
        val none = SendButtonMatcher.pickWithReason(
            inputBounds = input,
            candidates = listOf(upperRightExpand),
            beforeEnabledKeys = emptySet(),
            density = density,
            screenHeight = screenH,
            allowGuess = true,
            beforeSpots = listOf(
                SendButtonMatcher.BeforeSpot("old", Box(90, 2060, 198, 2168), true, false)
            ),
            allowAppearedUnlabelled = true
        )
        assertNull(none)
    }

    @Test
    fun extendedBadWordsAndValidSendLabelsDoNotCollide() {
        listOf(
            "入力欄を広げる", "入力欄を戻す", "拡大", "縮小", "全画面", "折りたたむ",
            "expand input", "collapse", "fullscreen", "emoji", "絵文字", "スタンプ",
            "add context", "追加", "モデル", "ツール", "録音", "設定", "戻る", "Web検索",
            "deep research", "思考", "キャンバス", "追加の質問"
        ).forEach {
            assertTrue("expected bad label: $it", SendButtonMatcher.isBadLabel(it))
            assertFalse("must not be send label: $it", SendButtonMatcher.isSendLabel(it))
        }
        listOf(
            "送信", "送る", "メッセージを送る", "投稿", "返信",
            "Send", "Send message", "Submit", "Reply", "Post",
            "arrow_up", "paper plane"
        ).forEach {
            assertTrue("expected send label: $it", SendButtonMatcher.isSendLabel(it))
        }
    }

    @Test
    fun guessRejectsFarBottomNavBarAndOversizedButton() {
        val input = Box(63, 1800, 1017, 1920)
        val navBarBtn = cand("nav", 890, 2240, 998, 2330) // bottom + 106dp (> 92dp)
        val wideBtn = cand("wide", 700, 1950, 1030, 2050) // width 110dp (> 96dp)
        val validToolbarBtn = cand("ok", 890, 1960, 998, 2068) // bottom + 13dp..49dp, 36dp square

        assertNull(
            SendButtonMatcher.pickWithReason(
                inputBounds = input,
                candidates = listOf(navBarBtn, wideBtn),
                beforeEnabledKeys = emptySet(),
                density = density,
                screenHeight = screenH,
                allowGuess = true
            )
        )
        assertEquals(
            "ok",
            SendButtonMatcher.pickWithReason(
                inputBounds = input,
                candidates = listOf(navBarBtn, wideBtn, validToolbarBtn),
                beforeEnabledKeys = emptySet(),
                density = density,
                screenHeight = screenH,
                allowGuess = true
            )?.candidate?.key
        )
    }

    @Test
    fun unlabelledRetapPicksOnlyNearbySameButtonAndNeverDistantPlusOrMenu() {
        // 無ラベル送信ボタンのリタップで、ツリー先頭にある上部メニューや左下「＋」を誤タップしない
        val prevSend = Box(890, 2060, 998, 2168)
        val topMenu = Box(36, 120, 144, 228) to false
        val leftPlus = Box(90, 2060, 198, 2168) to false
        val slightlyShiftedSend = Box(890, 2048, 998, 2156) to false

        assertEquals(
            2,
            SendButtonMatcher.pickClosestRetapIndex(
                candidates = listOf(topMenu, leftPlus, slightlyShiftedSend),
                prevButtonBounds = prevSend,
                density = density
            )
        )
        // 送信ボタンが消えて上部メニューと左下「＋」だけ残っている場合は null（GONE 扱い）
        assertNull(
            SendButtonMatcher.pickClosestRetapIndex(
                candidates = listOf(topMenu, leftPlus),
                prevButtonBounds = prevSend,
                density = density
            )
        )
    }

    @Test
    fun fallbackClickRescuesUnlabelledSendInterceptedByPasteToastWithoutCancelMisclick() {
        // 無ラベル APPEARED 送信ボタンが「貼り付けました」トーストに吸われて文字が残っている時は救出許可
        assertTrue(
            SendButtonMatcher.shouldAllowFallbackClick(
                initialHadSendLabel = false,
                currentHasSendLabel = false,
                currentHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                inputStillHasText = true
            )
        )
        // 元々 Send message ラベル付きだったボタンがラベル無し/停止ボタンに変わった時は絶対に押さない
        assertFalse(
            SendButtonMatcher.shouldAllowFallbackClick(
                initialHadSendLabel = true,
                currentHasSendLabel = false,
                currentHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                inputStillHasText = true
            )
        )
        // 停止ボタン出現中や文字消去済み時は押さない
        assertFalse(
            SendButtonMatcher.shouldAllowFallbackClick(
                initialHadSendLabel = false,
                currentHasSendLabel = false,
                currentHasBadLabel = false,
                hasNearbyStopOrCancelButton = true,
                inputStillHasText = true
            )
        )
        assertFalse(
            SendButtonMatcher.shouldAllowFallbackClick(
                initialHadSendLabel = false,
                currentHasSendLabel = false,
                currentHasBadLabel = false,
                hasNearbyStopOrCancelButton = false,
                inputStillHasText = false
            )
        )
    }
}
