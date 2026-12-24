package com.shunp.vitmobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class InputAccessibilityService : AccessibilityService() {
    companion object {
        const val ACTION_PASTE = "com.shunp.vitmobile.ACTION_PASTE"
        const val ACTION_DEBUG_INSERT = "com.shunp.vitmobile.DEBUG_INSERT"
        const val ACTION_EXTERNAL_CLIP_TEXT = "com.shunp.vitmobile.EXTERNAL_CLIP_TEXT"
        const val EXTRA_TEXT = "text"
        const val CLAUDE_PACKAGE = "com.anthropic.claude"
        internal const val TEMP_PASTE_LABEL = "VIT_TEMP_PASTE"
        internal const val RESTORE_IMAGE_CLIP_LABEL = "VIT_RESTORE_CLIP"
        internal const val PC_IMAGE_CLIP_LABEL = "VIT_PC_CLIP"
        internal const val IMAGE_CLIP_KEEP_MS = 600_000L
        private const val TAG = "VIT_ACC"
        @Volatile
        private var pasteClipGen = 0L
        @Volatile
        private var rememberedImageClip: android.content.ClipData? = null
        @Volatile
        private var rememberedImageSetAt = 0L
        @Volatile
        private var selfClipWriteUntil = 0L

        internal fun shouldInvalidateImageClip(nowMs: Long, selfWriteUntilMs: Long): Boolean =
            nowMs > selfWriteUntilMs

        internal fun isRememberedImageFresh(nowMs: Long, setAtMs: Long): Boolean =
            setAtMs > 0L && (nowMs - setAtMs) in 0L..IMAGE_CLIP_KEEP_MS

        internal fun isCopyActionLabel(label: String?): Boolean {
            val s = label?.trim()?.lowercase() ?: return false
            if (s.isEmpty() || s.length > 40) return false
            if (s.contains("貼り付け") || s.contains("貼付") || s.contains("paste")) return false
            return s.contains("コピー") || s.contains("切り取り") ||
                s == "copy" || s.startsWith("copy ") || s.endsWith(" copy") ||
                s == "cut" || s.startsWith("cut ") || s.contains("copied")
        }

        internal fun isCopyNotificationMessage(text: String?): Boolean {
            val s = text?.trim()?.lowercase() ?: return false
            if (s.isEmpty()) return false
            if (s.contains("pasted") || s.contains("paste") || s.contains("貼り付け") || s.contains("貼付")) return false
            return s.contains("copied") || s.contains("コピー")
        }

        internal fun markSelfClipWrite(windowMs: Long = 1000L) {
            selfClipWriteUntil = android.os.SystemClock.uptimeMillis() + windowMs
        }

        internal fun clearRememberedImageClip() {
            rememberedImageClip = null
            rememberedImageSetAt = 0L
        }

        internal fun onExternalClipChanged(nowMs: Long = android.os.SystemClock.uptimeMillis()) {
            if (shouldInvalidateImageClip(nowMs, selfClipWriteUntil)) {
                clearRememberedImageClip()
            }
        }

        internal fun setPrimaryImageClip(
            ctx: Context,
            uri: android.net.Uri,
            mimeType: String,
            label: String
        ): Boolean {
            val clipCtx = instance ?: ctx
            val cm = clipCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            val desc = android.content.ClipDescription(label, arrayOf(mimeType))
            val clip = android.content.ClipData(desc, android.content.ClipData.Item(uri))
            markSelfClipWrite(1000L)
            cm.setPrimaryClip(clip)
            rememberedImageClip = clip
            rememberedImageSetAt = android.os.SystemClock.uptimeMillis()
            return true
        }

        internal fun buildRestoredImageClip(
            nowMs: Long = android.os.SystemClock.uptimeMillis()
        ): android.content.ClipData? {
            val src = rememberedImageClip ?: return null
            if (!isRememberedImageFresh(nowMs, rememberedImageSetAt)) {
                clearRememberedImageClip()
                return null
            }
            if (src.itemCount == 0) return null
            val uri = src.getItemAt(0)?.uri ?: return null
            val d = src.description
            val mimes = Array(d.mimeTypeCount) { d.getMimeType(it) }
            return android.content.ClipData(
                android.content.ClipDescription(RESTORE_IMAGE_CLIP_LABEL, mimes),
                android.content.ClipData.Item(uri)
            )
        }

        internal fun createTempPasteClip(text: String): android.content.ClipData {
            val clip = android.content.ClipData.newPlainText(TEMP_PASTE_LABEL, text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                    putBoolean("com.samsung.android.content.clipboard.EXTRA_EXCLUDE_CLIPBOARD", true)
                }
            }
            return clip
        }
        // 最後にフォーカスされた入力欄の情報（fragment 間遷移で失われるのを補償）
        @Volatile
        var lastFocusedBounds: Rect? = null
        @Volatile
        var lastFocusedPackage: String? = null
        @Volatile
        var lastFocusedClass: String? = null

        /** 起動ゾーンから画面の状態を問い合わせるために保持する */
        @Volatile
        var instance: InputAccessibilityService? = null

        /** 今フォアグラウンドにあるアプリのパッケージ名 */
        fun currentPackage(): String? {
            val svc = instance ?: return null
            return try {
                svc.findAppRoot()?.packageName?.toString()
            } catch (_: Exception) {
                null
            }
        }

        /**
         * 入力欄にフォーカスが当たっているか。
         * 除外アプリ（ブラウザ等）でも、文字を打つ場面なら音声入力を使いたい。
         * 動画を見ているだけの時は入力欄が無いので、そこで区別する。
         */
        fun hasFocusedEditable(): Boolean {
            val svc = instance ?: return false
            return try {
                svc.findFocusedInput() != null
            } catch (_: Exception) {
                false
            }
        }

        /**
         * 表示中のソフトキーボードの上端 Y。出ていなければ -1。
         * キーボードの端（バックスペース等）の連打で起動ゾーンが反応しないよう除外するのに使う。
         */
        /** 画面上の (x, y) にある、横にスクロールできる部品の説明を返す（無ければ null） */
        /** 直前の判定で指の下にあった部品（記録用） */
        var lastNodesAtPoint = ""

        /** 入力欄を含む枠（画面下の文字入力欄）は表ではない */
        private fun hasEditText(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int): Boolean {
            if (n == null || depth > 5) return false
            if (n.className?.toString()?.endsWith("EditText") == true) return true
            for (i in 0 until n.childCount) if (hasEditText(n.getChild(i), depth + 1)) return true
            return false
        }

        fun horizontalScrollerAt(x: Int, y: Int): String? {
            val svc = instance ?: return null
            if (x < 0 || y < 0) return null
            return try {
                val left = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
                val right = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
                val screenH = svc.resources.displayMetrics.heightPixels
                val r = Rect()
                var found: String? = null
                val seen = mutableListOf<String>()
                // 指の下に、縦にスクロールできる会話の一覧があるか（グラフはその中にしか出ない）
                var inScrollingList = false
                // Compose は親の枠の外に子が出ることがあるので、親の枠で探索を打ち切らず全部見る（2026-10-13 表を見落とした）
                fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
                    if (n == null || found != null || depth > 80) return
                    n.getBoundsInScreen(r)
                    if (r.contains(x, y) && n.isScrollable) inScrollingList = true
                    if (r.contains(x, y) && r.height() < screenH * 0.6f) {
                        val cls = n.className?.toString()?.substringAfterLast('.') ?: ""
                        val ids = n.actionList.map { it.id }
                        val hasText = !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()
                        if (seen.size < 8) seen += "$cls${if (n.isScrollable) "*" else ""}${if (hasText) "t" else ""}${if (n.isClickable) "c" else ""}${r.width()}x${r.height()}/${n.childCount}"
                        // Claude アプリの表（とコード）は横スクロールの印が無い。文字を持たない・押せない・画面幅いっぱいの
                        // 高さのある部品として出るので、その形で見分ける（2026-10-14 実測: 表の上で View984x907）
                        val screenW = svc.resources.displayMetrics.widthPixels
                        if (cls == "View" && !hasText && !n.isClickable && !n.isScrollable
                            && r.width() >= screenW * 0.85f && r.left > 0 && r.right < screenW && r.height() >= 120
                            && n.packageName == CLAUDE_PACKAGE && !hasEditText(n, 0)) {
                            found = "table-like $cls ${r.width()}x${r.height()}"
                            return
                        }
                        // 画面いっぱいの横ページ送り（タブの切り替え等）は表ではないので、画面の高さの6割より低いものだけ見る
                        if (cls.contains("HorizontalScrollView") || left in ids || right in ids) {
                            found = "$cls ${r.width()}x${r.height()}"
                            return
                        }
                    }
                    for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
                }
                for (w in svc.windows) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    walk(w.root, 0)
                    if (found != null) break
                }
                lastNodesAtPoint = seen.joinToString(" ") + if (inScrollingList) " (in list)" else ""
                // グラフ（絵として描かれた図）は部品の情報が出てこず、指の下に何も見つからない。
                // 何も無い所で始まったなぞりはグラフの横スクロールとみなして開かない（2026-10-25 駿平さん
                // 「横スクロールのグラフを横スクロールしてる時にめっちゃ干渉してくる」。記録で under=[] を確認）
                // ただし、何も書いていない新規スレッドの画面も真ん中に部品が無く、ここで全部捨てていた（2026-11-03 駿平さん
                // 「新規スレッドの画面で左から右のスワイプが効かない」）。会話が無ければグラフも無いので、
                // 縦にスクロールする会話の一覧の中で始まった時だけグラフとみなす。
                found ?: if (seen.isEmpty() && inScrollingList) "no-node (chart-like)" else null
            } catch (_: Exception) { null }
        }

        fun imeTop(): Int {
            val svc = instance ?: return -1
            return try {
                var top = -1
                for (w in svc.windows) {
                    if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                    val r = Rect()
                    w.getBoundsInScreen(r)
                    if (r.height() > 0 && (top < 0 || r.top < top)) top = r.top
                }
                top
            } catch (_: Exception) {
                -1
            }
        }

        /**
         * 画面のキワに置いた起動ゾーンは、そこへの普通のタップを飲み込んでしまう。
         * ダブルタップでなかった時は、同じ座標のタップを下のアプリへ流し直す。
         * 呼ぶ側でゾーンを一時的に touch 不可にしてから呼ぶこと（でないと自分で拾い直す）。
         */
        fun passThroughTap(x: Float, y: Float): Boolean {
            val svc = instance ?: return false
            return try {
                val path = android.graphics.Path().apply { moveTo(x, y) }
                val stroke = android.accessibilityservice.GestureDescription
                    .StrokeDescription(path, 0, 40)
                svc.dispatchGesture(
                    android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(stroke).build(),
                    null, null
                )
            } catch (_: Exception) {
                false
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PASTE) {
                val text = intent.getStringExtra(EXTRA_TEXT)
                pasteOrSetText(text)
            }
        }
    }
    private val externalClipReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == ACTION_EXTERNAL_CLIP_TEXT) {
                clearRememberedImageClip()
                Log.d(TAG, "external clip text broadcast -> cleared remembered image")
            }
        }
    }
    private val primaryClipListener = ClipboardManager.OnPrimaryClipChangedListener {
        onExternalClipChanged()
    }
    private val debugSidebarReceiver = DebugSidebarTargetReceiver()
    /** 試験用（debug ビルドだけ）: 録音なしで、話した文と同じ道（挿入→自動送信）を通す */
    private val debugInsertReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!BuildConfig.DEBUG || intent.action != ACTION_DEBUG_INSERT) return
            // 試験用: カードアプリの間は PC から操作できない（デバッグが切れる）ので、VIT が N 秒後にホームへ戻す
            val homeAfter = intent.getLongExtra("home_after", 0L)
            if (homeAfter > 0) {
                handler.postDelayed({ diag("secure-test: home"); performGlobalAction(GLOBAL_ACTION_HOME) }, homeAfter)
                return
            }
            val findTarget = intent.getStringExtra("find_node")
            if (!findTarget.isNullOrBlank()) {
                val seq = intent.getStringExtra("seq") ?: "0"
                handler.post { debugFindNode(findTarget, seq) }
                return
            }
            val t = intent.getStringExtra("text")?.take(200) ?: return
            debugDryRun = intent.getBooleanExtra("dry", false)
            handler.post { pasteOrSetText(t) }
        }
    }
    private var shizukuSwipe: ShizukuSwipeMonitor? = null
    private val secureApps by lazy { SecureAppsController.get(this) }
    private val recoverSecureForeground = object : Runnable {
        override fun run() {
            if (instance !== this@InputAccessibilityService) return
            observeSecureForeground()
            // Also recover when the first window tree is unavailable during reconnection.
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()

        val filter = IntentFilter(ACTION_PASTE)
        val extClipFilter = IntentFilter(ACTION_EXTERNAL_CLIP_TEXT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(externalClipReceiver, extClipFilter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(externalClipReceiver, extClipFilter)
        }
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.addPrimaryClipChangedListener(primaryClipListener)
        } catch (_: Exception) {}
        instance = this
        if (BuildConfig.DEBUG) {
            val debugFilter = IntentFilter(DebugSidebarTargetReceiver.ACTION)
            val insertFilter = IntentFilter(ACTION_DEBUG_INSERT)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(debugSidebarReceiver, debugFilter, Context.RECEIVER_EXPORTED)
                registerReceiver(debugInsertReceiver, insertFilter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(debugSidebarReceiver, debugFilter)
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(debugInsertReceiver, insertFilter)
            }
        }
        configureSidebarObservation()
        updateSidebarForeground(sidebarWindowPackage())
        handler.removeCallbacks(recoverSecureForeground)
        recoverSecureForeground.run()
        if (shizukuSwipe == null) {
            shizukuSwipe = ShizukuSwipeMonitor(this).also { it.start() }
        }
        OverlayService.refreshClaudeSwipe()
        Log.d(TAG, "service connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        handler.removeCallbacks(recoverSecureForeground)
        // PayPay などのために自分で切った時は、カードアプリ用の設定を戻さない（離れた時に AccPause が戻す）
        if (!AccPause.active) secureApps.observerStopped()
        shizukuSwipe?.close()
        shizukuSwipe = null
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        try { unregisterReceiver(externalClipReceiver) } catch (_: Exception) {}
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.removePrimaryClipChangedListener(primaryClipListener)
        } catch (_: Exception) {}
        if (BuildConfig.DEBUG) try { unregisterReceiver(debugSidebarReceiver) } catch (_: Exception) {}
        if (BuildConfig.DEBUG) try { unregisterReceiver(debugInsertReceiver) } catch (_: Exception) {}
        cancelSidebarSwipe()
        hideFreezeFrame(0)
        restoreSoftKeyboardNow()
        isSidebarObservationEnabled = false
        instance = null
        OverlayService.refreshClaudeSwipe()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(recoverSecureForeground)
        if (instance === this && !AccPause.active) secureApps.observerStopped()
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.removePrimaryClipChangedListener(primaryClipListener)
        } catch (_: Exception) {}
        shizukuSwipe?.close()
        shizukuSwipe = null
        hideFreezeFrame(0)
        restoreSoftKeyboardNow()
        if (instance === this) instance = null
        super.onDestroy()
    }

    internal fun refreshShizukuSwipe() { shizukuSwipe?.refresh() }

    internal fun isClaudeForegroundForShizuku(): Boolean {
        updateSidebarForeground(sidebarWindowPackage())
        return sidebarForegroundPackage == CLAUDE_PACKAGE
    }

    /** Shizuku の「インテントを表示」画面に出る合言葉を覚える（作り直されても開けば覚え直す） */
    private var authScanPending = false
    // 画面が落ち着くのを待ってから読む（イベント直後はまだ下から出てくる途中）
    private fun learnShizukuAuth() {
        if (authScanPending) return
        authScanPending = true
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        h.postDelayed({ scanShizukuAuth() }, 700)
        h.postDelayed({ scanShizukuAuth(); authScanPending = false }, 1800)
    }

    private fun scanShizukuAuth() {
        try {
            val roots = (try { windows.mapNotNull { it.root } } catch (_: Exception) { emptyList() }) + listOfNotNull(rootInActiveWindow)
            val texts = mutableListOf<String>()
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
                if (n == null || depth > 30) return
                n.text?.toString()?.let { texts += it }
                for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
            }
            roots.filter { it.packageName == "moe.shizuku.privileged.api" }.forEach { walk(it, 0) }
            if (texts.none { it.trim() == "auth:" }) return
            val token = texts.firstOrNull { Regex("[A-Za-z0-9]{16,64}").matches(it.trim()) }?.trim() ?: return
            if (token != Prefs.getShizukuAuth(this)) {
                Prefs.setShizukuAuth(this, token)
                diag("shizuku auth learned")
            }
        } catch (_: Exception) {}
    }

    /** フォーカスイベントを常時監視して、最後にフォーカスされた入力欄を記憶 */
    private val amazonPanel by lazy { AmazonPanel(this) }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        // Amazon の商品ページに Keepa のグラフとさくらチェッカーを出す（ブラウザーの書き換えと、前面アプリの切り替えの時だけ見る）
        val ep = e.packageName?.toString()
        // 2026-11-05 駿平さん「邪魔なポップアップが出てるだけ」→ 重ね表示はやめる（ページの中に出すのはブラウザーの拡張機能で行う）
        if (AmazonPanel.ENABLED && (ep in AmazonPanel.BROWSERS || e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
            try { amazonPanel.onEvent(findAppRoot()) } catch (_: Exception) {}
        }
        // 外部コピー操作・コピー通知の検知（スクショ保持を上書きしないため）
        if (ep != packageName && rememberedImageClip != null) {
            if (e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                val clickLabels = ArrayList<String>(4)
                e.contentDescription?.toString()?.let(clickLabels::add)
                e.text?.forEach { it?.toString()?.let(clickLabels::add) }
                e.source?.let { s ->
                    s.contentDescription?.toString()?.let(clickLabels::add)
                    s.text?.toString()?.let(clickLabels::add)
                }
                if (clickLabels.any { isCopyActionLabel(it) }) {
                    onExternalClipChanged()
                    Log.d(TAG, "copy click detected -> cleared remembered image")
                }
            } else if (e.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
                val msg = buildString {
                    append(e.contentDescription?.toString() ?: "")
                    e.text?.forEach { append(" ").append(it?.toString() ?: "") }
                }
                if (isCopyNotificationMessage(msg) &&
                    shouldInvalidateImageClip(android.os.SystemClock.uptimeMillis(), selfClipWriteUntil)
                ) {
                    clearRememberedImageClip()
                    Log.d(TAG, "copy notification detected -> cleared remembered image: ${msg.take(60)}")
                }
            }
        }
        // ホーム画面でカード・銀行アプリのアイコンを押した瞬間に、開く前からデバッグを切る
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            try { TabBridge.prefetchPcBrowserState(this) } catch (_: Exception) {}
        }
        if (e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && ep in SecureLabels.LAUNCHERS) {
            try {
                val texts = ArrayList<String>()
                e.text?.forEach { it?.toString()?.let(texts::add) }
                e.contentDescription?.toString()?.let(texts::add)
                e.source?.let { s ->
                    s.text?.toString()?.let(texts::add)
                    s.contentDescription?.toString()?.let(texts::add)
                }
                if (texts.any { it.isNotBlank() }) diag("launcher-click ${texts.joinToString("|").take(80)}")
                secureApps.launcherTap(texts)
            } catch (_: Exception) {}
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            || e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            updateSidebarForeground(sidebarWindowPackage())
            // カードアプリが起動直後に出す画面（「USB デバッグが…」など）の文字を記録する（何を見て閉じたか調べる用）
            if (ep != null && Prefs.isSecureApp(this, ep)) {
                val words = e.text?.joinToString("|") ?: ""
                diag("secure-window $ep ${e.className} ${words.take(200)}")
                if (words.contains("デバッグ") || words.contains("開発者向け")) secureApps.debugWarning(ep)
            }
            observeSecureForeground(e.packageName?.toString(), e.windowId)
            if (e.packageName == "moe.shizuku.privileged.api") learnShizukuAuth()
            return
        }
        // 合言葉の画面は下からせり上がるので、表示が落ち着いた後の書き換えイベントでも探す
        if (e.packageName == "moe.shizuku.privileged.api") learnShizukuAuth()
        if (e.eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED
            && e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            && e.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED
        ) return
        val src = e.source ?: return
        // 画面の書き換えイベントは、カーソルが入っていない入力欄でも飛んでくる。
        // それを覚えると、触っていない欄（ブラウザの検索欄等）へ入れてしまうので除く
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !src.isFocused) return
        if (src.packageName?.toString() == packageName) return
        if (looksLikeInput(src) && !GeminiHost.isBrowserAddressBar(src)) {
            val r = Rect()
            src.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                lastFocusedBounds = r
                lastFocusedPackage = src.packageName?.toString()
                lastFocusedClass = src.className?.toString()
                Log.d(TAG, "remember input: pkg=${lastFocusedPackage} class=${lastFocusedClass} bounds=$r")
            }
        }
    }

    override fun onInterrupt() { cancelSidebarSwipe() }

    var isSidebarObservationEnabled = false
        private set
    private val sidebarSwipe by lazy { RightSwipeTracker(80f * resources.displayMetrics.density) }
    private var sidebarTapInFlight = false

    private fun configureSidebarObservation() {
        isSidebarObservationEnabled = false
        if (Build.VERSION.SDK_INT < 35) {
            sidebarDiag("observation unavailable: API < 35; edge fallback")
            return
        }
        val info = serviceInfo ?: return
        try {
            val setter = AccessibilityServiceInfo::class.java.getMethod(
                "setObservedMotionEventSources", Int::class.javaPrimitiveType!!)
            val getter = AccessibilityServiceInfo::class.java.getMethod("getObservedMotionEventSources")
            // This is a hidden @TestApi guarded by a signature permission, not a
            // public Android 15 API. Never enable consuming touchscreen delivery
            // while probing an ordinary installation without that permission.
            check(checkSelfPermission("android.permission.ACCESSIBILITY_MOTION_EVENT_OBSERVING")
                == android.content.pm.PackageManager.PERMISSION_GRANTED) { "signature permission unavailable" }
            info.setMotionEventSources(InputDevice.SOURCE_TOUCHSCREEN)
            // setMotionEventSources clears observed sources, so order matters.
            setter.invoke(info, InputDevice.SOURCE_TOUCHSCREEN)
            setServiceInfo(info)
            val applied = serviceInfo ?: error("service info unavailable")
            check(applied.motionEventSources == InputDevice.SOURCE_TOUCHSCREEN
                && getter.invoke(applied) == InputDevice.SOURCE_TOUCHSCREEN) { "observation not retained" }
            isSidebarObservationEnabled = true
            sidebarDiag("observation enabled")
        } catch (e: Exception) {
            // Clear both fields (the public setter clears the observed field too).
            // Never publish an info containing only the consuming source mask.
            info.setMotionEventSources(0)
            try { setServiceInfo(info) } catch (_: Exception) { disableSelf() }
            sidebarDiag("observation unavailable: ${e.javaClass.simpleName} ${e.message}; edge fallback")
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (!isSidebarObservationEnabled || sidebarTapInFlight
            || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return
        if (event.actionMasked == MotionEvent.ACTION_DOWN) updateSidebarForeground(sidebarWindowPackage())
        if (!isSidebarTargetActive()) {
            cancelSidebarSwipe()
            return
        }
        if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL
            || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
            || event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            cancelSidebarSwipe()
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sidebarSwipe.begin(event.rawX, event.rawY, resources.displayMetrics.widthPixels.toFloat())
                OverlayService.updateSidebarProgress(0f)
            }
            MotionEvent.ACTION_MOVE -> OverlayService.updateSidebarProgress(
                sidebarSwipe.progress(event.rawX, event.rawY))
            MotionEvent.ACTION_UP -> {
                if (sidebarSwipe.end(event.rawX, event.rawY)) completeSidebarSwipe()
                else OverlayService.finishSidebarProgress(false)
            }
        }
    }

    fun cancelSidebarSwipe() {
        sidebarSwipe.cancel()
        OverlayService.finishSidebarProgress(false)
    }

    fun completeSidebarSwipe() {
        if (!isSidebarTargetActive()) { cancelSidebarSwipe(); return }
        if (BuildConfig.DEBUG) Log.i("VIT_SWIPE", "detected")
        OverlayService.finishSidebarProgress(true)
        openClaudeSidebar()
    }

    fun isSidebarTargetActive(): Boolean = Prefs.isClaudeSwipeEnabled(this)
        && sidebarForegroundPackage == DebugSidebarTargetReceiver.targetPackage(this)

    private fun sidebarWindowPackage(): String? = try {
        // Do not reuse findAppRoot(): it deliberately skips VIT/system windows
        // for voice insertion, which could leave Claude stale behind another UI.
        val window = windows.firstOrNull { it.isFocused
            && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
            && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        if (window != null) window.root?.packageName?.toString()
        else rootInActiveWindow?.packageName?.toString()
    } catch (_: Exception) { null }

    @Suppress("DEPRECATION")
    private fun observeSecureForeground(eventPackage: String? = null, eventWindowId: Int = -1) {
        // A focused system window/keyboard must not become a "normal app" exit.
        val pkg = try {
            val focused = windows.firstOrNull { it.isFocused }
            if (focused != null) {
                if (focused.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    val root = focused.root
                    try {
                        // Some financial apps do not expose their node tree. The
                        // event is safe to use only for this focused app window.
                        if (focused.id == eventWindowId && eventPackage != null) eventPackage
                        else root?.packageName?.toString()
                    } finally { root?.recycle() }
                } else null
            } else {
                val root = rootInActiveWindow
                try { root?.packageName?.toString() } finally { root?.recycle() }
            }
        } catch (_: Exception) { null }
        secureApps.foreground(pkg)
        // PayPay などは、ユーザー補助がオンだと使えない。前面の間だけ自分を切る（離れたら AccPause が戻す）
        AccPause.onForeground(this, pkg)
    }

    private fun sidebarDiag(message: String) {
        diag("sidebar: $message")
        if (BuildConfig.DEBUG) Log.i("VIT_SWIPE", "sidebar $message")
    }

    /** サイドバー専用。既存の入力先・録音用 currentPackage() の判定は変えない。 */
    @Volatile
    var sidebarForegroundPackage: String? = null
        private set

    private fun updateSidebarForeground(pkg: String?) {
        if (sidebarForegroundPackage == pkg) return
        sidebarForegroundPackage = pkg
        cancelSidebarSwipe()
        OverlayService.refreshClaudeSwipe()
    }


    /** Return value means click accepted / tap dispatched, not proof the drawer opened.
     *  checkOnly=true の時は押さずに「一覧が開いているか」だけを返す。 */
    private var lastSidebarOpenSkip = 0L

    // ---- Claude の「戻る→メニュー」の間、直前の画面を写した一枚をかぶせて、途中の一覧（Code）を見せない ----
    // 2026-11-13 駿平さん「CODEの方は、そもそも一瞬も開いてほしくない…メニューだけ一発で開けようにしてほしいのに、
    // 一瞬CODEを挟むから結構邪魔」。Claude アプリ 1.261109 の会話の画面にはメニューのボタンが無く、
    // 「戻る」で一覧に出てから「メニューを開く」を押すしかない。記録では、その間の約0.7秒、一覧が見えていた
    private var freezeView: android.widget.ImageView? = null
    private var freezeBitmap: android.graphics.Bitmap? = null
    private var sidebarChainAlive = false
    private var sidebarBackAt = 0L
    private var sidebarBusyUntil = 0L

    // ---- 2026-11-20 駿平さん「スワイプした瞬間に切り替わらないといけない」「VIT を開いた状態で左から右、
    // その後に右から左にスワイプしたら、VIT のスレッドに戻るべき…コードを開くなんて動作はありえない」 ----
    // 記録（17:38）: なぞってからメニューが出るまで 1.1〜1.3 秒。うち 0.5 秒は、Claude 1.261117 のメニューの
    // 項目（最近の項目・スケジュール済みタスク・Dispatch など）を「開いた」と見分けられず、上限まで待っていた分。
    // メニューは「戻る」で Code の一覧に出てから開くので、メニューを閉じると Code の一覧が出ていた。
    // ・メニューを押した後に新しく出た項目で「開いた」と見分ける（押す前の一覧にあった言葉は数えない）
    // ・開いたメニューを写しておき、次からはなぞった瞬間にその写しを出す
    // ・左へなぞったら、会話の写しをすぐかぶせ、その下で元のスレッド（題名で探す）を押して戻す
    private val NAV_DRAWER_WORDS = setOf("最近の項目", "recents", "recent", "すべて表示", "view all", "see all",
        "スケジュール済みタスク", "scheduled tasks", "scheduled", "dispatch", "新規セッション", "new session",
        "その他", "more", "チャット", "chats", "プロジェクト", "projects", "code", "コード", "設定", "settings")
    private var lastNavLabels: Set<String> = emptySet()
    private var navLabelsBeforeMenu: Set<String> = emptySet()
    private var chatSnapshot: android.graphics.Bitmap? = null
    private var drawerSnapshot: android.graphics.Bitmap? = null
    private var returnTitle: String? = null
    private var returnArmedAt = 0L
    private var returnBusyUntil = 0L
    private val BACK_LABELS = setOf("戻る", "back", "navigate up", "上へ移動", "前に戻る")

    private fun menuOpenedSinceMenuPress(): Boolean {
        val legacy = try { openClaudeSidebar(checkOnly = true) } catch (_: Exception) { false }
        return legacy || (lastNavLabels - navLabelsBeforeMenu).size >= 2
    }

    private fun keepChatSnapshot(bitmap: android.graphics.Bitmap) {
        val old = chatSnapshot
        chatSnapshot = bitmap
        if (old != null && old !== bitmap && old !== freezeBitmap && old !== drawerSnapshot) {
            try { old.recycle() } catch (_: Exception) {}
        }
    }

    /** 開き切ったメニューを写しておく（次のなぞりで、すぐ出す）。メニューが開いていると確かめられた時だけ。 */
    @android.annotation.TargetApi(30)
    private fun captureDrawerSnapshot() {
        if (Build.VERSION.SDK_INT < 30 || freezeView != null) return
        if (!isClaudeForegroundForShizuku() || !menuOpenedSinceMenuPress()) {
            sidebarDiag("menu image not taken (menu not open)")
            return
        }
        val root = claudeRoot() ?: return
        if ((scanClaude(root, null).topLeft ?: "") in BACK_LABELS) return
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        val bitmap = try { android.graphics.Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) }
                            catch (_: Exception) { null }
                        try { buffer.close() } catch (_: Exception) {}
                        if (bitmap == null) return
                        // 写している間に閉じられていたら使わない
                        if (freezeView != null || !menuOpenedSinceMenuPress()) { bitmap.recycle(); return }
                        val old = drawerSnapshot
                        drawerSnapshot = bitmap
                        if (old != null && old !== freezeBitmap && old !== chatSnapshot) old.recycle()
                        sidebarDiag("menu image saved")
                    }
                    override fun onFailure(errorCode: Int) { sidebarDiag("menu image failed code=$errorCode") }
                })
        } catch (_: Exception) {}
    }

    private fun claudeRoot(): AccessibilityNodeInfo? {
        val root = try {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }?.root
                ?: rootInActiveWindow
        } catch (_: Exception) { null }
        return root?.takeIf { it.packageName?.toString() == CLAUDE_PACKAGE }
    }

    private class ClaudeScan(
        val topLeft: String?,
        val topLeftNode: AccessibilityNodeInfo?,
        val topTexts: List<String>,
        val target: AccessibilityNodeInfo?,
        val texts: List<String>,
    )

    /** Claude の画面を読む: 左上のボタンの名前、上の帯の文字（会話の題名）、title と同じ文字の項目（押せる物）。 */
    private fun scanClaude(root: AccessibilityNodeInfo, title: String?): ClaudeScan {
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
        val w = dm.widthPixels
        val h = dm.heightPixels
        var topLeft: String? = null
        var topLeftNode: AccessibilityNodeInfo? = null
        var topLeftX = Int.MAX_VALUE
        val topTexts = mutableListOf<String>()
        var exact: AccessibilityNodeInfo? = null
        var exactY = Int.MAX_VALUE
        var prefix: AccessibilityNodeInfo? = null
        var prefixY = Int.MAX_VALUE
        val texts = mutableListOf<String>()
        fun walk(node: AccessibilityNodeInfo, ancestors: List<AccessibilityNodeInfo>, depth: Int) {
            if (depth > 60) return
            val r = Rect().also { node.getBoundsInScreen(it) }
            if (node.isVisibleToUser && !r.isEmpty && r.left >= 0 && r.centerY() in 0..h) {
                val desc = node.contentDescription?.toString()?.replace('\n', ' ')?.trim().orEmpty()
                val text = node.text?.toString()?.replace('\n', ' ')?.trim().orEmpty()
                val top = r.centerY() < h * 0.14f
                if (node.isClickable && top && r.centerX() < w * 0.2f && r.left < topLeftX) {
                    topLeftX = r.left
                    topLeft = desc.lowercase(java.util.Locale.ROOT)
                    topLeftNode = node
                }
                if (top && text.isNotEmpty() && r.centerX() > w * 0.14f && r.centerX() < w * 0.86f) topTexts.add(text)
                if (text.isNotEmpty() && texts.size < 30) texts.add(text.take(16))
                if (title != null && !top) {
                    val clickable = (listOf(node) + ancestors.asReversed().take(6)).firstOrNull { it.isClickable }
                    if (clickable != null) {
                        if ((text == title || desc == title) && r.top < exactY) { exact = clickable; exactY = r.top }
                        else if (title.length >= 2 && text.startsWith(title) && text.length <= title.length + 40
                            && r.top < prefixY) { prefix = clickable; prefixY = r.top }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, ancestors + node, depth + 1)
            }
        }
        walk(root, emptyList(), 0)
        return ClaudeScan(topLeft, topLeftNode, topTexts, exact ?: prefix, texts)
    }

    /**
     * メニュー（か Code の一覧）で左へなぞった時、メニューを開く前のスレッドへ戻す。引き受けた時 true。
     * 会話の画面にいる時（左上が「戻る」）は何もしない。
     */
    private val CODE_DRAWER_WORDS = setOf("最近の項目", "スケジュール済みタスク", "dispatch", "新規セッション",
        "recents", "scheduled tasks", "new session")

    private fun forgetReturn() {
        returnTitle = null
        val c = chatSnapshot
        chatSnapshot = null
        if (c != null && c !== freezeBitmap) c.recycle()
    }

    fun returnToClaudeThread(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        // 早出しと指を離した時の2回目は、戻している最中なので何もしない（戻るボタンを押させない）
        if (now < returnBusyUntil) return true
        val title = returnTitle ?: return false
        // 2026-11-20 駿平さん「新しいスレッド開いたのに、前まで開いてたスレッドが表示された」:
        // 覚えた題名が残ったまま、別の画面（チャット・新しいスレッド）で右→左をしても戻していた。
        // 戻すのは「VIT がメニューを開いてから2分以内」かつ「今 Code のメニューが開いている」時の1回だけ。
        if (now - returnArmedAt > 2 * 60_000L) { forgetReturn(); return false }
        val root = claudeRoot() ?: return false
        val scan = scanClaude(root, title)
        val tl = scan.topLeft ?: ""
        val drawerOpen = tl !in BACK_LABELS && tl != "メニューを開く" && tl != "open menu" &&
            scan.texts.any { it.trim().lowercase() in CODE_DRAWER_WORDS }
        if (!drawerOpen) {
            forgetReturn()
            sidebarDiag("return skipped (menu not open: topLeft=$tl top=${scan.topTexts.take(2)})")
            return false
        }
        returnTitle = null
        returnBusyUntil = now + 2500
        sidebarBusyUntil = 0L
        hideFreezeFrame(0)
        val shot = chatSnapshot
        if (Build.VERSION.SDK_INT >= 30 && shot != null && !shot.isRecycled) {
            try { showFreezeFrame(shot) {} } catch (e: Exception) { hideFreezeFrame(0) }
        }
        sidebarDiag("return to '$title' start (topLeft=${scan.topLeft} image=${freezeView != null})")
        returnStep(title, now, 0L, 0)
        return true
    }

    private fun returnStep(title: String, startedAt: Long, lastClick: Long, wrongBacks: Int) {
        handler.postDelayed({
            val now = android.os.SystemClock.uptimeMillis()
            val waited = now - startedAt
            fun finish(why: String) {
                sidebarDiag("return $why +${waited}ms")
                returnBusyUntil = 0L
                hideFreezeFrame(100)
            }
            updateSidebarForeground(sidebarWindowPackage())
            if (sidebarForegroundPackage != null && sidebarForegroundPackage != CLAUDE_PACKAGE) {
                finish("stopped (left Claude)"); return@postDelayed
            }
            val root = claudeRoot()
            if (root == null) {
                if (waited > 2000) finish("gave up (no window)") else returnStep(title, startedAt, lastClick, wrongBacks)
                return@postDelayed
            }
            val scan = scanClaude(root, title)
            val onThread = (scan.topLeft ?: "") in BACK_LABELS
            when {
                onThread && scan.topTexts.any { it == title } -> { finish("done '$title'"); return@postDelayed }
                waited > 2000 -> {
                    finish("gave up topLeft=${scan.topLeft} top=${scan.topTexts.take(3)} texts=${scan.texts.take(12)}")
                    return@postDelayed
                }
                now - lastClick < 450 -> {}
                // 指を離した所の別のスレッドが開いた時は、戻ってから探す（1回だけ）
                onThread && wrongBacks < 1 && scan.topLeftNode != null -> {
                    val ok = try { scan.topLeftNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) { false }
                    sidebarDiag("return: other thread open (${scan.topTexts.take(2)}); back=$ok")
                    returnStep(title, startedAt, now, wrongBacks + 1); return@postDelayed
                }
                !onThread && scan.target != null -> {
                    val ok = try { scan.target.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) { false }
                    sidebarDiag("return: pressed '$title' ok=$ok +${waited}ms")
                    returnStep(title, startedAt, now, wrongBacks); return@postDelayed
                }
            }
            returnStep(title, startedAt, lastClick, wrongBacks)
        }, if (lastClick == 0L && wrongBacks == 0 && android.os.SystemClock.uptimeMillis() - startedAt < 5) 0L else 50L)
    }

    @android.annotation.TargetApi(30)
    private fun freezeScreenThen(next: () -> Unit) {
        if (Build.VERSION.SDK_INT < 30) { next(); return }
        hideFreezeFrame(0)
        val started = android.os.SystemClock.uptimeMillis()
        var proceeded = false
        fun proceed(why: String) {
            if (proceeded) return
            proceeded = true
            sidebarDiag("freeze frame $why +${android.os.SystemClock.uptimeMillis() - started}ms")
            next()
        }
        // 写しが取れない・遅い時は、かぶせずに進める（待たせない）
        handler.postDelayed({ proceed("not ready; continuing without it") }, 300)
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        val bitmap = try { android.graphics.Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) }
                            catch (_: Exception) { null }
                        try { buffer.close() } catch (_: Exception) {}
                        if (bitmap == null) { proceed("no bitmap"); return }
                        // 会話の画面の写しは、左なぞりで元のスレッドへ戻す時にもう一度かぶせるので取っておく
                        keepChatSnapshot(bitmap)
                        if (proceeded) return
                        // 前に開いたメニューの写しがあれば、それをすぐ出す（なぞった瞬間にメニューが出たように見せる）
                        val drawer = drawerSnapshot?.takeIf {
                            !it.isRecycled && it.width == bitmap.width && it.height == bitmap.height }
                        try {
                            showFreezeFrame(drawer ?: bitmap) { proceed(if (drawer != null) "shown (menu image)" else "shown") }
                        } catch (e: Exception) {
                            hideFreezeFrame(0)
                            proceed("overlay failed ${e.javaClass.simpleName}")
                        }
                    }
                    override fun onFailure(errorCode: Int) { proceed("screenshot failed code=$errorCode") }
                })
        } catch (e: Exception) {
            proceed("screenshot unavailable ${e.javaClass.simpleName}")
        }
    }

    @android.annotation.TargetApi(30)
    private fun showFreezeFrame(bitmap: android.graphics.Bitmap, onDrawn: () -> Unit) {
        val wm = getSystemService(android.view.WindowManager::class.java)
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        val view = android.widget.ImageView(this).apply {
            setImageBitmap(bitmap)
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
        }
        freezeView = view
        freezeBitmap = bitmap
        // 指の操作は下の Claude にそのまま通す（さわれない・フォーカスを取らない）
        val lp = android.view.WindowManager.LayoutParams(
            dm.widthPixels, dm.heightPixels,
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            x = 0
            y = 0
            title = "VIT-Freeze"
            windowAnimations = 0
            layoutInDisplayCutoutMode =
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        wm.addView(view, lp)
        // 何があっても残さない（画面が固まって見えるのを防ぐ）
        handler.postDelayed({
            if (freezeView === view) {
                sidebarDiag("freeze frame removed by time limit")
                sidebarBusyUntil = 0L
                hideFreezeFrame(0)
            }
        }, 2500)
        // かぶせた一枚が実際に画面に出てから「戻る」を押す
        var drawn = false
        view.viewTreeObserver.addOnDrawListener {
            if (!drawn) { drawn = true; handler.postDelayed({ onDrawn() }, 40) }
        }
    }

    private fun hideFreezeFrame(fadeMs: Long) {
        val view = freezeView ?: return
        val bitmap = freezeBitmap
        freezeView = null
        freezeBitmap = null
        val wm = getSystemService(android.view.WindowManager::class.java)
        val remove = Runnable {
            try { if (view.isAttachedToWindow) wm.removeViewImmediate(view) } catch (_: Exception) {}
            try {
                view.setImageDrawable(null)
                if (bitmap != null && bitmap !== chatSnapshot && bitmap !== drawerSnapshot) bitmap.recycle()
            } catch (_: Exception) {}
        }
        if (fadeMs <= 0) { remove.run(); return }
        try { view.animate().alpha(0f).setDuration(fadeMs).start() } catch (_: Exception) {}
        handler.postDelayed(remove, fadeMs + 30)
    }

    /** メニューを押した後、メニューが開き切ってから かぶせた一枚を外す（押して 0.25〜0.5 秒）。 */
    private fun releaseFreezeWhenMenuOpen(pressedAt: Long) {
        if (freezeView == null) { sidebarBusyUntil = 0L; return }
        handler.postDelayed({
            if (freezeView == null) { sidebarBusyUntil = 0L; return@postDelayed }
            val waited = android.os.SystemClock.uptimeMillis() - pressedAt
            val open = waited >= 250 && menuOpenedSinceMenuPress()
            if (open || waited >= 600) {
                sidebarDiag("freeze frame release (menu open=$open) +${waited}ms after menu press " +
                    "new=${lastNavLabels - navLabelsBeforeMenu} before=$navLabelsBeforeMenu")
                sidebarBusyUntil = 0L
                hideFreezeFrame(120)
                if (open) handler.postDelayed({ captureDrawerSnapshot() }, 300)
            } else {
                releaseFreezeWhenMenuOpen(pressedAt)
            }
        }, 50)
    }

    fun openClaudeSidebar(checkOnly: Boolean = false, afterBack: Int = 0): Boolean {
        if (afterBack > 0) sidebarChainAlive = false
        val result = openClaudeSidebarStep(checkOnly, afterBack)
        // 「戻る」の後の続きが終わった（押せた後の待ちも、探し直しも無い）時は、かぶせた一枚を必ず外す
        if (afterBack > 0 && !sidebarChainAlive) {
            sidebarBusyUntil = 0L
            hideFreezeFrame(0)
        }
        return result
    }

    private fun openClaudeSidebarStep(checkOnly: Boolean, afterBack: Int): Boolean {
        if (!checkOnly && afterBack == 0 && android.os.SystemClock.uptimeMillis() < sidebarBusyUntil) {
            sidebarDiag("skipped (already opening the menu)")
            return false
        }
        // 「戻る」の後、次の画面が出るまでは 0.05 秒おきに探し直す（戻るを押してから最大 1.5 秒）
        fun retryAfterBack(): Boolean {
            if (afterBack <= 0 || android.os.SystemClock.uptimeMillis() - sidebarBackAt >= 1500) return false
            sidebarChainAlive = true
            handler.postDelayed({ openClaudeSidebar(afterBack = afterBack + 1) }, 50)
            return true
        }
        lastNavLabels = emptySet()
        updateSidebarForeground(sidebarWindowPackage())
        // 画面が切り替わる途中は、前面の窓が一瞬読めないことがある。別のアプリに移った時だけ打ち切る
        if (sidebarForegroundPackage == null && retryAfterBack()) return false
        if (sidebarForegroundPackage != CLAUDE_PACKAGE && !isSidebarTargetActive()) {
            sidebarDiag("skipped (disabled or target not foreground)")
            return false
        }
        val ownedNodes = mutableListOf<AccessibilityNodeInfo>()
        try {
            val root = windows.firstOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
            }?.root ?: rootInActiveWindow
            if (root == null) {
                if (retryAfterBack()) return false
                sidebarDiag("skipped (target window unavailable)")
                return false
            }
            ownedNodes.add(root)
            if (root.packageName?.toString() != sidebarForegroundPackage) {
                sidebarDiag("skipped (target window changed)")
                return false
            }
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
            val keywords = listOf("sidebar", "menu", "drawer", "navigation", "chats", "history",
                "サイドバー", "メニュー", "チャット", "履歴")
            fun rect(node: AccessibilityNodeInfo) = Rect().also { node.getBoundsInScreen(it) }
            fun inTop(node: AccessibilityNodeInfo): Boolean {
                val r = rect(node)
                return node.isVisibleToUser && node.isEnabled && !r.isEmpty
                    && r.centerY() >= 0 && r.centerY() < dm.heightPixels * 0.2f
            }
            fun inLeft(node: AccessibilityNodeInfo): Boolean {
                val r = rect(node)
                return inTop(node) && r.centerX() >= 0 && r.centerX() < dm.widthPixels / 2
            }
            fun label(value: CharSequence?): String = value?.toString()
                ?.replace('\n', ' ')?.replace('\r', ' ') ?: ""
            fun describe(node: AccessibilityNodeInfo): String =
                "desc=${label(node.contentDescription)} text=${label(node.text)} id=${label(node.viewIdResourceName)} rect=${rect(node)}"
            val topClickables = mutableListOf<AccessibilityNodeInfo>()
            val named = linkedMapOf<AccessibilityNodeInfo, String>()
            val drawerLabels = mutableSetOf<String>()
            var closeMenuVisible = false
            val labelSeen = mutableListOf<String>()
            val labelPos = mutableListOf<Rect>()
            val navLabels = mutableSetOf<String>()
            lastNavLabels = navLabels
            fun walk(node: AccessibilityNodeInfo, ancestors: List<AccessibilityNodeInfo>, depth: Int) {
                if (depth > 60) return
                val bounds = rect(node)
                if (node.isVisibleToUser && !bounds.isEmpty && bounds.left >= 0
                    && bounds.centerX() < dm.widthPixels * 0.65f
                    && bounds.centerY() in 0..dm.heightPixels) {
                    for (text in listOf(node.text, node.contentDescription)) {
                        val value = label(text).trim().lowercase(java.util.Locale.ROOT)
                        when (value) {
                            "チャット", "chats" -> { drawerLabels.add("chats"); labelPos.add(bounds); labelSeen.add("$value@$bounds") }
                            "プロジェクト", "projects" -> { drawerLabels.add("projects"); labelPos.add(bounds); labelSeen.add("$value@$bounds") }
                            "code", "コード" -> { drawerLabels.add("code"); labelPos.add(bounds); labelSeen.add("$value@$bounds") }
                            "メニューを閉じる", "close menu", "close sidebar", "close navigation menu",
                            "サイドバーを閉じる" -> { closeMenuVisible = true; labelSeen.add("$value@$bounds") }
                        }
                        if (value in NAV_DRAWER_WORDS) navLabels.add(value)
                    }
                }
                if (node.isClickable && inTop(node)) topClickables.add(node)
                if (inLeft(node) && listOf(node.contentDescription, node.text, node.viewIdResourceName)
                    .any { label -> label != null && keywords.any { label.contains(it, ignoreCase = true) } }) {
                    val target = (listOf(node) + ancestors.asReversed().take(5))
                        .firstOrNull { it.isClickable && inLeft(it) }
                    if (target != null) named[target] = describe(node)
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    ownedNodes.add(child)
                    walk(child, ancestors + node, depth + 1)
                }
            }
            walk(root, emptyList(), 0)
            // Require two distinct navigation entries, avoiding a matching word in chat text.
            // 2026-11-11 駿平さん「アプリアプデしてから Claude のスワイプきかない」: Claude アプリ 1.261109 で、
            // 一覧が閉じていても「チャット」「コード」などの文字が画面に出るようになり、毎回「もう開いている」と
            // 見なして何もしなかった。一覧が本当に開いていれば右へなぞり直すことは無いので、
            // 「開いている」と見て見送った直後（4秒以内）にまた右へなぞったら、見分けを信じずに開く。
            // 一覧の中の「チャット」「プロジェクト」「Code」は縦に並ぶ。横一列（画面の上や下のタブ）なら一覧ではない
            val stackedLabels = labelPos.any { a -> labelPos.any { b ->
                kotlin.math.abs(a.centerY() - b.centerY()) > 40
                    && kotlin.math.abs(a.left - b.left) < dm.widthPixels * 0.15f } }
            if (drawerLabels.size >= 2 && !stackedLabels && !closeMenuVisible) drawerLabels.clear()
            val now = android.os.SystemClock.uptimeMillis()
            val retrySwipe = !checkOnly && (afterBack > 0 || now - lastSidebarOpenSkip < 4000)
            if ((closeMenuVisible || drawerLabels.size >= 2) && !retrySwipe) {
                if (checkOnly) return true
                lastSidebarOpenSkip = now
                ShizukuSwipeLog.write(this, "sidebar already open; skipped labels=${labelSeen.take(6)}")
                return false
            }
            if (afterBack == 0 && retrySwipe && (closeMenuVisible || drawerLabels.size >= 2)) {
                lastSidebarOpenSkip = 0L
                ShizukuSwipeLog.write(this, "sidebar looked open but swiped again; opening anyway labels=${labelSeen.take(6)}")
            }
            if (checkOnly) return false
            val menuWords = listOf("メニュー", "menu", "sidebar", "サイドバー", "drawer", "navigation")
            val orderedNamed = named.keys.sortedWith(compareBy({ rect(it).left }, { rect(it).top }))
                // 「戻る」の後は、メニューを開くボタンだけを押す（「チャット」などの別のボタンや「閉じる」は押さない）
                .filter { c -> afterBack == 0 || (menuWords.any { (named[c] ?: "").contains(it, ignoreCase = true) }
                    && listOf("閉じる", "close").none { (named[c] ?: "").contains(it, ignoreCase = true) }) }
            for (candidate in orderedNamed) {
                sidebarDiag("candidate named ${describe(candidate)} matched=${named[candidate]}")
                val clicked = try { candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    catch (_: Exception) { false }
                sidebarDiag("ACTION_CLICK named accepted=$clicked")
                if (clicked) {
                    if (afterBack > 0) {
                        navLabelsBeforeMenu = navLabels.toSet()
                        val pressedAt = android.os.SystemClock.uptimeMillis()
                        sidebarDiag("after back: menu pressed on try $afterBack +${pressedAt - sidebarBackAt}ms after back")
                        sidebarChainAlive = true
                        releaseFreezeWhenMenuOpen(pressedAt)
                    }
                    return true
                }
            }
            if (afterBack > 0) {
                // 「戻る」を押した後は、メニューのボタンが出るまで探し直す。他の物は押さない
                if (!retryAfterBack()) sidebarDiag("after back: menu button not found; gave up")
                return false
            }
            if (named.isEmpty()) {
                sidebarDiag("no named candidate; top clickables=${topClickables.size}")
                topClickables.forEach { sidebarDiag("top ${describe(it)}") }
            }
            // Small unlabelled toolbar controls near the physical left edge only.
            val positional = topClickables.filter {
                val r = rect(it)
                inLeft(it) && r.left >= 0 && r.left < dm.widthPixels * 0.25f
                    && r.width() < dm.widthPixels * 0.25f && !named.containsKey(it)
            }.minWithOrNull(compareBy({ rect(it).left }, { rect(it).top }))
            if (positional != null) {
                sidebarDiag("candidate positional ${describe(positional)}")
                // 2026-11-12 駿平さん「履歴のあるチャットからスワイプすると CODE の画面が開いてしまう。
                // 3本線のメニューボタンを押したときの画面が開いてほしい」: Claude アプリ 1.261109 では、
                // 話した後の画面の左上は「戻る」でメニューのボタンが無い。「戻る」で一覧の画面に出た後、
                // そこにある「メニューを開く」を続けて押す。
                // 2026-11-13: その間の一覧（Code）を見せないため、今の画面を写した一枚をかぶせてから「戻る」を押し、
                // メニューが開いてから外す（freezeScreenThen）
                val backLabel = label(positional.contentDescription).trim().lowercase(java.util.Locale.ROOT)
                if (backLabel in setOf("戻る", "back", "navigate up", "上へ移動", "前に戻る")) {
                    @Suppress("DEPRECATION")
                    val backNode = AccessibilityNodeInfo.obtain(positional)
                    sidebarBusyUntil = android.os.SystemClock.uptimeMillis() + 2500
                    // メニューの後で左へなぞったら戻るスレッド（会話の画面の上の題名）を覚える
                    val scan = scanClaude(root, null)
                    returnTitle = scan.topTexts.firstOrNull()
                    returnArmedAt = android.os.SystemClock.uptimeMillis()
                    sidebarDiag("remember thread title='${returnTitle}' top=${scan.topTexts.take(4)}")
                    freezeScreenThen {
                        val clicked = try { backNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                            catch (_: Exception) { false }
                        sidebarDiag("ACTION_CLICK back accepted=$clicked; will press the menu button on the next screen")
                        if (clicked) {
                            sidebarBackAt = android.os.SystemClock.uptimeMillis()
                            handler.postDelayed({ openClaudeSidebar(afterBack = 1) }, 50)
                        } else {
                            sidebarBusyUntil = 0L
                            hideFreezeFrame(0)
                        }
                    }
                    return true
                }
                val clicked = try { positional.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    catch (_: Exception) { false }
                sidebarDiag("ACTION_CLICK positional accepted=$clicked")
                if (clicked) return true
            } else {
                sidebarDiag("no positional candidate")
            }
            val statusId = resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusHeight = if (statusId != 0) resources.getDimensionPixelSize(statusId)
                else (24 * dm.density).toInt()
            val x = 28 * dm.density
            val y = statusHeight + 28 * dm.density
            val dispatched = tapSidebarAt(x, y)
            sidebarDiag("fallback tap dispatched=$dispatched x=$x y=$y")
            return dispatched
        } catch (e: Exception) {
            sidebarDiag("failed ${e.javaClass.simpleName}")
            return false
        } finally {
            @Suppress("DEPRECATION")
            ownedNodes.forEach { it.recycle() }
        }
    }

    private fun tapSidebarAt(x: Float, y: Float): Boolean {
        // Our injected tap is observable too. It must not reset the panel's
        // completion animation as though the user had started a second gesture.
        sidebarTapInFlight = true
        return try {
            val path = android.graphics.Path().apply { moveTo(x, y) }
            val gesture = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60))
                .build()
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription) {
                    sidebarTapInFlight = false
                }
                override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription) {
                    sidebarTapInFlight = false
                }
            }, null)
            if (!accepted) sidebarTapInFlight = false
            accepted
        } catch (_: Exception) {
            sidebarTapInFlight = false
            false
        }
    }

    /**
     * 録音中の音量ダウン1回押しで取り消す（最優先）。
     * 非録音中・画面オン・ロック解除中・TabBridge 設定済みの時は：
     * - 音量＋（吐き出し）：スマホの自作ブラウザーの画面を PC Helium の新タブで開く
     * - 音量－（吸い込み）：PC Helium の最前面タブをスマホの自作ブラウザーで開く
     */
    override fun onKeyEvent(event: android.view.KeyEvent?): Boolean {
        val e = event ?: return false
        val code = e.keyCode
        if (code != android.view.KeyEvent.KEYCODE_VOLUME_DOWN &&
            code != android.view.KeyEvent.KEYCODE_VOLUME_UP
        ) {
            return false
        }
        val isDownKey = code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
        if (e.action == android.view.KeyEvent.ACTION_UP) {
            return if (isDownKey) {
                val eat = volDownEaten
                volDownEaten = false
                eat
            } else {
                val eat = volUpEaten
                volUpEaten = false
                eat
            }
        }
        if (e.action != android.view.KeyEvent.ACTION_DOWN) return false

        val recording = OverlayService.isRecordingNow
        if (isDownKey) {
            // 録音中は設定に関係なく「取り消し」専用
            if (recording || (volDownEaten && e.repeatCount > 0)) {
                if (e.repeatCount == 0) {
                    try {
                        startForegroundService(
                            Intent(this, OverlayService::class.java)
                                .setAction(OverlayService.ACTION_CANCEL)
                        )
                    } catch (_: Exception) {}
                }
                volDownEaten = true
                return true
            }
            if (!canTriggerTabBridge() || !TabBridge.shouldInterceptVolume(this)) return false
            if (e.repeatCount == 0) {
                TabBridge.pullFromPc(this)
            }
            volDownEaten = true
            return true
        }

        // 音量アップ（吐き出し）：自作ブラウザー本体（WebAPK・除外サイトは除く）の前面画面だけを PC Helium へ飛ばす
        if (recording) return false
        if (volUpEaten && e.repeatCount > 0) return true
        if (!canTriggerTabBridge() || !TabBridge.shouldInterceptVolume(this)) return false
        val root = findAppRoot()
        val isOwnBrowser = root?.packageName?.toString() == TabBridge.OWN_BROWSER_PKG
        if (!isOwnBrowser) return false
        val urlBarText = readOwnBrowserUrlBar(root)
        if (urlBarText != null && TabBridge.isExcludedPushUrl(urlBarText)) return false
        if (e.repeatCount == 0) {
            TabBridge.pushToPc(this, urlBarText, true)
        }
        volUpEaten = true
        return true
    }

    private fun canTriggerTabBridge(): Boolean {
        if (!TabBridge.isConfigured(this)) return false
        val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm != null && !pm.isInteractive) return false
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        if (km != null && km.isKeyguardLocked) return false
        val am = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        if (am != null && (am.mode == android.media.AudioManager.MODE_IN_CALL
                || am.mode == android.media.AudioManager.MODE_IN_COMMUNICATION
                || am.mode == android.media.AudioManager.MODE_RINGTONE)) return false
        return true
    }

    private fun readOwnBrowserUrlBar(root: AccessibilityNodeInfo?): String? {
        if (root == null) return null
        return try {
            val list = root.findAccessibilityNodeInfosByViewId("${TabBridge.OWN_BROWSER_PKG}:id/url_bar")
            list.firstOrNull()?.text?.toString()?.trim()?.ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    private var volDownEaten = false
    private var volUpEaten = false

    private val handler by lazy { android.os.Handler(mainLooper) }

    private var softKbSuppressGen = 0L
    private var softKbSuppressedByUs = false
    private val softKbRestoreRunnable = Runnable { restoreSoftKeyboardNow() }

    /**
     * キーボードが閉じている状態での音声挿入中は、フォーカスや貼り付けに伴う
     * ソフトキーボードの勝手な立ち上がりを OS 側で一時抑止し、送信ボタンの位置ズレを防ぐ。
     */
    private fun suppressSoftKeyboardForInsert(holdMs: Long = 2500L) {
        if (imeTop() > 0 && !softKbSuppressedByUs) return
        try {
            val ctrl = softKeyboardController
            if (!softKbSuppressedByUs) {
                if (ctrl.showMode != SHOW_MODE_AUTO) return
                if (!ctrl.setShowMode(SHOW_MODE_HIDDEN)) return
                softKbSuppressedByUs = true
                diag("softKb: hidden hold=${holdMs}ms")
            }
            softKbSuppressGen++
            handler.removeCallbacks(softKbRestoreRunnable)
            handler.postDelayed(softKbRestoreRunnable, holdMs)
        } catch (_: Exception) {}
    }

    private fun releaseSoftKeyboardAfter(delayMs: Long) {
        if (!softKbSuppressedByUs) return
        softKbSuppressGen++
        handler.removeCallbacks(softKbRestoreRunnable)
        handler.postDelayed(softKbRestoreRunnable, delayMs)
    }

    private fun restoreSoftKeyboardNow() {
        handler.removeCallbacks(softKbRestoreRunnable)
        if (!softKbSuppressedByUs) return
        softKbSuppressedByUs = false
        try {
            val ctrl = softKeyboardController
            if (ctrl.showMode == SHOW_MODE_HIDDEN) {
                ctrl.setShowMode(SHOW_MODE_AUTO)
                diag("softKb: restored auto")
            }
        } catch (_: Exception) {}
    }

    // ==================== 前面アプリの窓と入力欄 ====================

    /**
     * 前面アプリの窓の根。VIT 自身とキーボードの窓は除く。
     * rootInActiveWindow は、録音を止めるために VIT の帯・マイクに触った直後だと
     * VIT 自身を指すことがあり、入力欄を見失って何も入らない原因になっていた（2026-10-06）。
     */
    fun findAppRoot(): AccessibilityNodeInfo? {
        val own = packageName
        val ws = try { windows } catch (_: Exception) { null }
        try {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() != own) {
                val w = ws?.firstOrNull { it.id == active.windowId }
                // キーボードやシステムの窓が「アクティブ」なこともあるので、アプリの窓の時だけ採用
                if (w == null || w.type == AccessibilityWindowInfo.TYPE_APPLICATION) return active
            }
        } catch (_: Exception) {}
        if (ws == null) return null
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        for (w in ws) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val r = try { w.root } catch (_: Exception) { null } ?: continue
            if (r.packageName?.toString() == own) continue
            // 入力フォーカスを持つ窓 > アクティブな窓 > 手前の窓
            val score = (if (w.isFocused) 1_000_000 else 0) +
                (if (w.isActive) 100_000 else 0) + w.layer
            if (score > bestScore) { bestScore = score; best = r }
        }
        return best
    }

    /** 前面アプリで、今カーソルが入っている入力欄（高さ 0px・非表示ノードは除外） */
    fun findFocusedInput(): AccessibilityNodeInfo? {
        val own = packageName
        val f = try { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (_: Exception) { null }
        if (f != null && f.packageName?.toString() != own && isUsableInput(f)) return f
        val root = findAppRoot() ?: return null
        val g = try { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (_: Exception) { null }
        if (isUsableInput(g)) return g
        val a = try { root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) } catch (_: Exception) { null }
        if (isUsableInput(a)) return a
        return null
    }

    private fun isUsableInput(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || !looksLikeInput(node) || !node.isVisibleToUser) return false
        val r = Rect()
        node.getBoundsInScreen(r)
        return r.width() > 0 && r.height() > 0
    }

    /**
     * 文字を入れる先を決める。
     *  1) カーソルが入っている入力欄（AI チャット中はアドレスバーを除外）
     *  2) 録音前に触っていた入力欄（同じアプリの中だけ）
     *  3) 自動送信の対象アプリ（AIチャット等）なら、画面の一番下の入力欄を自分で選ぶ。
     *     チャットは入力欄が実質1つなので、タップしていなくても入れてよい（駿平 2026-10-06）。
     *     それ以外のアプリ（ブラウザ等）では勝手に検索欄へ入る事故があったので、選んだ欄にだけ入れる。
     */
    private fun findTargetInput(): AccessibilityNodeInfo? {
        val root = findAppRoot()
        val pkg = root?.packageName?.toString()
        val asApp = if (root != null) GeminiHost.appPackage(pkg, root) else pkg
        val isAutoTarget = Prefs.isAutoEnterApp(this, asApp)
        val isRecognizedWebChat = pkg in GeminiHost.BROWSERS && asApp != null && !asApp.equals(pkg, ignoreCase = true)

        val focused = findFocusedInput()
        if (focused != null && (!isRecognizedWebChat || !GeminiHost.isBrowserAddressBar(focused))) {
            return focused
        }
        recoverLastInput()?.let { return it }
        if (root == null) return null
        if (!isAutoTarget) {
            if (pkg != asApp || GeminiHost.isHost(pkg)) diag("insert: not target pkg=$pkg as=$asApp")
            return null
        }
        val n = bottomInput(root) ?: run {
            expandCollapsedBar(root, pkg)
            return null
        }
        if (pkg in GeminiHost.BROWSERS && !isRecognizedWebChat) {
            val br = Rect()
            n.getBoundsInScreen(br)
            if (br.centerY() < resources.displayMetrics.heightPixels / 2) {
                diag("insert: skip upper browser input pkg=$pkg rect=$br")
                return null
            }
        }
        diag("insert: picked composer by itself pkg=$pkg")
        return n
    }

    /** 畳まれた入力欄を開いた時刻。開いた後は欄が出るまで少し長く待つ */
    private var collapsedBarOpenedAt = 0L

    /**
     * Google アプリやブラウザー Web 版 AI モードの答えの画面で入力欄が「質問する」「追加の質問」等に畳まれている場合、
     * 帯を 1 回押して欄を開く。
     */
    private fun expandCollapsedBar(root: AccessibilityNodeInfo, pkg: String?) {
        if (android.os.SystemClock.uptimeMillis() - collapsedBarOpenedAt < 2500) return
        val bar = findById(root, GeminiHost.COLLAPSED_BARS)
            ?: (if (pkg in GeminiHost.BROWSERS) findCollapsedBarByLabel(root) else null)
            ?: run {
                diag("insert: no editable and no folded bar pkg=$pkg")
                return
            }
        val r = Rect()
        bar.getBoundsInScreen(r)
        if (r.isEmpty) return
        collapsedBarOpenedAt = android.os.SystemClock.uptimeMillis()
        var c: AccessibilityNodeInfo? = bar
        var depth = 0
        while (c != null && depth < 4 && !c.isClickable) { c = c.parent; depth++ }
        val clicked = c != null && c.isClickable && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (!clicked) tapAt(r.exactCenterX(), r.exactCenterY())
        diag("insert: opened collapsed bar click=$clicked pkg=$pkg")
    }

    private fun findCollapsedBarByLabel(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val screenH = resources.displayMetrics.heightPixels
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 1500) {
            val n = stack.removeLast()
            seen++
            if (n.isVisibleToUser && !n.isEditable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0 && r.centerY() >= screenH / 2) {
                    val text = buildString {
                        append(n.contentDescription?.toString() ?: "")
                        append(" ")
                        append(n.text?.toString() ?: "")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            append(" ")
                            append(n.hintText?.toString() ?: "")
                        }
                    }
                    if (GeminiHost.COLLAPSED_BAR_LABELS.any { text.contains(it, ignoreCase = true) }) {
                        return n
                    }
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return null
    }

    private fun findById(root: AccessibilityNodeInfo, ends: List<String>): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 3000) {
            val n = stack.removeLast()
            seen++
            val id = n.viewIdResourceName
            if (id != null && ends.any { id.endsWith(it) } && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return null
    }

    /** 画面に見えている入力欄のうち一番下のもの（チャットの入力欄） */
    private fun bottomInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestBottom = -1
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser && n.isEditable && !GeminiHost.isBrowserAddressBar(n)) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0 && r.bottom > bestBottom) {
                    bestBottom = r.bottom
                    best = n
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return best
    }

    // ==================== 挿入 ====================

    private fun pasteOrSetText(providedText: String?) {
        Log.d(TAG, "=== pasteOrSetText text=${providedText?.take(30)} ===")
        val text = providedText ?: getClipboardText()
        if (text.isNullOrEmpty()) {
            Log.d(TAG, "no text to paste")
            return
        }
        insertWithRetry(text, direct = providedText != null, attempt = 0, expectPkg = currentPackage())
    }

    /**
     * 入力欄が見つかるまで少し待ってやり直す。
     * 録音を止めた直後は窓の切り替えが落ち着いておらず、短い発話ほど書き起こしが速く返るので
     * 「まだ VIT の窓が前面」の瞬間に当たりやすかった（短いと入らない、の原因）。
     */
    private fun insertWithRetry(text: String, direct: Boolean, attempt: Int, expectPkg: String?) {
        if (attempt == 0) suppressSoftKeyboardForInsert(2500L)
        // 待っている間に別のアプリへ移ったら入れない（喋った時のアプリにだけ入れる）
        val nowPkg = currentPackage()
        if (expectPkg != null && nowPkg != null && !nowPkg.equals(expectPkg, ignoreCase = true)) {
            diag("insert: abort, app changed $expectPkg -> $nowPkg")
            releaseSoftKeyboardAfter(300L)
            return
        }
        val node = try { findTargetInput() } catch (_: Exception) { null }
        if (node == null) {
            val opening = android.os.SystemClock.uptimeMillis() - collapsedBarOpenedAt < 2500
            if (attempt < 6 || (opening && attempt < 16)) {
                handler.postDelayed({ insertWithRetry(text, direct, attempt + 1, expectPkg ?: nowPkg) }, 150)
                return
            }
            diag("insert: no input found pkg=${currentPackage()}")
            releaseSoftKeyboardAfter(400L)
            return
        }
        val nr = Rect()
        node.getBoundsInScreen(nr)
        Log.d(TAG, "node class=${node.className} pkg=${node.packageName} focused=${node.isFocused} editable=${node.isEditable} bounds=$nr")
        val pkg = node.packageName?.toString()
        val before = snapshotClickables(findAppRoot())
        val existing = currentText(node)

        // ブラウザー Web 入力欄は SET_TEXT を無視することが多いためクリップボード貼り付けを使い、必ず着地検証・段階復旧する
        val preferClipboard = pkg in GeminiHost.BROWSERS && !GeminiHost.isBrowserAddressBar(node)
        if (preferClipboard) {
            insertIntoBrowserWithVerify(node, text, existing, before, pkg)
            return
        }
        if (direct && setTextOnNode(node, existing, text)) {
            // SET_TEXT が true を返しても反映しないアプリがあるので、入ったか確かめてから次へ
            handler.postDelayed({
                if (textLanded(node, existing, text)) {
                    diag("insert: set_text ok pkg=$pkg len=${text.length}")
                    maybeSendEnter(node, text, before)
                } else if (pasteViaClipboard(node, text)) {
                    diag("insert: set_text ignored, pasted pkg=$pkg")
                    maybeSendEnter(node, text, before)
                } else {
                    diag("insert: failed after set_text pkg=$pkg")
                    releaseSoftKeyboardAfter(400L)
                }
            }, 60)  // 送信までを短く（2026-11-03）。入っていなければ貼り付けでやり直す
            return
        }

        // SET_TEXT を受け付けない入力欄がある（Brave の検索欄など・2026-08-14）。
        // その時だけクリップボード経由で貼り、直後に元の内容へ戻す。
        if (pasteViaClipboard(node, text)) {
            diag("insert: pasted pkg=$pkg")
            maybeSendEnter(node, text, before)
            return
        }
        diag("insert: failed on ${node.className} pkg=$pkg")
        releaseSoftKeyboardAfter(400L)
    }

    /** ブラウザー Web 入力欄へ貼り付け、遅延反映もポーリングで確認しつつ二重貼り付け無しで最大 4 段階復旧する */
    private fun insertIntoBrowserWithVerify(
        initialNode: AccessibilityNodeInfo,
        text: String,
        existing: String,
        before: List<SendButtonMatcher.BeforeSpot>,
        pkg: String?
    ) {
        suppressSoftKeyboardForInsert(3500L)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val rawBackup = try { cm?.primaryClip } catch (_: Exception) { null }
        val backup = if (rawBackup?.description?.label?.toString() == TEMP_PASTE_LABEL) null else rawBackup
        val gen = ++pasteClipGen
        scheduleClipRestore(backup, gen, 5000L)

        var anyAccepted = false
        var finished = false
        var lastNode = initialNode

        fun resolveBrowserInput(fallback: AccessibilityNodeInfo): AccessibilityNodeInfo {
            val f = findFocusedInput()
            if (f != null && !GeminiHost.isBrowserAddressBar(f)) return f
            val r = findAppRoot()
            if (r != null) bottomInput(r)?.let { return it }
            return refreshed(fallback)
        }

        fun findLandedNode(): AccessibilityNodeInfo? {
            val current = resolveBrowserInput(lastNode)
            if (hasTextLandedStrict(current, existing, text)) return refreshed(current)
            if (current !== lastNode && hasTextLandedStrict(lastNode, existing, text)) return refreshed(lastNode)
            return null
        }

        fun attemptPaste(target: AccessibilityNodeInfo): Boolean {
            if (cm == null) return false
            return try {
                markSelfClipWrite(1000L)
                cm.setPrimaryClip(createTempPasteClip(text))
                if (!target.isFocused) {
                    target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }
                var ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (!ok) {
                    Thread.sleep(60)
                    ok = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }
                if (ok) anyAccepted = true
                Log.d(TAG, "clipboard paste ok=$ok (browser)")
                ok
            } catch (_: Exception) { false }
        }

        fun finishSuccess(target: AccessibilityNodeInfo, stage: String) {
            if (finished) return
            finished = true
            scheduleClipRestore(backup, gen, 150L)
            diag("insert: pasted pkg=$pkg stage=$stage len=${text.length}")
            maybeSendEnter(target, text, before)
        }

        fun appChangedAbort(): Boolean {
            if (finished) return true
            val now = currentPackage()
            if (pkg != null && now != null && !now.equals(pkg, ignoreCase = true)) {
                finished = true
                scheduleClipRestore(backup, gen, 30L)
                diag("insert: abort paste app changed $pkg -> $now")
                return true
            }
            return false
        }

        fun pollLanded(
            delaysMs: List<Long>,
            idx: Int,
            onLanded: (AccessibilityNodeInfo) -> Unit,
            onNotLanded: () -> Unit
        ) {
            if (idx >= delaysMs.size) {
                onNotLanded()
                return
            }
            handler.postDelayed({
                if (appChangedAbort()) return@postDelayed
                findLandedNode()?.let { hit ->
                    onLanded(hit)
                    return@postDelayed
                }
                pollLanded(delaysMs, idx + 1, onLanded, onNotLanded)
            }, delaysMs[idx])
        }

        fun runStage3() {
            findLandedNode()?.let { finishSuccess(it, "2-late"); return }
            diag("insert: paste retry stage=3 pkg=$pkg")
            lastNode = resolveBrowserInput(lastNode)
            val stOk = setTextOnNode(lastNode, currentText(lastNode), text)
            if (stOk) anyAccepted = true
            handler.postDelayed({
                if (appChangedAbort()) return@postDelayed
                findLandedNode()?.let { finishSuccess(it, "3"); return@postDelayed }
                val checkNode = refreshed(lastNode)
                if (checkNode.text == null && anyAccepted) {
                    finishSuccess(checkNode, "3-opaque")
                } else {
                    finished = true
                    scheduleClipRestore(backup, gen, 30L)
                    releaseSoftKeyboardAfter(600L)
                    diag("insert: failed to land pkg=$pkg")
                }
            }, 140)
        }

        fun runStage2() {
            findLandedNode()?.let { finishSuccess(it, "1-late"); return }
            diag("insert: paste retry stage=2 pkg=$pkg")
            lastNode = resolveBrowserInput(lastNode)
            val tapRect = Rect()
            lastNode.getBoundsInScreen(tapRect)
            if (tapRect.width() > 0 && tapRect.height() > 0) {
                tapAt(tapRect.exactCenterX(), tapRect.exactCenterY())
            } else {
                lastNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            handler.postDelayed({
                if (appChangedAbort()) return@postDelayed
                findLandedNode()?.let { finishSuccess(it, "1-late"); return@postDelayed }
                lastNode = resolveBrowserInput(lastNode)
                val ok2 = attemptPaste(lastNode)
                val delays = if (ok2) listOf(100L, 140L, 200L) else listOf(80L)
                pollLanded(delays, 0, { finishSuccess(it, "2") }, { runStage3() })
            }, 240)
        }

        fun runStage1() {
            findLandedNode()?.let { finishSuccess(it, "0-late"); return }
            diag("insert: paste retry stage=1 pkg=$pkg")
            lastNode = resolveBrowserInput(lastNode)
            lastNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            lastNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            handler.postDelayed({
                if (appChangedAbort()) return@postDelayed
                findLandedNode()?.let { finishSuccess(it, "0-late"); return@postDelayed }
                lastNode = resolveBrowserInput(lastNode)
                val ok1 = attemptPaste(lastNode)
                val delays = if (ok1) listOf(100L, 140L, 200L) else listOf(80L)
                pollLanded(delays, 0, { finishSuccess(it, "1") }, { runStage2() })
            }, 160)
        }

        // Stage 0: 未フォーカスなら SHOW_MODE_HIDDEN 下でクリック＋フォーカス初期化後に貼付け（WebUI 送信ボタン活性漏れ防止）
        fun startStage0() {
            val ok0 = attemptPaste(lastNode)
            val delays0 = if (ok0) listOf(35L, 55L, 85L, 120L, 180L) else listOf(60L)
            pollLanded(delays0, 0, { finishSuccess(it, "0") }, { runStage1() })
        }

        if (!lastNode.isFocused) {
            lastNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            lastNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            handler.postDelayed({
                if (appChangedAbort()) return@postDelayed
                lastNode = resolveBrowserInput(lastNode)
                startStage0()
            }, 75)
        } else {
            startStage0()
        }
    }

    private fun scheduleClipRestore(backup: android.content.ClipData?, gen: Long, delayMs: Long) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        handler.postDelayed({
            if (gen != pasteClipGen) return@postDelayed
            try {
                markSelfClipWrite(1000L)
                val restored = if (backup == null) buildRestoredImageClip() else null
                if (backup != null) {
                    cm.setPrimaryClip(backup)
                } else if (restored != null) {
                    cm.setPrimaryClip(restored)
                    Log.d(TAG, "restored remembered image clip after paste")
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                }
            } catch (_: Exception) {}
        }, delayMs)
    }

    private fun normalizeSpaces(s: String): String = s.trim().replace(Regex("\\s+"), " ")

    private fun hasTextLandedStrict(node: AccessibilityNodeInfo, existing: String, text: String): Boolean {
        val probe = normalizeSpaces(text).take(10)
        val n = refreshed(node)
        val actual = normalizeSpaces(currentText(n))
        if (actual.isEmpty()) return false
        val oldNorm = normalizeSpaces(existing)
        return actual != oldNorm && (probe.isEmpty() || actual.contains(probe))
    }

    /** 入力欄の今の中身。何も無い時にヒント文（「メッセージ」等）を返すアプリがあるので除く */
    private fun currentText(node: AccessibilityNodeInfo): String {
        val t = node.text?.toString() ?: return ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (node.isShowingHintText) return ""
            val hint = node.hintText?.toString()
            if (!hint.isNullOrEmpty() && t == hint) return ""
        }
        return t
    }

    private fun textLanded(node: AccessibilityNodeInfo, existing: String, text: String): Boolean {
        val probe = text.trim().take(12)
        if (probe.isEmpty()) return true
        val n = refreshed(node)
        val now = n.text?.toString()
        // 中身を読ませないアプリ（null）は確かめようがないので入ったとみなす
        if (now == null) return true
        // 元から同じ言葉が入っていた時に「入った」と誤判定しないよう、前後で変わったかも見る
        return now != existing && now.contains(probe)
    }

    /** 挿入した入力欄そのものを読み直す。画面が作り直されて消えていた時だけ、今の入力欄で代用する */
    private fun refreshed(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        val alive = try { node.refresh() } catch (_: Exception) { false }
        if (alive) return node
        return findFocusedInput() ?: node
    }

    /** クリップボードに一時的に置いて ACTION_PASTE で貼る。終わったら元に戻すか画像保持／完全消去する */
    private fun pasteViaClipboard(node: AccessibilityNodeInfo, text: String): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val rawBackup = try { cm.primaryClip } catch (_: Exception) { null }
        val backup = if (rawBackup?.description?.label?.toString() == TEMP_PASTE_LABEL) null else rawBackup
        val gen = ++pasteClipGen
        return try {
            markSelfClipWrite(1000L)
            cm.setPrimaryClip(createTempPasteClip(text))
            if (!node.isFocused) {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            var ok = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (!ok) {
                Thread.sleep(80)
                ok = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
            Log.d(TAG, "clipboard paste ok=$ok")
            scheduleClipRestore(backup, gen, 300L)
            ok
        } catch (_: Exception) {
            false
        }
    }

    /** 既存テキストの後ろに追記する形で入力欄へ書き込む */
    private fun setTextOnNode(node: AccessibilityNodeInfo, existing: String, text: String): Boolean {
        val combined = if (existing.isEmpty()) text else "$existing$text"
        val bundle = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                combined
            )
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
        Log.d(TAG, "ACTION_SET_TEXT result=$ok len=${combined.length}")
        return ok
    }

    // ==================== 自動送信 ====================

    /**
     * 押せる要素の名前（id・説明・種類）と状態。挿入の前後で比べて「文字が入って出てきた／押せるようになったボタン」を探す。
     * 位置で比べないのは、キーボードが開いたり入力欄が伸びたりすると全部の位置がずれて誤判定するため。
     */
    private data class SendHit(
        val key: String,
        val rect: Rect?,
        val isBrowser: Boolean,
        val viaActionClick: Boolean = false,
        val hadStopBeforeSend: Boolean = false,
        val hadSendLabel: Boolean = true,
        val reason: SendButtonMatcher.PickReason = SendButtonMatcher.PickReason.BY_LABEL
    )

    private enum class RetapOutcome { RETAPPED, WAIT_COOLDOWN, ABORT_AVOID_CANCEL, GONE }

    private data class RetapResult(
        val outcome: RetapOutcome,
        val tappedRect: Rect? = null,
        val tappedAtMs: Long = 0L
    )

    private fun spotKey(n: AccessibilityNodeInfo): String =
        "${n.viewIdResourceName}|${n.contentDescription}|${n.className}"

    private fun nodeLabel(n: AccessibilityNodeInfo): String = buildString {
        append(n.contentDescription?.toString() ?: "")
        append(" ")
        append(n.text?.toString() ?: "")
        append(" ")
        append(n.viewIdResourceName?.substringAfterLast('/') ?: "")
    }

    private fun hasAnyVisibleLabel(n: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (!n.contentDescription.isNullOrBlank() || !n.text.isNullOrBlank() || !n.viewIdResourceName.isNullOrBlank()) {
            return true
        }
        if (depth >= 2) return false
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (hasAnyVisibleLabel(c, depth + 1)) return true
        }
        return false
    }

    private fun snapshotClickables(root: AccessibilityNodeInfo?): List<SendButtonMatcher.BeforeSpot> {
        if (root == null) return emptyList()
        val out = mutableListOf<SendButtonMatcher.BeforeSpot>()
        val minBottom = resources.displayMetrics.heightPixels / 4
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        try {
            while (stack.isNotEmpty() && seen < 1200) {
                val n = stack.removeLast()
                seen++
                if (n.isClickable && n.isVisibleToUser) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0 && r.bottom >= minBottom) {
                        out.add(
                            SendButtonMatcher.BeforeSpot(
                                key = spotKey(n),
                                bounds = SendButtonMatcher.Box(r.left, r.top, r.right, r.bottom),
                                enabled = n.isEnabled,
                                hasLabel = hasAnyVisibleLabel(n)
                            )
                        )
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun resolveTargetApp(pkg: String?, node: AccessibilityNodeInfo): String? {
        val root = findAppRoot()
        val direct = GeminiHost.appPackage(pkg, node, root)
        if (direct != null && !direct.equals(pkg, ignoreCase = true)) return direct
        val focused = findFocusedInput()?.takeIf { !GeminiHost.isBrowserAddressBar(it) }
        if (focused != null) {
            val fromFocused = GeminiHost.appPackage(pkg, focused, root)
            if (fromFocused != null && !fromFocused.equals(pkg, ignoreCase = true)) return fromFocused
        }
        return direct
    }

    /**
     * 対象アプリなら挿入後に送信ボタンを押して送信まで済ませる。
     * 「押せた」ではなく「入力欄から文字が消えた」を成功とみなす。
     * 以前は1回目（250ms）で送信ボタンがまだ出ていないと、IME_ENTER が true を返すだけで
     * 送られず、そこで打ち切っていた。Claude で空振りしていたのはこれ（2026-10-06）。
     */
    private fun maybeSendEnter(
        node: AccessibilityNodeInfo,
        inserted: String,
        before: List<SendButtonMatcher.BeforeSpot>,
        resolveRetry: Int = 0,
        sessionId: Int = -1
    ) {
        val pkg = node.packageName?.toString() ?: currentPackage()
        if (GeminiHost.isBrowserAddressBar(node)) {
            diag("auto enter: skip (address bar) pkg=$pkg")
            releaseSoftKeyboardAfter(600L)
            return
        }
        val session = if (sessionId >= 0) sessionId else ++autoEnterSession
        if (session != autoEnterSession) return
        val asApp = resolveTargetApp(pkg, node)
        if (debugDryRun) {
            // 試験用（debug ビルドだけ）: 送らずに、送る対象と判定したかだけ残して入力欄を空に戻す
            debugDryRun = false
            diag("dry-run: target=${Prefs.isAutoEnter(this, asApp)} pkg=$pkg as=$asApp")
            releaseSoftKeyboardAfter(600L)
            handler.postDelayed({
                val b = android.os.Bundle()
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                refreshed(node).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
            }, 300)
            return
        }
        if (!Prefs.isAutoEnter(this, asApp)) {
            // ブラウザー内 WebAPK（Antigravity 等）は貼り付け直後に複数行へ広がる途中で
            // 画面判定が一時的に外れることがあるため、短時間だけ再判定してから諦める。
            val retryDelays = listOf(80L, 160L, 260L)
            if (Prefs.isAutoEnterEnabled(this) && pkg in GeminiHost.BROWSERS && resolveRetry < retryDelays.size) {
                suppressSoftKeyboardForInsert(3500L)
                val waitMs = retryDelays[resolveRetry]
                diag("resolve target retry=$resolveRetry pkg=$pkg wait=${waitMs}ms")
                handler.postDelayed({
                    if (session != autoEnterSession) return@postDelayed
                    val nowPkg = currentPackage()
                    if (nowPkg != null && !nowPkg.equals(pkg, ignoreCase = true)) {
                        diag("resolve target abort: app changed $pkg -> $nowPkg")
                        releaseSoftKeyboardAfter(300L)
                        return@postDelayed
                    }
                    maybeSendEnter(refreshed(node), inserted, before, resolveRetry + 1, session)
                }, waitMs)
                return
            }
            diag("skip (not target) pkg=$pkg as=$asApp retry=$resolveRetry")
            releaseSoftKeyboardAfter(700L)
            return
        }
        suppressSoftKeyboardForInsert(3500L)
        val probe = inserted.trim().take(12)
        // 1回目を即座に試す（実タップ優先で ~25ms で送信。押せなければ後続で安全確認・復旧）
        val delays = listOf(25L, 120L, 280L, 550L, 950L, 1500L, 2400L)
        var acted = false
        var pressedKey: String? = null
        var lastTapAtMs = 0L
        var lastTapRect: Rect? = null
        var retapCount = 0
        var actedIsBrowser = false
        var actedViaClickOnly = false
        var actedHadSendLabel = true
        var triedFallbackClick = false
        var hadStopBeforeSend = false
        var nudgedDisabledComposer = false
        var recoveredAfterGone = false
        var sentHandled = false
        var disabledWaitStartedMs = 0L
        val isAntigravity = asApp == GeminiHost.ANTIGRAVITY

        fun startDisabledPoll(elapsed: Long) {
            if (sentHandled || session != autoEnterSession) return
            val nowPkg = currentPackage()
            if (nowPkg != null && !nowPkg.equals(pkg, ignoreCase = true)) {
                diag("disabled-wait abort: app changed $pkg -> $nowPkg")
                releaseSoftKeyboardAfter(300L)
                return
            }
            if (probe.isNotEmpty() && inputTextState(node, probe) == InputState.CLEARED) {
                diag("disabled-wait stopped (input cleared) pkg=$pkg")
                releaseSoftKeyboardAfter(600L)
                return
            }
            val hit = trySend(node, before, 99, last = false)
            if (hit != null) {
                diag("disabled-wait send enabled after ${elapsed}ms pkg=$pkg")
                acted = true
                pressedKey = hit.key.ifEmpty { null }
                lastTapAtMs = android.os.SystemClock.uptimeMillis()
                lastTapRect = hit.rect?.let { Rect(it) }
                actedIsBrowser = hit.isBrowser
                actedViaClickOnly = hit.viaActionClick
                actedHadSendLabel = hit.hadSendLabel
                hadStopBeforeSend = hit.hadStopBeforeSend
                // 送信後の完了確認を続けて行う
                val postDelays = listOf(150L, 450L, 950L, 1600L)
                for ((pi, pd) in postDelays.withIndex()) {
                    handler.postDelayed({
                        if (sentHandled || session != autoEnterSession) return@postDelayed
                        val pPkg = currentPackage()
                        if (pPkg != null && !pPkg.equals(pkg, ignoreCase = true)) return@postDelayed
                        if (probe.isNotEmpty() && inputTextState(node, probe) == InputState.CLEARED) {
                            sentHandled = true
                            diag("disabled-wait sent (input cleared) pkg=$pkg")
                            if (isAntigravity) scheduleAntigravityPostSubmitGuard(node, inserted, pkg, session)
                            else autoEnterSession++
                            releaseSoftKeyboardAfter(600L)
                            return@postDelayed
                        }
                        if (pi == postDelays.lastIndex) {
                            diag("disabled-wait post-send unconfirmed pkg=$pkg")
                            releaseSoftKeyboardAfter(600L)
                        }
                    }, pd)
                }
                return
            }
            val root = findAppRoot()
            val inputBox = resolveInputBox(root, node)
            if (!hasDisabledSendButton(root, inputBox) || elapsed >= 10_000L) {
                diag("disabled-wait gave up after ${elapsed}ms pkg=$pkg")
                releaseSoftKeyboardAfter(600L)
                return
            }
            suppressSoftKeyboardForInsert(1500L)
            handler.postDelayed({ startDisabledPoll(elapsed + 400L) }, 400L)
        }

        for ((i, d) in delays.withIndex()) {
            handler.postDelayed({
                if (sentHandled || session != autoEnterSession) return@postDelayed
                // 待っている間に別のアプリへ移ったら、移った先のボタンは押さない
                val nowPkg = currentPackage()
                if (nowPkg != null && !nowPkg.equals(pkg, ignoreCase = true)) {
                    diag("attempt=$i abort: app changed $pkg -> $nowPkg")
                    autoEnterSession++
                    releaseSoftKeyboardAfter(300L)
                    return@postDelayed
                }
                if (acted && probe.isNotEmpty() && inputTextState(node, probe) == InputState.CLEARED) {
                    sentHandled = true
                    diag("attempt=$i sent (input cleared) pkg=$pkg")
                    if (isAntigravity) {
                        scheduleAntigravityPostSubmitGuard(node, inserted, pkg, session)
                    } else {
                        autoEnterSession++
                    }
                    releaseSoftKeyboardAfter(600L)
                    return@postDelayed
                }
                if (i == delays.lastIndex) {
                    val root = findAppRoot()
                    val inputBox = resolveInputBox(root, node)
                    // スレッド読み込み中で送信ボタンが enabled=false のままの時は最大 10 秒まで待機して自動送信する
                    if (!acted && hasDisabledSendButton(root, inputBox) &&
                        (probe.isEmpty() || inputTextState(node, probe) != InputState.CLEARED)
                    ) {
                        diag("attempt=$i send button still disabled; extending wait up to 10s pkg=$pkg")
                        disabledWaitStartedMs = android.os.SystemClock.uptimeMillis()
                        suppressSoftKeyboardForInsert(2500L)
                        handler.postDelayed({ startDisabledPoll(400L) }, 400L)
                        return@postDelayed
                    }
                    // 最後は確認だけ
                    diag("attempt=$i gave up pkg=$pkg")
                    releaseSoftKeyboardAfter(600L)
                    return@postDelayed
                }
                if (acted) {
                    val root = findAppRoot()
                    val inputBox = resolveInputBox(root, node)
                    // 送信前から既に停止/キャンセルボタンが出ていた場合（生成中の2・3連投）は
                    // ボタン存在だけでは送信成功と誤認せず、入力欄の消去または安全な再クリックを待つ
                    if (!hadStopBeforeSend && hasNearbyStopOrCancelButton(root, inputBox)) {
                        sentHandled = true
                        diag("attempt=$i sent (stop/cancel button appeared) pkg=$pkg")
                        if (isAntigravity) {
                            scheduleAntigravityPostSubmitGuard(node, inserted, pkg, session)
                        } else {
                            autoEnterSession++
                        }
                        releaseSoftKeyboardAfter(600L)
                        return@postDelayed
                    }
                    // 一度押しても文字が残っている＝クリック反映待ち、またはクリック無視/キーボード変動による空振り。
                    val key = pressedKey ?: run {
                        autoEnterSession++
                        releaseSoftKeyboardAfter(600L)
                        return@postDelayed
                    }
                    if (actedIsBrowser && actedViaClickOnly) {
                        val elapsed = android.os.SystemClock.uptimeMillis() - lastTapAtMs
                        if (elapsed < 750L) {
                            diag("attempt=$i wait after node click elapsed=${elapsed}ms")
                            return@postDelayed
                        }
                        val esc = escalateClickToGesture(key, i, root, lastTapRect)
                        when (esc.outcome) {
                            RetapOutcome.RETAPPED -> {
                                actedViaClickOnly = false
                                lastTapAtMs = esc.tappedAtMs
                                lastTapRect = esc.tappedRect
                            }
                            RetapOutcome.WAIT_COOLDOWN, RetapOutcome.GONE -> Unit
                            RetapOutcome.ABORT_AVOID_CANCEL -> {
                                autoEnterSession++
                                releaseSoftKeyboardAfter(600L)
                                return@postDelayed
                            }
                        }
                        return@postDelayed
                    }
                    val retap = retapSame(
                        key = key,
                        attempt = i,
                        isBrowser = actedIsBrowser,
                        lastTapAtMs = lastTapAtMs,
                        lastTapRect = lastTapRect,
                        retapCount = retapCount,
                        root = root
                    )
                    when (retap.outcome) {
                        RetapOutcome.RETAPPED -> {
                            retapCount++
                            lastTapAtMs = retap.tappedAtMs
                            lastTapRect = retap.tappedRect
                        }
                        RetapOutcome.WAIT_COOLDOWN -> Unit
                        RetapOutcome.GONE -> {
                            // ネイティブアプリで押したボタンが画面から消えたのに文字が残っている場合のみ、1回だけ送信ボタンを再探索する
                            if (!actedIsBrowser && !recoveredAfterGone &&
                                probe.isNotEmpty() && inputTextState(node, probe) == InputState.STILL_HAS &&
                                !hasNearbyStopOrCancelButton(root, inputBox)
                            ) {
                                val reFocus = findFocusedInput()?.takeIf { !GeminiHost.isBrowserAddressBar(it) } ?: refreshed(node)
                                val found = findSendButton(root, reFocus, before, allowGuess = false, allowAppearedUnlabelled = true)
                                if (found != null) {
                                    val (newBtn, newReason) = found
                                    val nr = Rect()
                                    newBtn.getBoundsInScreen(nr)
                                    val ime = imeTop()
                                    if (!nr.isEmpty && (ime <= 0 || nr.centerY() < ime)) {
                                        recoveredAfterGone = true
                                        val tapX = nr.left + nr.width() * 0.60f
                                        val tapY = nr.top + nr.height() * 0.62f
                                        val ok = tapAt(tapX, tapY)
                                        diag("attempt=$i recover after gone reason=$newReason tap=$ok rect=$nr desc=${newBtn.contentDescription} text=${newBtn.text}")
                                        if (ok) {
                                            pressedKey = spotKey(newBtn).ifEmpty { null }
                                            lastTapAtMs = android.os.SystemClock.uptimeMillis()
                                            lastTapRect = Rect(nr)
                                            hadStopBeforeSend = hasNearbyStopOrCancelButton(root, inputBox)
                                        }
                                    }
                                }
                            }
                        }
                        RetapOutcome.ABORT_AVOID_CANCEL -> {
                            if (actedIsBrowser && !actedViaClickOnly && !triedFallbackClick) {
                                val elapsed = android.os.SystemClock.uptimeMillis() - lastTapAtMs
                                if (elapsed < 600L) {
                                    diag("attempt=$i wait before fallback node click elapsed=${elapsed}ms")
                                    return@postDelayed
                                }
                                val stillHas = probe.isEmpty() || inputTextState(node, probe) == InputState.STILL_HAS
                                val hasStopNow = !hadStopBeforeSend && hasNearbyStopOrCancelButton(root, inputBox)
                                if (fallbackNodeClick(
                                        key = key,
                                        attempt = i,
                                        root = root,
                                        prevRect = lastTapRect,
                                        initialHadSendLabel = actedHadSendLabel,
                                        hasNearbyStopOrCancel = hasStopNow,
                                        inputStillHasText = stillHas
                                    )
                                ) {
                                    triedFallbackClick = true
                                    return@postDelayed
                                }
                            }
                            autoEnterSession++
                            releaseSoftKeyboardAfter(600L)
                            return@postDelayed
                        }
                    }
                    return@postDelayed
                }
                val hit = trySend(node, before, i, last = i == delays.lastIndex - 1)
                if (hit != null) {
                    acted = true
                    pressedKey = hit.key.ifEmpty { null }
                    lastTapAtMs = android.os.SystemClock.uptimeMillis()
                    lastTapRect = hit.rect?.let { Rect(it) }
                    actedIsBrowser = hit.isBrowser
                    actedViaClickOnly = hit.viaActionClick
                    actedHadSendLabel = hit.hadSendLabel
                    hadStopBeforeSend = hit.hadStopBeforeSend
                } else if (!nudgedDisabledComposer && i >= 2) {
                    val root = findAppRoot()
                    val inputBox = resolveInputBox(root, node)
                    if (hasDisabledSendButton(root, inputBox)) {
                        nudgedDisabledComposer = true
                        val target = refreshed(node)
                        suppressSoftKeyboardForInsert(2000L)
                        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        diag("attempt=$i nudged composer for disabled send button")
                    }
                }
            }, d)
        }
    }

    private var autoEnterSession = 0
    private var debugDryRun = false

    private enum class InputState { STILL_HAS, CLEARED, UNKNOWN }

    /** 入力欄の現在テキストを取得する。ノードが一時的に null なら画面最下部の入力欄から読み直す。 */
    private fun currentComposerText(fallback: AccessibilityNodeInfo): String? {
        val n = refreshed(fallback)
        n.text?.toString()?.let { return it }
        val root = findAppRoot() ?: return null
        return bottomInput(root)?.text?.toString()
    }

    /** 入力欄にまだ挿入した文字が残っているか。null（遷移中/再描画中）を誤って「消去済み」と判定しない。 */
    private fun inputTextState(fallback: AccessibilityNodeInfo, probe: String): InputState {
        val txt = currentComposerText(fallback) ?: return InputState.UNKNOWN
        val normProbe = normalizeSpaces(probe)
        if (normProbe.isEmpty()) return InputState.CLEARED
        return if (normalizeSpaces(txt).contains(normProbe)) InputState.STILL_HAS else InputState.CLEARED
    }

    /** 入力欄の近傍に「送信」ラベルはあるが enabled=false のボタンが出ているか（読み込み中・未活性判定） */
    private fun hasDisabledSendButton(
        root: AccessibilityNodeInfo?,
        inputBounds: SendButtonMatcher.Box?
    ): Boolean {
        if (root == null) return false
        val density = resources.displayMetrics.density
        val screenH = resources.displayMetrics.heightPixels
        val topBand = (density * 48f).toInt()
        val bottomBand = (density * 140f).toInt()
        val hasInput = inputBounds != null && !inputBounds.isEmpty
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        try {
            while (stack.isNotEmpty() && seen < 4000) {
                val n = stack.removeLast()
                seen++
                if (n.isVisibleToUser && !n.isEnabled && !n.isEditable &&
                    SendButtonMatcher.isSendLabel(nodeLabel(n))
                ) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0) {
                        val inBand = if (hasInput) {
                            val ib = inputBounds!!
                            r.centerY() in (ib.top - topBand)..(ib.bottom + bottomBand)
                        } else {
                            r.centerY() > screenH / 2
                        }
                        if (inBand) return true
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
            }
        } catch (_: Exception) {}
        return false
    }

    /** 送信済みと判定した直後に、同じ文章が入力欄へ残った・戻った場合だけ安全に処理する。 */
    private fun scheduleAntigravityPostSubmitGuard(
        node: AccessibilityNodeInfo,
        inserted: String,
        pkg: String?,
        session: Int
    ) {
        val guardDelays = listOf(650L, 1700L)
        var retriedUnsent = false
        for (gd in guardDelays) {
            handler.postDelayed({
                if (session != autoEnterSession) return@postDelayed
                val nowPkg = currentPackage()
                if (nowPkg != null && pkg != null && !nowPkg.equals(pkg, ignoreCase = true)) return@postDelayed
                val cur = currentComposerText(node) ?: return@postDelayed
                if (!AntigravitySentGuard.sameNormalized(cur, inserted)) return@postDelayed
                // バックグラウンドで PC 側の transcript.jsonl 記録を照会（未確認なら絶対に消さない）
                Thread {
                    val confirmed = AntigravitySentGuard.checkSentViaPc(this, inserted, maxAgeSec = 25)
                    handler.post {
                        if (session != autoEnterSession) return@post
                        val pkgAfter = currentPackage()
                        if (pkgAfter != null && pkg != null && !pkgAfter.equals(pkg, ignoreCase = true)) return@post
                        val curAfter = currentComposerText(node) ?: return@post
                        if (!AntigravitySentGuard.sameNormalized(curAfter, inserted)) return@post
                        if (AntigravitySentGuard.shouldClearDuplicate(curAfter, inserted, confirmed)) {
                            val target = findFocusedInput()?.takeIf { !GeminiHost.isBrowserAddressBar(it) }
                                ?: findAppRoot()?.let { bottomInput(it) }
                                ?: refreshed(node)
                            val b = Bundle()
                            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)
                            diag("antigravity: cleared stale duplicate text after submit ok=$ok")
                        } else {
                            diag("antigravity: text reappeared (not confirmed sent; kept)")
                            if (!retriedUnsent) {
                                retriedUnsent = true
                                val hit = trySend(node, emptyList(), 88, last = false)
                                if (hit != null) {
                                    diag("antigravity: retried send for unconfirmed reappeared text")
                                }
                            }
                        }
                    }
                }.start()
            }, gd)
        }
    }

    private fun resolveInputBox(root: AccessibilityNodeInfo?, fallback: AccessibilityNodeInfo): SendButtonMatcher.Box? {
        val ir = Rect()
        try {
            val focus = findFocusedInput()?.takeIf { !GeminiHost.isBrowserAddressBar(it) } ?: refreshed(fallback)
            focus.getBoundsInScreen(ir)
        } catch (_: Exception) {}
        if (ir.isEmpty && root != null) {
            try { bottomInput(root)?.getBoundsInScreen(ir) } catch (_: Exception) {}
        }
        return if (ir.width() > 0 && ir.height() > 0) {
            SendButtonMatcher.Box(ir.left, ir.top, ir.right, ir.bottom)
        } else null
    }

    /** 入力欄の近傍に「キャンセル / 停止」ボタンが出ているか（送信成功・生成中の判定） */
    private fun hasNearbyStopOrCancelButton(
        root: AccessibilityNodeInfo?,
        inputBounds: SendButtonMatcher.Box?
    ): Boolean {
        if (root == null) return false
        val density = resources.displayMetrics.density
        val screenH = resources.displayMetrics.heightPixels
        val topBand = (density * 48f).toInt()
        val bottomBand = (density * 140f).toInt()
        val hasInput = inputBounds != null && !inputBounds.isEmpty
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        try {
            while (stack.isNotEmpty() && seen < 4000) {
                val n = stack.removeLast()
                seen++
                if (n.isVisibleToUser && n.isEnabled && !n.isEditable &&
                    (n.isClickable || SendButtonMatcher.isStopOrCancelLabel(nodeLabel(n)))
                ) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0) {
                        val inBand = if (hasInput) {
                            val ib = inputBounds!!
                            r.centerY() in (ib.top - topBand)..(ib.bottom + bottomBand)
                        } else {
                            r.centerY() > screenH / 2
                        }
                        if (inBand && hasSubtreeLabelMatch(n, 0, SendButtonMatcher::isStopOrCancelLabel)) {
                            return true
                        }
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
            }
        } catch (_: Exception) {}
        return false
    }

    /** 同じ spotKey を持つボタンの中から前回タップ位置に最も近い同一ボタンを取得する（無ラベル別ボタン誤爆防止） */
    private fun findMatchingButtonForRetap(
        root: AccessibilityNodeInfo?,
        key: String,
        prevRect: Rect?
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val matchedNodes = mutableListOf<AccessibilityNodeInfo>()
        val candidates = mutableListOf<Pair<SendButtonMatcher.Box, Boolean>>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 4000) {
            val n = stack.removeLast()
            seen++
            if (n.isClickable && n.isEnabled && n.isVisibleToUser && spotKey(n) == key) {
                val rr = Rect()
                n.getBoundsInScreen(rr)
                if (rr.width() > 0 && rr.height() > 0) {
                    matchedNodes.add(n)
                    candidates.add(
                        SendButtonMatcher.Box(rr.left, rr.top, rr.right, rr.bottom) to
                            hasSubtreeLabelMatch(n, 0, SendButtonMatcher::isSendLabel)
                    )
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        val prevBox = prevRect?.let { SendButtonMatcher.Box(it.left, it.top, it.right, it.bottom) }
        val pickedIdx = SendButtonMatcher.pickClosestRetapIndex(
            candidates = candidates,
            prevButtonBounds = prevBox,
            density = resources.displayMetrics.density
        ) ?: return null
        return matchedNodes.getOrNull(pickedIdx)
    }

    /** 実タップ後に「貼り付けました」トースト等で吸われた場合のみ、600ms 待機後に1回だけ DOM ACTION_CLICK を試す */
    private fun fallbackNodeClick(
        key: String,
        attempt: Int,
        root: AccessibilityNodeInfo?,
        prevRect: Rect?,
        initialHadSendLabel: Boolean,
        hasNearbyStopOrCancel: Boolean,
        inputStillHasText: Boolean
    ): Boolean {
        val b = findMatchingButtonForRetap(root, key, prevRect) ?: return false
        val currentHasSend = hasSubtreeLabelMatch(b, 0, SendButtonMatcher::isSendLabel)
        val currentHasBad = hasBadLabel(b)
        if (!SendButtonMatcher.shouldAllowFallbackClick(
                initialHadSendLabel = initialHadSendLabel,
                currentHasSendLabel = currentHasSend,
                currentHasBadLabel = currentHasBad,
                hasNearbyStopOrCancelButton = hasNearbyStopOrCancel,
                inputStillHasText = inputStillHasText
            )
        ) {
            return false
        }
        val ok = b.isEnabled && b.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        diag("attempt=$attempt fallback gesture->node click=$ok hadSendLbl=$initialHadSendLabel")
        return ok
    }

    /** ブラウザーで最初の ACTION_CLICK が無視された場合のみ、750ms 以上待ってから1回だけ実タップへ切り替える */
    private fun escalateClickToGesture(
        key: String,
        attempt: Int,
        root: AccessibilityNodeInfo?,
        prevRect: Rect?
    ): RetapResult {
        if (root == null) return RetapResult(RetapOutcome.WAIT_COOLDOWN)
        val b = findMatchingButtonForRetap(root, key, prevRect) ?: run {
            diag("attempt=$attempt escalate: same button gone")
            return RetapResult(RetapOutcome.WAIT_COOLDOWN)
        }
        val r = Rect()
        b.getBoundsInScreen(r)
        if (hasBadLabel(b) || !hasSubtreeLabelMatch(b, 0, SendButtonMatcher::isSendLabel)) {
            diag("attempt=$attempt escalate skip (bad or non-send label) rect=$r")
            return RetapResult(RetapOutcome.ABORT_AVOID_CANCEL)
        }
        val ime = imeTop()
        if (ime > 0 && r.centerY() >= ime) {
            diag("attempt=$attempt escalate skip behind ime rect=$r ime=$ime")
            return RetapResult(RetapOutcome.WAIT_COOLDOWN)
        }
        val ok = tapAt(r.exactCenterX(), r.exactCenterY())
        diag("attempt=$attempt escalate click->gesture tap=$ok rect=$r")
        return if (ok) {
            RetapResult(RetapOutcome.RETAPPED, tappedRect = Rect(r), tappedAtMs = android.os.SystemClock.uptimeMillis())
        } else {
            RetapResult(RetapOutcome.WAIT_COOLDOWN)
        }
    }

    /** 押したボタンと同じ名前のボタンを探して安全条件を満たす時だけタップし直す */
    private fun retapSame(
        key: String,
        attempt: Int,
        isBrowser: Boolean,
        lastTapAtMs: Long,
        lastTapRect: Rect?,
        retapCount: Int,
        root: AccessibilityNodeInfo?
    ): RetapResult {
        if (root == null) return RetapResult(RetapOutcome.WAIT_COOLDOWN)
        val b = findMatchingButtonForRetap(root, key, lastTapRect)
        if (b == null) {
            diag("attempt=$attempt retap: same button gone")
            return RetapResult(RetapOutcome.GONE)
        }
        val r = Rect()
        b.getBoundsInScreen(r)
        val hasBad = hasBadLabel(b)
        if (hasBad) {
            diag("attempt=$attempt retap skip (bad/cancel label) rect=$r")
            return RetapResult(RetapOutcome.ABORT_AVOID_CANCEL)
        }
        val hasSendLbl = hasSubtreeLabelMatch(b, 0, SendButtonMatcher::isSendLabel)
        val density = resources.displayMetrics.density
        val nowMs = android.os.SystemClock.uptimeMillis()
        val elapsed = nowMs - lastTapAtMs
        val prevBox = lastTapRect?.let { SendButtonMatcher.Box(it.left, it.top, it.right, it.bottom) }
        val curBox = SendButtonMatcher.Box(r.left, r.top, r.right, r.bottom)

        if (isBrowser) {
            if (retapCount >= SendButtonMatcher.MAX_BROWSER_RETAPS) {
                diag("attempt=$attempt retap skip (max retaps) rect=$r")
                return RetapResult(RetapOutcome.ABORT_AVOID_CANCEL)
            }
            if (!hasSendLbl) {
                diag("attempt=$attempt retap skip (no send label) rect=$r")
                return RetapResult(RetapOutcome.ABORT_AVOID_CANCEL)
            }
            val movedPx = if (prevBox != null && !prevBox.isEmpty) {
                kotlin.math.abs(curBox.centerY() - prevBox.centerY()) +
                    kotlin.math.abs(curBox.centerX() - prevBox.centerX())
            } else 0
            if (movedPx < (density * 40f).toInt()) {
                diag("attempt=$attempt retap skip (same pos browser, avoid cancel) rect=$r")
                return RetapResult(RetapOutcome.ABORT_AVOID_CANCEL)
            }
        }

        val allow = SendButtonMatcher.shouldAllowRetap(
            isBrowser = isBrowser,
            prevButtonBounds = prevBox,
            currentButtonBounds = curBox,
            currentButtonHasSendLabel = hasSendLbl,
            currentButtonHasBadLabel = false,
            hasNearbyStopOrCancelButton = false,
            elapsedSinceTapMs = elapsed,
            retapCount = retapCount,
            density = density
        )
        if (!allow) {
            diag("attempt=$attempt retap wait cooldown elapsed=${elapsed}ms rect=$r")
            return RetapResult(RetapOutcome.WAIT_COOLDOWN)
        }

        val ime = imeTop()
        if (ime > 0 && r.centerY() >= ime) {
            diag("attempt=$attempt retap skip behind ime rect=$r ime=$ime")
            return RetapResult(RetapOutcome.WAIT_COOLDOWN)
        }
        val ok = tapAt(r.exactCenterX(), r.exactCenterY())
        diag("attempt=$attempt retap same button tap=$ok rect=$r")
        return if (ok) {
            RetapResult(RetapOutcome.RETAPPED, tappedRect = Rect(r), tappedAtMs = nowMs)
        } else {
            RetapResult(RetapOutcome.WAIT_COOLDOWN)
        }
    }

    private fun hasSubtreeLabelMatch(
        n: AccessibilityNodeInfo,
        depth: Int = 0,
        predicate: (String) -> Boolean
    ): Boolean {
        if (predicate(nodeLabel(n))) return true
        if (depth >= 3) return false
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (hasSubtreeLabelMatch(c, depth + 1, predicate)) return true
        }
        return false
    }

    /** 本人か子孫（3段まで）に「停止」「キャンセル」「音声」「Google Account」などの誤爆語があるか */
    private fun hasBadLabel(n: AccessibilityNodeInfo, depth: Int = 0): Boolean =
        hasSubtreeLabelMatch(n, depth, SendButtonMatcher::isBadLabel)

    /**
     * 送信を1回試す。押したらボタン情報（IME_ENTER の時は key=""）、押さなかったら null
     */
    private fun trySend(
        fallback: AccessibilityNodeInfo,
        before: List<SendButtonMatcher.BeforeSpot>,
        attempt: Int,
        last: Boolean
    ): SendHit? {
        val root = findAppRoot()
        var focus = findFocusedInput()?.takeIf { !GeminiHost.isBrowserAddressBar(it) } ?: refreshed(fallback)
        val fr = Rect()
        try { focus.getBoundsInScreen(fr) } catch (_: Exception) {}
        if ((fr.isEmpty || GeminiHost.isBrowserAddressBar(focus)) && root != null) {
            bottomInput(root)?.let { focus = it }
        }
        val isBrowser = focus.packageName?.toString() in GeminiHost.BROWSERS ||
            root?.packageName?.toString() in GeminiHost.BROWSERS

        // IME の実行キー（ACTION_IME_ENTER）は true を返すのに実際には送信されない
        // アプリがある（Claude で確認・2026-08-14）。当てにせず、送信ボタンを押しに行く。
        // 位置だけで推測するボタンと IME_ENTER は最後の1回だけ使う（音声モードやモデル選択を押す事故の防止）
        val inputBox = resolveInputBox(root, focus)
        val hasStop = hasNearbyStopOrCancelButton(root, inputBox)
        val found = findSendButton(
            root = root,
            input = focus,
            before = before,
            allowGuess = last && !hasStop,
            allowAppearedUnlabelled = attempt >= 1
        )
        if (found == null) {
            diag("attempt=$attempt send button not found")
            if (!last) return null
            dumpCandidates(root)
            // ブラウザーの複数行入力欄に IME_ENTER を送ると送信されず改行(\n)だけ入るため、ネイティブアプリのみ許可する
            if (!isBrowser && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    if (focus.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                        )
                    ) {
                        diag("attempt=$attempt fallback ime_enter")
                        return SendHit("", null, isBrowser, hadStopBeforeSend = hasStop)
                    }
                } catch (_: Exception) {}
            }
            return null
        }
        val (btn, reason) = found
        val btnHasSendLabel = hasSubtreeLabelMatch(btn, 0, SendButtonMatcher::isSendLabel)
        val r = Rect()
        btn.getBoundsInScreen(r)
        if (isBrowser) {
            val ime = imeTop()
            if (ime > 0 && r.centerY() >= ime) {
                diag("attempt=$attempt skip behind ime rect=$r ime=$ime")
                return null
            }
            // 実利用（Antigravity / AI モード）では ACTION_CLICK を無視する Web ボタンが多いため、
            // 最速化のため実タップを先に試す。中央上寄りに「貼り付けました」トーストが重なる場合を避け右下寄り(60%,62%)を叩く
            val tapX = r.left + r.width() * 0.60f
            val tapY = r.top + r.height() * 0.62f
            if (tapAt(tapX, tapY)) {
                diag("attempt=$attempt gesture tap(browser) ok reason=$reason rect=$r desc=${btn.contentDescription} text=${btn.text}")
                return SendHit(spotKey(btn), Rect(r), true, viaActionClick = false, hadStopBeforeSend = hasStop, hadSendLabel = btnHasSendLabel, reason = reason)
            }
            if (btn.isEnabled && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                diag("attempt=$attempt node click(browser) ok reason=$reason rect=$r desc=${btn.contentDescription} text=${btn.text}")
                return SendHit(spotKey(btn), Rect(r), true, viaActionClick = true, hadStopBeforeSend = hasStop, hadSendLabel = btnHasSendLabel, reason = reason)
            }
        }

        // 2) ノードのクリック
        if (btn.isEnabled && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            diag("attempt=$attempt node click ok reason=$reason rect=$r desc=${btn.contentDescription} text=${btn.text}")
            return SendHit(spotKey(btn), Rect(r), isBrowser, hadStopBeforeSend = hasStop, hadSendLabel = btnHasSendLabel, reason = reason)
        }

        // 3) 実際に指で触るのと同じタップ。
        //    Compose 製アプリは ACTION_CLICK を無視することがあるので、こちらが最後の手段
        val ok = tapAt(r.exactCenterX(), r.exactCenterY())
        diag("attempt=$attempt gesture tap=$ok reason=$reason rect=$r enabled=${btn.isEnabled} desc=${btn.contentDescription} text=${btn.text}")
        return if (ok) SendHit(spotKey(btn), Rect(r), isBrowser, hadStopBeforeSend = hasStop, hadSendLabel = btnHasSendLabel, reason = reason) else null
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        return try {
            val path = android.graphics.Path().apply { moveTo(x, y) }
            val stroke = android.accessibilityservice.GestureDescription
                .StrokeDescription(path, 0, 60)
            dispatchGesture(
                android.accessibilityservice.GestureDescription.Builder()
                    .addStroke(stroke).build(),
                null, null
            )
        } catch (_: Exception) { false }
    }

    /** 何が起きたかを端末内のファイルに残す（アプリの「自動送信の診断」で読める） */
    private fun diag(line: String) {
        Log.d(TAG, "auto enter: $line")
        try {
            val f = java.io.File(filesDir, "autosend.log")
            if (f.length() > 40_000) f.writeText("")
            f.appendText(java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " " + line + "\n")
        } catch (_: Exception) {}
    }

    /** 送信ボタンが見つからない時、画面にある押せる要素を全部書き出す */
    private fun dumpCandidates(root: AccessibilityNodeInfo?) {
        if (root == null) return
        val sb = StringBuilder("---- clickable dump ----\n")
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isClickable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                sb.append("cls=").append(n.className)
                    .append(" desc=").append(n.contentDescription)
                    .append(" text=").append(n.text)
                    .append(" id=").append(n.viewIdResourceName)
                    .append(" enabled=").append(n.isEnabled)
                    .append(" rect=").append(r.flattenToString())
                    .append("\n")
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        diag(sb.toString())
    }

    /**
     * 送信ボタンを探す（SendButtonMatcher に判定を委譲）。
     */
    private fun findSendButton(
        root: AccessibilityNodeInfo?,
        input: AccessibilityNodeInfo,
        before: List<SendButtonMatcher.BeforeSpot>,
        allowGuess: Boolean,
        allowAppearedUnlabelled: Boolean = true
    ): Pair<AccessibilityNodeInfo, SendButtonMatcher.PickReason>? {
        if (root == null) return null

        fun clickableSelfOrParent(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            var cur = n
            var depth = 0
            while (cur != null && depth < 5) {
                if (cur.isClickable && cur.isEnabled) return cur
                cur = cur.parent
                depth++
            }
            return null
        }

        val ir = Rect()
        try { input.getBoundsInScreen(ir) } catch (_: Exception) {}
        if (ir.isEmpty) {
            try { bottomInput(root)?.getBoundsInScreen(ir) } catch (_: Exception) {}
        }
        val inputBox = if (ir.width() > 0 && ir.height() > 0) {
            SendButtonMatcher.Box(ir.left, ir.top, ir.right, ir.bottom)
        } else null

        val density = resources.displayMetrics.density
        val screenH = resources.displayMetrics.heightPixels
        val maxLabelParentW = if (ir.isEmpty) Int.MAX_VALUE else maxOf((ir.width() * 0.6f).toInt(), (density * 72f).toInt())

        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val candidates = mutableListOf<SendButtonMatcher.SendCandidate>()
        val promotedSendIdx = mutableSetOf<Int>()
        val nodeIndex = java.util.IdentityHashMap<AccessibilityNodeInfo, Int>()

        fun addClickable(n: AccessibilityNodeInfo, r: Rect): Int {
            nodeIndex[n]?.let { return it }
            val idx = nodes.size
            nodeIndex[n] = idx
            nodes.add(n)
            candidates.add(
                SendButtonMatcher.SendCandidate(
                    key = spotKey(n),
                    bounds = SendButtonMatcher.Box(r.left, r.top, r.right, r.bottom),
                    hasSendLabel = SendButtonMatcher.isSendLabel(nodeLabel(n)),
                    hasBadLabel = hasBadLabel(n),
                    enabled = n.isEnabled,
                    visible = n.isVisibleToUser,
                    editable = n.isEditable,
                    hasLabel = hasAnyVisibleLabel(n)
                )
            )
            return idx
        }

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 4000) {
            val n = stack.removeLast()
            seen++
            val r = Rect()
            n.getBoundsInScreen(r)
            if (n.isClickable && n.isEnabled && n.isVisibleToUser && !n.isEditable &&
                r.width() > 0 && r.height() > 0
            ) {
                addClickable(n, r)
            }
            if (!n.isEditable && n.isVisibleToUser) {
                if (SendButtonMatcher.isSendLabel(nodeLabel(n))) {
                    val t = clickableSelfOrParent(n)
                    if (t != null && !t.isEditable && t.isVisibleToUser && !hasBadLabel(t)) {
                        val tr = Rect()
                        t.getBoundsInScreen(tr)
                        if (tr.width() > 0 && tr.height() > 0 && tr.width() <= maxLabelParentW) {
                            val idx = addClickable(t, tr)
                            promotedSendIdx.add(idx)
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }

        val finalCandidates = candidates.mapIndexed { idx, c ->
            if (idx in promotedSendIdx && !c.hasSendLabel) c.copy(hasSendLabel = true, hasLabel = true) else c
        }
        val wasEnabled = before.filter { it.enabled }.map { it.key }.toSet()
        val picked = SendButtonMatcher.pickWithReason(
            inputBounds = inputBox,
            candidates = finalCandidates,
            beforeEnabledKeys = wasEnabled,
            density = density,
            screenHeight = screenH,
            allowGuess = allowGuess,
            beforeSpots = before,
            allowAppearedUnlabelled = allowAppearedUnlabelled
        ) ?: return null
        val hitIdx = finalCandidates.indexOfFirst { it === picked.candidate }
        val node = nodes.getOrNull(hitIdx) ?: return null
        return node to picked.reason
    }

    /**
     * 直前に触っていた入力欄を拾い直す。
     * 条件は「今前面にいるアプリが、その入力欄を覚えた時と同じアプリであること」だけ。
     * これを外すと、別アプリの検索欄に勝手に入る事故に戻る。
     */
    private fun recoverLastInput(): AccessibilityNodeInfo? {
        val root = findAppRoot() ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (!pkg.equals(lastFocusedPackage ?: "", ignoreCase = true)) return null
        val bounds = lastFocusedBounds ?: return null
        val asApp = GeminiHost.appPackage(pkg, root)
        if (pkg in GeminiHost.BROWSERS && asApp != null && !asApp.equals(pkg, ignoreCase = true)) {
            val bottom = bottomInput(root)
            if (bottom != null) {
                val br = Rect()
                bottom.getBoundsInScreen(br)
                if (kotlin.math.abs(br.centerY() - bounds.centerY()) > 300) {
                    return null
                }
            }
        }
        // 座標が完全一致しなければ、同じ種類で近くにある入力欄だけ拾う（キーボードの出入りで少しずれる分）。
        // 画面のどこかの入力欄に入れると、触っていない検索欄に入る事故になる
        val n = searchByBounds(root, bounds) ?: searchNear(root, bounds) ?: return null
        if (GeminiHost.isBrowserAddressBar(n)) return null
        Log.d(TAG, "recovered last input in $pkg")
        return n
    }

    private fun looksLikeInput(node: AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        val cn = node.className?.toString() ?: return false
        return cn.contains("EditText", ignoreCase = true)
                || cn.contains("TextField", ignoreCase = true)
                || cn.contains("TextInput", ignoreCase = true)
    }

    /** 覚えていた位置の近く（縦横 300px 以内）にある、同じ種類の見えている入力欄 */
    private fun searchNear(root: AccessibilityNodeInfo, target: Rect): AccessibilityNodeInfo? {
        val limit = 300
        var best: AccessibilityNodeInfo? = null
        var bestD = Int.MAX_VALUE
        var sameKind = 0
        var only: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser && looksLikeInput(n) && !GeminiHost.isBrowserAddressBar(n) &&
                (lastFocusedClass == null || n.className?.toString() == lastFocusedClass)
            ) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    val d = kotlin.math.abs(r.centerX() - target.centerX()) + kotlin.math.abs(r.centerY() - target.centerY())
                    if (d <= limit && d < bestD) { bestD = d; best = n }
                    sameKind++
                    only = n
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        // キーボードの出入りで大きく動いても、同じ種類の欄が画面に1つしか無ければ取り違えようがない
        return best ?: if (sameKind == 1) only else null
    }

    private fun searchByBounds(node: AccessibilityNodeInfo, target: Rect): AccessibilityNodeInfo? {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r == target && r.width() > 0 && r.height() > 0 &&
            node.isVisibleToUser && looksLikeInput(node) && !GeminiHost.isBrowserAddressBar(node)
        ) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = searchByBounds(child, target)
            if (found != null) return found
        }
        return null
    }

    private fun debugFindNode(target: String, seq: String) {
        if (!BuildConfig.DEBUG) return
        data class Hit(val rect: Rect, val winType: Int, val cls: String)
        val hits = mutableListOf<Hit>()
        val nodes = mutableListOf<String>()
        val seenRoots = HashSet<AccessibilityNodeInfo>()

        fun walk(n: AccessibilityNodeInfo?, winType: Int, depth: Int) {
            if (n == null || depth > 40) return
            val cls = n.className?.toString().orEmpty()
            val t = n.text?.toString().orEmpty()
            val d = n.contentDescription?.toString().orEmpty()
            val r = Rect()
            n.getBoundsInScreen(r)
            val hasArea = r.width() > 0 && r.height() > 0
            if (winType != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                (t.isNotEmpty() || d.isNotEmpty()) && nodes.size < 30
            ) {
                nodes += "winType=$winType cls=$cls t=$t d=$d b=$r"
            }
            if (hasArea) {
                val matched = when (target) {
                    "__TEXTAREA__" -> cls.contains("EditText") && !(n.viewIdResourceName ?: "").contains("url_bar")
                    "__PASTE__" -> !cls.contains("EditText") && !cls.contains("WebView") &&
                        (t.trim().lowercase() in setOf("paste", "貼り付け") ||
                            d.trim().lowercase() in setOf("paste", "貼り付け"))
                    else -> t.contains(target) || d.contains(target)
                }
                if (matched) hits += Hit(Rect(r), winType, cls)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), winType, depth + 1)
        }

        val allWindows = try { windows.orEmpty() } catch (_: Exception) { emptyList() }
        for (w in allWindows) {
            val root = try { w.root } catch (_: Exception) { null } ?: continue
            if (seenRoots.add(root)) walk(root, w.type, 0)
        }
        val activeRoot = try { rootInActiveWindow } catch (_: Exception) { null }
        if (activeRoot != null && seenRoots.add(activeRoot)) {
            walk(activeRoot, -1, 0)
        }

        val best = hits.minByOrNull { it.rect.top }
        if (best != null) {
            Log.d(TAG, "debug-find seq=$seq hit target=$target x=${best.rect.centerX()} y=${best.rect.centerY()} bounds=${best.rect} winType=${best.winType} cls=${best.cls}")
        } else {
            Log.d(TAG, "debug-find seq=$seq miss target=$target windows=${allWindows.size}")
            for (entry in nodes) {
                Log.d(TAG, "debug-find seq=$seq node $entry")
            }
        }
    }

    private fun getClipboardText(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0)?.text?.toString()
    }
}
