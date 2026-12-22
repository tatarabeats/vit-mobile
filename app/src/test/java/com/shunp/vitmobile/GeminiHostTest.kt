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

    private val brave = "com.brave.browser_shunpei"

    @Test fun antigravityWebApkCountsAsAntigravity() {
        assertEquals(GeminiHost.ANTIGRAVITY, GeminiHost.mapPackage(brave,
            sequenceOf("Message input"), sequenceOf("Antigravity", "Send message")))
    }

    @Test fun antigravityConversationOnPhone() {
        // 2026-12-06 実機の会話画面: 入力欄にラベルは無く、下のボタンだけが見える
        assertEquals(GeminiHost.ANTIGRAVITY, GeminiHost.mapPackage(brave, sequenceOf(""),
            sequenceOf("Ask anything, @ to mention, / for actions", "Add context",
                "Select model, current: Orchestrator Gemini", "Record voice memo", "Send message")))
    }

    @Test fun antigravityPickedFromScreenOnly() {
        // 入力欄を自分で選ぶ時は画面の一番上から見る
        assertEquals(GeminiHost.ANTIGRAVITY, GeminiHost.mapPackage(brave,
            emptySequence(), sequenceOf("Antigravity", "Message input")))
    }

    @Test fun grokInOwnXWebApk() {
        // 2026-12-07 実機: 入力欄にラベルなし、上に「新しいチャット」「履歴」、下にモード「ファスト」と「停止」
        assertEquals(GeminiHost.GROK, GeminiHost.mapPackage(brave, sequenceOf("\n"),
            sequenceOf("Grok", "通知", "履歴", "新しいチャット", "ファスト", "停止")))
    }

    @Test fun xTimelineInWebApkStaysBrowser() {
        // X の下のタブの「Grok」だけでは Grok の会話ではない
        assertEquals(brave, GeminiHost.mapPackage(brave, sequenceOf("ポストする"),
            sequenceOf("ホーム", "Grok", "通知", "ダイレクトメッセージ")))
    }

    @Test fun otherSiteInBrowserStaysBrowser() {
        assertEquals(brave, GeminiHost.mapPackage(brave, sequenceOf("Message input"), sequenceOf("Chat", "Send message")))
        assertEquals(brave, GeminiHost.mapPackage(brave, sequenceOf("検索"), sequenceOf("Antigravity")))
    }

    @Test fun googleAiModeInBrowserCountsAsGemini() {
        assertEquals(GeminiHost.GEMINI, GeminiHost.mapPackage(brave, sequenceOf(""),
            sequenceOf("AI モードの検索履歴", "Google ホームへ", "AI モードの会話", "sofi に対する AI モードの回答", "画像をアップロード")))
        assertEquals(GeminiHost.GEMINI, GeminiHost.mapPackage(brave, sequenceOf(""),
            sequenceOf("Google ホームへ", "追加の質問", "AI モードで質問する")))
    }

    @Test fun collapsedBarLabelsIncludeAiModeFollowUp() {
        assertEquals(true, GeminiHost.COLLAPSED_BAR_LABELS.any { "追加の質問をする".contains(it) })
        assertEquals(true, GeminiHost.COLLAPSED_BAR_LABELS.any { "Ask anything".contains(it) })
    }

    @Test fun normalGoogleSearchInBrowserStaysBrowser() {
        assertEquals(brave, GeminiHost.mapPackage(brave, sequenceOf("検索"),
            sequenceOf("google.com/search", "AI モード", "すべて", "画像", "動画")))
    }

    @Test fun browserAddressBarDetection() {
        assertEquals(true, GeminiHost.isBrowserAddressBar("com.brave.browser_shunpei:id/url_bar", "Google で検索または URL を入力"))
        assertEquals(true, GeminiHost.isBrowserAddressBar("com.android.chrome:id/url_bar", null))
        assertEquals(true, GeminiHost.isBrowserAddressBar(null, "Search or type URL"))
        assertEquals(false, GeminiHost.isBrowserAddressBar(null, null))
        assertEquals(false, GeminiHost.isBrowserAddressBar("", "AI モードで質問する"))
    }

    @Test fun antigravityBusyScreenMatches() {
        // 生成中に Cancel (Ctrl+D) や Agent permissions preset が表示されている状態でも連続送信対象と判定する
        assertEquals(GeminiHost.ANTIGRAVITY, GeminiHost.mapPackage(brave,
            sequenceOf("Message input"),
            sequenceOf("Agent permissions preset: Turbo", "Cancel (Ctrl+D)", "Send message")))
        assertEquals(GeminiHost.ANTIGRAVITY, GeminiHost.mapPackage(brave,
            emptySequence(),
            sequenceOf("Message input", "Cancel (Ctrl+D)")))
        // 印が片方だけでは他サイトで誤爆しない
        assertEquals(brave, GeminiHost.mapPackage(brave,
            emptySequence(),
            sequenceOf("Cancel (Ctrl+D)", "Settings")))
        assertEquals(brave, GeminiHost.mapPackage(brave,
            emptySequence(),
            sequenceOf("Agent permissions preset: Turbo")))
    }

    @Test fun bfsFindsHeaderAndComposerPastDeepConversationTree() {
        data class FakeNode(val label: String, val children: List<FakeNode> = emptyList())
        // 深い会話履歴ノード（3500個）を途中に挟んでも、浅い階層にあるヘッダーと入力欄の両方を拾えること
        var deep = FakeNode("old message 3500")
        for (i in 3499 downTo 1) deep = FakeNode("old message $i", listOf(deep))
        val root = FakeNode("root", listOf(
            FakeNode("Antigravity"),
            deep,
            FakeNode("composer", listOf(FakeNode("Message input"), FakeNode("Send message")))
        ))
        val labels = GeminiHost.collectBfs(root, 6000, { it.children }, { listOf(it.label) })
        assertEquals(GeminiHost.ANTIGRAVITY, GeminiHost.mapPackage(brave, emptySequence(), labels))
    }

    @Test fun normalReaderPageInBrowserStaysBrowser() {
        assertEquals(brave, GeminiHost.mapPackage(brave,
            sequenceOf("piccoma.com/web/viewer/11400/584182"),
            sequenceOf("piccoma", "前へ", "次へ", "戻る")))
    }
}
