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
    private val jsonType = "application/json; charset=utf-8".toMediaType()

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
        lastPushAtMs = now
        if (isExcludedPushUrl(fallbackUrl)) return
        val app = ctx.applicationContext
        val cfg = loadConfig(app) ?: return
        executor.execute {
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
                vibrateSingle(app, 25L)
                Log.i(TAG, "push ok")
            } else {
                Log.w(TAG, "push failed (localReached=$localReached)")
            }
        }
    }

    fun pullFromPc(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPullAtMs in 0L..DEBOUNCE_MS) return
        lastPullAtMs = now
        val app = ctx.applicationContext
        val cfg = loadConfig(app) ?: return
        executor.execute {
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
                Log.w(TAG, "pull no url (localReached=$localReached)")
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
