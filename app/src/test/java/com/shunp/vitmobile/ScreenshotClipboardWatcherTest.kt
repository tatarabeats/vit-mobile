package com.shunp.vitmobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotClipboardWatcherTest {
    @Test
    fun isScreenshotDetectsFolderAndFilenameIgnoringCase() {
        assertTrue(ScreenshotClipboardWatcher.isScreenshot("DCIM/Screenshots/", "foo.jpg"))
        assertTrue(ScreenshotClipboardWatcher.isScreenshot("Pictures/screenshots", "bar.png"))
        assertTrue(ScreenshotClipboardWatcher.isScreenshot("Download/", "Screenshot_20261216_175130.jpg"))
        assertTrue(ScreenshotClipboardWatcher.isScreenshot(null, "screenshot_123.png"))
        assertFalse(ScreenshotClipboardWatcher.isScreenshot("DCIM/Camera/", "20261216_175130.jpg"))
        assertFalse(ScreenshotClipboardWatcher.isScreenshot(null, null))
    }

    @Test
    fun shouldAcceptCandidateEnforcesIdPendingSizeAndRecency() {
        val now = 1_797_411_100L
        assertTrue(
            ScreenshotClipboardWatcher.shouldAcceptCandidate(
                id = 200L, lastCopiedId = 199L, isPending = 0,
                sizeBytes = 274_344L, dateAddedSec = now - 2L, nowSec = now
            )
        )
        // 重複ID
        assertFalse(
            ScreenshotClipboardWatcher.shouldAcceptCandidate(
                id = 199L, lastCopiedId = 199L, isPending = 0,
                sizeBytes = 274_344L, dateAddedSec = now - 1L, nowSec = now
            )
        )
        // 書き込み中 (isPending=1)
        assertFalse(
            ScreenshotClipboardWatcher.shouldAcceptCandidate(
                id = 200L, lastCopiedId = 199L, isPending = 1,
                sizeBytes = 274_344L, dateAddedSec = now - 1L, nowSec = now
            )
        )
        // 0バイト
        assertFalse(
            ScreenshotClipboardWatcher.shouldAcceptCandidate(
                id = 200L, lastCopiedId = 199L, isPending = 0,
                sizeBytes = 0L, dateAddedSec = now - 1L, nowSec = now
            )
        )
        // 30秒以上前の古いファイル
        assertFalse(
            ScreenshotClipboardWatcher.shouldAcceptCandidate(
                id = 200L, lastCopiedId = 199L, isPending = 0,
                sizeBytes = 274_344L, dateAddedSec = now - 45L, nowSec = now
            )
        )
    }

    @Test
    fun tempPasteLabelIsStableAndNonBlank() {
        org.junit.Assert.assertEquals("VIT_TEMP_PASTE", InputAccessibilityService.TEMP_PASTE_LABEL)
    }
}
