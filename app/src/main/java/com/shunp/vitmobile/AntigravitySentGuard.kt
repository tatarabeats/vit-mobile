package com.shunp.vitmobile

import android.content.Context
import android.util.Log
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Antigravity の送信済み文章が入力欄に残った／戻った時だけ安全に消去するための補助。
 * 実際に送信確定（PC 側の transcript.jsonl 記録確認）できた時のみ true を返し、
 * 未確認・オフライン・別文章への書き換え時は絶対に消さない。
 */
object AntigravitySentGuard {
    private const val TAG = "VIT_ACC"
    private val WS = Regex("\\s+")

    fun normalize(s: String?): String = (s ?: "").replace(WS, "").trim()

    fun sameNormalized(a: String?, b: String?): Boolean {
        val na = normalize(a)
        val nb = normalize(b)
        return na.isNotEmpty() && na == nb
    }

    fun shouldClearDuplicate(curText: String?, sentText: String?, confirmedSent: Boolean): Boolean =
        confirmedSent && sameNormalized(curText, sentText)

    /** PC 側 /vit-stt/agy-sent で直近送信済みか照会する（必ずバックグラウンドスレッドから呼ぶ）。 */
    fun checkSentViaPc(ctx: Context, sentText: String, maxAgeSec: Int = 20): Boolean {
        val norm = normalize(sentText)
        if (norm.length < 4) return false
        val groqKey = Prefs.getGroqKey(ctx) ?: return false
        val token = VoiceRecorder.pcSttToken(groqKey)
        if (token.isBlank()) return false
        val query = norm.take(20)
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "${VoiceRecorder.PC_AGY_SENT_URL}?q=$encoded&max_age=$maxAgeSec"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", "VitMobile/0.1")
                .get()
                .build()
            val client = VoiceRecorder.pcSttClient.newBuilder()
                .connectTimeout(400, TimeUnit.MILLISECONDS)
                .readTimeout(600, TimeUnit.MILLISECONDS)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string() ?: return false
                val json = JSONObject(body)
                json.optBoolean("ok", false) && json.optBoolean("sent", false)
            }
        } catch (e: Exception) {
            Log.d(TAG, "agy-sent check failed: ${e.message}")
            false
        }
    }
}
