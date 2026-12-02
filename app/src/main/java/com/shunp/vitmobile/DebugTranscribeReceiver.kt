package com.shunp.vitmobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * 試験用（debug ビルドだけ）: アプリのフォルダーにある録音を書き起こし、結果を log に出す。
 * 挿入・履歴・送信はしない。GapFill（Whisper が飛ばした所の送り直し）を実機で確かめるため（2026-12-02）。
 *   am broadcast -n com.shunp.vitmobile/.DebugTranscribeReceiver -a com.shunp.vitmobile.DEBUG_TRANSCRIBE
 *     --es name test.m4a --es amps 120,3000,... [--es drop 12.5]
 */
class DebugTranscribeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG || intent.action != "com.shunp.vitmobile.DEBUG_TRANSCRIBE") return
        val name = intent.getStringExtra("name") ?: return
        if (!name.matches(Regex("[A-Za-z0-9_.-]{1,64}"))) return
        val file = File(context.filesDir, name)
        if (!file.exists()) { Log.d("VIT_TEST", "no file $name"); return }
        val amps = intent.getStringExtra("amps").orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }
        val drop = intent.getStringExtra("drop")?.toDoubleOrNull()
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val rec = VoiceRecorder(app)
                val text = rec.transcribe(file, amps, drop)
                Log.d("VIT_TEST", "result len=${text?.length}: $text")
            } catch (e: Throwable) {
                Log.d("VIT_TEST", "failed: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
