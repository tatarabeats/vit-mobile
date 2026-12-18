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
        private const val MAX_RETRIES = 4
        private const val MAX_PC_UPLOAD_BYTES = 15 * 1024 * 1024

        internal fun isScreenshot(relativePath: String?, displayName: String?): Boolean {
            val rel = relativePath ?: ""
            val name = displayName ?: ""
            return rel.contains("Screenshots", ignoreCase = true) ||
                name.startsWith("Screenshot", ignoreCase = true)
        }

        internal fun isPhoneClipImage(relativePath: String?, displayName: String?): Boolean {
            val rel = relativePath ?: ""
            val name = displayName ?: ""
            return rel.contains("PhoneClip", ignoreCase = true) ||
                name.startsWith("pc_", ignoreCase = true)
        }

        internal fun isManagedImage(relativePath: String?, displayName: String?): Boolean =
            isScreenshot(relativePath, displayName) || isPhoneClipImage(relativePath, displayName)

        internal fun extensionForMime(mimeType: String?, displayName: String?): String {
            val m = mimeType?.lowercase().orEmpty()
            val n = displayName?.lowercase().orEmpty()
            return when {
                m.contains("png") || n.endsWith(".png") -> "png"
                m.contains("webp") || n.endsWith(".webp") -> "webp"
                else -> "jpg"
            }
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
        val dateAddedSec: Long,
        val fromPc: Boolean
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
                Log.d("VIT", "screenshot onChange uri=$uri")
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
                if (c.count == 0) {
                    Log.d("VIT", "screenshot query returned 0 rows")
                }
                var scanned = 0
                while (c.moveToNext() && scanned < 8) {
                    scanned++
                    val name = if (idxName >= 0) c.getString(idxName) ?: "" else ""
                    val path = if (idxPath >= 0) c.getString(idxPath) ?: "" else ""
                    if (!isManagedImage(path, name)) continue
                    out.add(
                        Candidate(
                            id = if (idxId >= 0) c.getLong(idxId) else -1L,
                            displayName = name,
                            relativePath = path,
                            mimeType = if (idxMime >= 0) c.getString(idxMime) ?: "image/jpeg" else "image/jpeg",
                            isPending = if (idxPend >= 0) c.getInt(idxPend) else 0,
                            sizeBytes = if (idxSize >= 0) c.getLong(idxSize) else 0L,
                            dateAddedSec = if (idxDate >= 0) c.getLong(idxDate) else 0L,
                            fromPc = isPhoneClipImage(path, name)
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
        val top = queryTopScreenshots().firstOrNull()
        val nowSec = System.currentTimeMillis() / 1000L
        if (top == null || top.id <= lastCopiedId) {
            if (retryCount == 0) {
                Log.d("VIT", "screenshot check pending/empty top=${top?.id} last=$lastCopiedId")
            }
            if (retryCount < MAX_RETRIES) {
                scheduleCheck(retryCount = retryCount + 1, delayMs = PENDING_RETRY_MS)
            }
            return
        }

        // 書き込み途中（IS_PENDING=1 or size=0）は少し待って再確認する
        if ((top.isPending != 0 || top.sizeBytes <= 0L) && (nowSec - top.dateAddedSec) <= 30L) {
            if (retryCount < MAX_RETRIES) {
                scheduleCheck(retryCount = retryCount + 1, delayMs = PENDING_RETRY_MS)
            } else {
                Log.d("VIT", "screenshot pending timeout id=${top.id} pending=${top.isPending} size=${top.sizeBytes}")
            }
            return
        }
        if (!shouldAcceptCandidate(top.id, lastCopiedId, top.isPending, top.sizeBytes, top.dateAddedSec, nowSec)) {
            Log.d("VIT", "screenshot rejected id=${top.id} pending=${top.isPending} size=${top.sizeBytes} dt=${nowSec - top.dateAddedSec}")
            lastCopiedId = top.id
            return
        }

        lastCopiedId = top.id
        val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, top.id)
        val fpPair = copyToFileProviderUri(contentUri, top.id, top.mimeType, top.displayName, top.fromPc)
        val clipUri = fpPair?.first ?: contentUri
        val clipMime = fpPair?.second ?: top.mimeType.ifBlank { "image/jpeg" }
        val clipLabel = if (top.fromPc) InputAccessibilityService.PC_IMAGE_CLIP_LABEL else "Screenshot"
        mainHandler.post {
            try {
                val ok = InputAccessibilityService.setPrimaryImageClip(ctx, clipUri, clipMime, clipLabel)
                Log.d("VIT", "screenshot -> clipboard ok=$ok id=${top.id} fromPc=${top.fromPc} uri=$clipUri size=${top.sizeBytes}")
            } catch (e: Exception) {
                Log.d("VIT", "screenshot clipboard failed: ${e.message}")
            }
        }
        if (!top.fromPc) {
            uploadToPcClipboard(contentUri, top.mimeType, top.sizeBytes)
        }
    }

    private fun copyToFileProviderUri(
        contentUri: Uri,
        id: Long,
        mimeType: String,
        displayName: String,
        fromPc: Boolean
    ): Pair<Uri, String>? {
        return try {
            val ext = extensionForMime(mimeType, displayName)
            val resolvedMime = when (ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }
            val clipDir = java.io.File(ctx.cacheDir, "clip").apply { mkdirs() }
            val prefix = if (fromPc) "pc" else "shot"
            val outFile = java.io.File(clipDir, "${prefix}_${id}.$ext")
            ctx.contentResolver.openInputStream(contentUri)?.use { input ->
                val bytes = input.readBytes()
                if (bytes.isEmpty() || bytes.size > MAX_PC_UPLOAD_BYTES) return null
                outFile.writeBytes(bytes)
            } ?: return null
            clipDir.listFiles()
                ?.filter { it != outFile }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(1)
                ?.forEach { it.delete() }
            val fpUri = androidx.core.content.FileProvider.getUriForFile(
                ctx,
                "${ctx.packageName}.fileprovider",
                outFile
            )
            fpUri to resolvedMime
        } catch (e: Exception) {
            Log.d("VIT", "screenshot fileprovider copy failed: ${e.message}")
            null
        }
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
