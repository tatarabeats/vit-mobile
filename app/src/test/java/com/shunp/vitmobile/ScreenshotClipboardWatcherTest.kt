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
        org.junit.Assert.assertEquals("VIT_RESTORE_CLIP", InputAccessibilityService.RESTORE_IMAGE_CLIP_LABEL)
        org.junit.Assert.assertEquals("VIT_PC_CLIP", InputAccessibilityService.PC_IMAGE_CLIP_LABEL)
    }

    @Test
    fun phoneClipImageDetectionAndExtensionResolution() {
        assertTrue(ScreenshotClipboardWatcher.isPhoneClipImage("Pictures/PhoneClip/", "foo.png"))
        assertTrue(ScreenshotClipboardWatcher.isPhoneClipImage("Pictures/", "pc_20261218_150000.jpg"))
        assertFalse(ScreenshotClipboardWatcher.isPhoneClipImage("DCIM/Camera/", "IMG_001.jpg"))
        assertTrue(ScreenshotClipboardWatcher.isManagedImage("Pictures/PhoneClip/", "pc_1.png"))
        assertTrue(ScreenshotClipboardWatcher.isManagedImage("DCIM/Screenshots/", "Screenshot_1.jpg"))

        org.junit.Assert.assertEquals("png", ScreenshotClipboardWatcher.extensionForMime("image/png", "x"))
        org.junit.Assert.assertEquals("webp", ScreenshotClipboardWatcher.extensionForMime(null, "a.WEBP"))
        org.junit.Assert.assertEquals("jpg", ScreenshotClipboardWatcher.extensionForMime("image/jpeg", "a.jpg"))
    }

    @Test
    fun externalCopyDetectionAndFreshnessChecks() {
        assertTrue(InputAccessibilityService.isCopyActionLabel("コピー"))
        assertTrue(InputAccessibilityService.isCopyActionLabel("リンクアドレスをコピー"))
        assertTrue(InputAccessibilityService.isCopyActionLabel("Copy"))
        assertTrue(InputAccessibilityService.isCopyActionLabel("Copy link text"))
        assertTrue(InputAccessibilityService.isCopyActionLabel("切り取り"))
        assertFalse(InputAccessibilityService.isCopyActionLabel("貼り付け"))
        assertFalse(InputAccessibilityService.isCopyActionLabel("Paste"))
        assertFalse(InputAccessibilityService.isCopyActionLabel("コピーと貼り付けの長い説明文ですがボタンではありません。"))

        assertFalse(InputAccessibilityService.isCopyNotificationMessage("Chrome pasted from your clipboard"))
        assertFalse(InputAccessibilityService.isCopyNotificationMessage("自作ブラウザーがクリップボードから貼り付けました"))
        assertTrue(InputAccessibilityService.isCopyNotificationMessage("Copied to clipboard"))
        assertTrue(InputAccessibilityService.isCopyNotificationMessage("クリップボードにコピーしました"))

        assertFalse(InputAccessibilityService.shouldInvalidateImageClip(1500L, 2000L))
        assertTrue(InputAccessibilityService.shouldInvalidateImageClip(2001L, 2000L))
        assertTrue(InputAccessibilityService.isRememberedImageFresh(10_000L, 5_000L))
        assertFalse(InputAccessibilityService.isRememberedImageFresh(700_000L, 1_000L))
    }
}
