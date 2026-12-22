package com.shunp.vitmobile

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * デリュミネーター連携（音量＋で PC Helium へ吐き出し／音量－で PC Helium から吸い込み）。
 * 設定ファイル（files/tab_bridge.json）はトークンを含むためソースコードへ直書きせず端末へ配置する。
 */
object TabBridge {
    private const val TAG = "VIT_TAB"
    const val OWN_BROWSER_PKG = "com.brave.browser_shunpei"
    private const val CONFIG_NAME = "tab_bridge.json"
    private const val CONFIG_CACHE_MS = 5_000L
    private const val DEBOUNCE_MS = 600L
    private const val STATUS_CACHE_MS = 3_000L
    private const val STATUS_STALE_MS = 12_000L

    private val EXCLUDED_HOSTS = listOf(
        "antigravity.google.com",
        "x.com",
        "twitter.com",
        "127.0.0.1",
        "localhost"
    )

    private data class Config(
        val token: String,
        val localBase: String,
        val remoteBase: String
    )

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vit-tab-bridge").apply { isDaemon = true }
    }
    private val statusExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vit-tab-status").apply { isDaemon = true }
    }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val statusClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(300, TimeUnit.MILLISECONDS)
            .readTimeout(600, TimeUnit.MILLISECONDS)
            .build()
    }
    private val remoteStatusClient by lazy {
        OkHttpClient.Builder()
            .dns(PcSttNetwork.dns)
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1500, TimeUnit.MILLISECONDS)
            .build()
    }

    private val localClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(400, TimeUnit.MILLISECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .writeTimeout(1500, TimeUnit.MILLISECONDS)
            .build()
    }
    private val remoteClient by lazy {
        OkHttpClient.Builder()
            .dns(PcSttNetwork.dns)
            .connectTimeout(3000, TimeUnit.MILLISECONDS)
            .readTimeout(4000, TimeUnit.MILLISECONDS)
            .writeTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
    }

    @Volatile
    private var cachedCfg: Config? = null
    @Volatile
    private var cachedAtMs: Long = 0L
    @Volatile
    private var lastPushAtMs: Long = 0L
    @Volatile
    private var lastPullAtMs: Long = 0L
    private val pushInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pullInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val statusInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var lastPcOpen: Boolean = false
    @Volatile
    private var lastPcStatusAtMs: Long = 0L

    /** /pad/tab/status の JSON から「PC 側で Helium ブラウザーが開いているか」を取り出す。 */
    internal fun parsePcBrowserOpen(jsonBody: String): Boolean {
        return try {
            val obj = JSONObject(jsonBody)
            if (obj.has("helium_open")) {
                obj.optBoolean("helium_open", false)
            } else {
                // 旧 server.pyw 互換: 拡張 WS 接続があれば開いているとみなす
                obj.optBoolean("ext_ws_connected", false)
            }
        } catch (_: Exception) {
            false
        }
    }

    /** キャッシュが古ければ裏で PC のブラウザー起動状態を確認する（UI/キー入力をブロックしない）。 */
    fun prefetchPcBrowserState(ctx: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPcStatusAtMs in 0L..STATUS_CACHE_MS) return
        val app = ctx.applicationContext
        val cfg = loadConfig(app) ?: run {
            lastPcOpen = false
            lastPcStatusAtMs = now
            return
        }
        if (!statusInFlight.compareAndSet(false, true)) return
        statusExecutor.execute {
            try {
                val encodedTok = URLEncoder.encode(cfg.token, "UTF-8")
                val (localReached, localOpen) = tryStatusWithReachability(statusClient, "${cfg.localBase}/pad/tab/status?k=$encodedTok")
                val open = if (localReached) {
                    localOpen
                } else {
                    val (remoteReached, remoteOpen) = tryStatusWithReachability(remoteStatusClient, "${cfg.remoteBase}/pad/tab/status?k=$encodedTok")
                    if (remoteReached) remoteOpen else false
                }
                lastPcOpen = open
                lastPcStatusAtMs = System.currentTimeMillis()
            } finally {
                statusInFlight.set(false)
            }
        }
    }

    /** 音量ボタンを TabBridge として奪ってよいか（未確認・オフライン・Helium 非表示時は false ＝通常音量）。 */
    fun shouldInterceptVolume(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastPcStatusAtMs !in 0L..STATUS_CACHE_MS) {
            prefetchPcBrowserState(ctx, force = true)
        }
        return lastPcOpen && (now - lastPcStatusAtMs in 0L..STATUS_STALE_MS)
    }

    private fun markPcUnavailable() {
        lastPcOpen = false
        lastPcStatusAtMs = System.currentTimeMillis()
    }

    fun isExcludedPushUrl(raw: String?): Boolean {
        val s = raw?.trim()?.lowercase().orEmpty()
        if (s.isEmpty()) return false
        if (s.startsWith("chrome://") || s.startsWith("brave://") || s.startsWith("about:")) return true
        val host = try {
            val candidate = if (s.startsWith("http://") || s.startsWith("https://")) s else "https://$s"
            Uri.parse(candidate).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (host.isEmpty()) return false
        return EXCLUDED_HOSTS.any { ex -> host == ex || host.endsWith(".$ex") }
    }

    private fun loadConfig(ctx: Context): Config? {
        val now = System.currentTimeMillis()
        if (now - cachedAtMs in 0L..CONFIG_CACHE_MS) {
            return cachedCfg
        }
        val cfg = try {
            val f = File(ctx.getExternalFilesDir(null), CONFIG_NAME)
            if (!f.isFile) null
            else {
                val obj = JSONObject(f.readText(Charsets.UTF_8))
                val tok = obj.optString("token", "").trim()
                val local = obj.optString("localBase", "http://127.0.0.1:18799").trimEnd('/')
                val remote = obj.optString("remoteBase", "https://node.tail4ef692.ts.net").trimEnd('/')
                if (tok.length >= 16) Config(tok, local, remote) else null
            }
        } catch (_: Exception) {
            null
        }
        cachedCfg = cfg
        cachedAtMs = now
        return cfg
    }

    fun isConfigured(ctx: Context): Boolean = loadConfig(ctx) != null

    fun pushToPc(ctx: Context, fallbackUrl: String?, fromBrowser: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastPushAtMs in 0L..DEBOUNCE_MS) return
        if (isExcludedPushUrl(fallbackUrl)) return
        val app = ctx.applicationContext
        val cfg = loadConfig(app) ?: return
        if (!pushInFlight.compareAndSet(false, true)) return
        lastPushAtMs = now
        executor.execute {
            try {
                val payload = JSONObject().apply {
                    put("url", "")
                    put("fallbackUrl", fallbackUrl.orEmpty())
                    put("fromBrowser", fromBrowser)
                }.toString()
                val encodedTok = URLEncoder.encode(cfg.token, "UTF-8")
                val (localReached, localOk) = tryPostWithReachability(localClient, "${cfg.localBase}/pad/tab/push?k=$encodedTok", payload)
                val ok = if (localReached) {
                    localOk
                } else {
                    tryPostWithReachability(remoteClient, "${cfg.remoteBase}/pad/tab/push?k=$encodedTok", payload).second
                }
                if (ok) {
                    lastPcOpen = true
                    lastPcStatusAtMs = System.currentTimeMillis()
                    vibrateSingle(app, 25L)
                    Log.i(TAG, "push ok")
                } else {
                    if (!localReached) markPcUnavailable()
                    Log.w(TAG, "push failed (localReached=$localReached)")
                }
            } finally {
                pushInFlight.set(false)
            }
        }
    }

    fun pullFromPc(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPullAtMs in 0L..DEBOUNCE_MS) return
        val app = ctx.applicationContext
        val cfg = loadConfig(app) ?: return
        if (!pullInFlight.compareAndSet(false, true)) return
        lastPullAtMs = now
        executor.execute {
            try {
                val encodedTok = URLEncoder.encode(cfg.token, "UTF-8")
                val (localReached, localUrl) = tryPullWithReachability(localClient, "${cfg.localBase}/pad/tab/pull?k=$encodedTok")
                val url = if (localReached) {
                    localUrl
                } else {
                    tryPullWithReachability(remoteClient, "${cfg.remoteBase}/pad/tab/pull?k=$encodedTok").second
                }
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                            setPackage(OWN_BROWSER_PKG)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        app.startActivity(intent)
                        vibrateDouble(app)
                        Log.i(TAG, "pull ok: $url")
                    } catch (e: Exception) {
                        Log.w(TAG, "pull launch failed", e)
                    }
                } else {
                    markPcUnavailable()
                    Log.w(TAG, "pull no url (localReached=$localReached)")
                }
            } finally {
                pullInFlight.set(false)
            }
        }
    }

    /** (サーバーへ到達して HTTP 応答を得たか, 成功したか) を返す。到達済みなら二重送信を防ぐためリトライしない。 */
    private fun tryPostWithReachability(client: OkHttpClient, endpoint: String, jsonBody: String): Pair<Boolean, Boolean> {
        return try {
            val req = Request.Builder()
                .url(endpoint)
                .post(jsonBody.toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Pair(true, false)
                val body = resp.body?.string().orEmpty()
                Pair(true, JSONObject(body).optBoolean("ok", false))
            }
        } catch (_: IOException) {
            Pair(false, false)
        } catch (_: Exception) {
            Pair(true, false)
        }
    }

    private fun tryStatusWithReachability(client: OkHttpClient, endpoint: String): Pair<Boolean, Boolean> {
        return try {
            val req = Request.Builder().url(endpoint).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Pair(true, false)
                val body = resp.body?.string().orEmpty()
                Pair(true, parsePcBrowserOpen(body))
            }
        } catch (_: IOException) {
            Pair(false, false)
        } catch (_: Exception) {
            Pair(true, false)
        }
    }

    private fun tryPullWithReachability(client: OkHttpClient, endpoint: String): Pair<Boolean, String?> {
        return try {
            val req = Request.Builder().url(endpoint).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Pair(true, null)
                val body = resp.body?.string().orEmpty()
                val obj = JSONObject(body)
                val url = if (!obj.optBoolean("ok", false)) null else obj.optString("url", "").trim().ifEmpty { null }
                Pair(true, url)
            }
        } catch (_: IOException) {
            Pair(false, null)
        } catch (_: Exception) {
            Pair(true, null)
        }
    }

    private fun vibrateSingle(ctx: Context, ms: Long) {
        try {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(ms)
            }
        } catch (_: Exception) {}
    }

    private fun vibrateDouble(ctx: Context) {
        try {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            val pattern = longArrayOf(0L, 20L, 45L, 25L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, -1)
            }
        } catch (_: Exception) {}
    }
}
