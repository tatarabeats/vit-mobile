package com.shunp.vitmobile

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 新規スクリーンショットを MediaStore 監視で検知し、
 * スマホのクリップボードと PC 側クリップボードブリッジ (/vit-stt/clip) へ自動コピーする。
 */
class ScreenshotClipboardWatcher(private val ctx: Context) {
    companion object {
        private const val DEBOUNCE_MS = 250L
        private const val PENDING_RETRY_MS = 600L
        private const val MAX_RETRIES = 3
        private const val MAX_PC_UPLOAD_BYTES = 15 * 1024 * 1024

        internal fun isScreenshot(relativePath: String?, displayName: String?): Boolean {
            val rel = relativePath ?: ""
            val name = displayName ?: ""
            return rel.contains("Screenshots", ignoreCase = true) ||
                name.startsWith("Screenshot", ignoreCase = true)
        }

        internal fun shouldAcceptCandidate(
            id: Long,
            lastCopiedId: Long,
            isPending: Int,
            sizeBytes: Long,
            dateAddedSec: Long,
            nowSec: Long
        ): Boolean =
            id > lastCopiedId &&
                isPending == 0 &&
                sizeBytes > 0L &&
                (nowSec - dateAddedSec) in -5L..30L
    }

    private data class Candidate(
        val id: Long,
        val displayName: String,
        val relativePath: String,
        val mimeType: String,
        val isPending: Int,
        val sizeBytes: Long,
        val dateAddedSec: Long
    )

    private var thread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var observer: ContentObserver? = null
    @Volatile
    private var lastCopiedId = -1L
    @Volatile
    private var started = false
    private var pendingCheck: Runnable? = null

    fun start() {
        if (started) return
        started = true
        val ht = HandlerThread("VitScreenshotWatcher").also { it.start() }
        thread = ht
        val handler = Handler(ht.looper)
        bgHandler = handler
        handler.post {
            lastCopiedId = queryLatestScreenshotId() ?: -1L
            Log.d("VIT", "screenshot watcher started (lastId=$lastCopiedId)")
        }
        val obs = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                scheduleCheck(retryCount = 0, delayMs = DEBOUNCE_MS)
            }
        }
        observer = obs
        try {
            ctx.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                obs
            )
        } catch (e: Exception) {
            Log.d("VIT", "screenshot watcher register failed: ${e.message}")
        }
    }

    fun stop() {
        started = false
        pendingCheck?.let { bgHandler?.removeCallbacks(it) }
        pendingCheck = null
        observer?.let {
            try { ctx.contentResolver.unregisterContentObserver(it) } catch (_: Exception) {}
        }
        observer = null
        thread?.quitSafely()
        thread = null
        bgHandler = null
    }

    private fun scheduleCheck(retryCount: Int, delayMs: Long) {
        val h = bgHandler ?: return
        pendingCheck?.let { h.removeCallbacks(it) }
        val r = Runnable { checkLatestScreenshot(retryCount) }
        pendingCheck = r
        h.postDelayed(r, delayMs)
    }

    private fun queryLatestScreenshotId(): Long? =
        queryTopScreenshots().firstOrNull()?.id

    private fun queryTopScreenshots(): List<Candidate> {
        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.MediaColumns.DATA
        }
        val cols = mutableListOf(
            MediaStore.Images.Media._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            pathCol,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cols.add(MediaStore.MediaColumns.IS_PENDING)
        }
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val sort = "${MediaStore.Images.Media._ID} DESC"
        return try {
            ctx.contentResolver.query(uri, cols.toTypedArray(), null, null, sort)?.use { c ->
                val idxId = c.getColumnIndex(MediaStore.Images.Media._ID)
                val idxName = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val idxPath = c.getColumnIndex(pathCol)
                val idxMime = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val idxSize = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val idxDate = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val idxPend = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                } else -1

                val out = ArrayList<Candidate>(4)
                var scanned = 0
                while (c.moveToNext() && scanned < 8) {
                    scanned++
                    val name = if (idxName >= 0) c.getString(idxName) ?: "" else ""
                    val path = if (idxPath >= 0) c.getString(idxPath) ?: "" else ""
                    if (!isScreenshot(path, name)) continue
                    out.add(
                        Candidate(
                            id = if (idxId >= 0) c.getLong(idxId) else -1L,
                            displayName = name,
                            relativePath = path,
                            mimeType = if (idxMime >= 0) c.getString(idxMime) ?: "image/jpeg" else "image/jpeg",
                            isPending = if (idxPend >= 0) c.getInt(idxPend) else 0,
                            sizeBytes = if (idxSize >= 0) c.getLong(idxSize) else 0L,
                            dateAddedSec = if (idxDate >= 0) c.getLong(idxDate) else 0L
                        )
                    )
                    if (out.size >= 3) break
                }
                out
            } ?: emptyList()
        } catch (se: SecurityException) {
            Log.d("VIT", "screenshot query permission denied: ${se.message}")
            emptyList()
        } catch (e: Exception) {
            Log.d("VIT", "screenshot query failed: ${e.message}")
            emptyList()
        }
    }

    private fun checkLatestScreenshot(retryCount: Int) {
        if (!started) return
        val top = queryTopScreenshots().firstOrNull() ?: return
        val nowSec = System.currentTimeMillis() / 1000L
        if (top.id <= lastCopiedId) return

        // 書き込み途中（IS_PENDING=1 or size=0）は少し待って再確認する
        if ((top.isPending != 0 || top.sizeBytes <= 0L) && (nowSec - top.dateAddedSec) <= 30L) {
            if (retryCount < MAX_RETRIES) {
                scheduleCheck(retryCount = retryCount + 1, delayMs = PENDING_RETRY_MS)
            }
            return
        }
        if (!shouldAcceptCandidate(top.id, lastCopiedId, top.isPending, top.sizeBytes, top.dateAddedSec, nowSec)) {
            lastCopiedId = top.id
            return
        }

        lastCopiedId = top.id
        val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, top.id)
        mainHandler.post {
            try {
                val clipCtx = InputAccessibilityService.instance ?: ctx
                val cm = clipCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newUri(ctx.contentResolver, "Screenshot", contentUri)
                cm.setPrimaryClip(clip)
                Log.d("VIT", "screenshot -> clipboard id=${top.id} name=${top.displayName} size=${top.sizeBytes}")
            } catch (e: Exception) {
                Log.d("VIT", "screenshot clipboard failed: ${e.message}")
            }
        }
        uploadToPcClipboard(contentUri, top.mimeType, top.sizeBytes)
    }

    private fun uploadToPcClipboard(uri: Uri, mimeType: String, sizeBytes: Long) {
        if (sizeBytes <= 0L || sizeBytes > MAX_PC_UPLOAD_BYTES) return
        val groqKey = Prefs.getGroqKey(ctx) ?: return
        val token = VoiceRecorder.pcSttToken(groqKey)
        if (token.isBlank()) return
        try {
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (bytes.isEmpty() || bytes.size > MAX_PC_UPLOAD_BYTES) return
            val mediaType = mimeType.ifBlank { "image/jpeg" }.toMediaType()
            val req = Request.Builder()
                .url(VoiceRecorder.PC_CLIP_URL)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", "VitMobile/0.1")
                .post(bytes.toRequestBody(mediaType))
                .build()
            VoiceRecorder.pcSttClient.newCall(req).execute().use { resp ->
                Log.d("VIT", "pc-clip HTTP ${resp.code} bytes=${bytes.size}")
            }
        } catch (e: Exception) {
            Log.d("VIT", "pc-clip failed: ${e.message}")
        }
    }
}
