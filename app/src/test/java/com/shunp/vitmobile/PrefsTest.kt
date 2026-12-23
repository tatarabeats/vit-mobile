package com.shunp.vitmobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefsTest {
    private val own = "com.shunp.vitmobile"

    @Test
    fun defaultEmptyExcludeListEnablesAutoEnterForAllApps() {
        assertTrue(Prefs.isAutoEnterTarget(true, "ai.sakana.app", "", own))
        assertTrue(Prefs.isAutoEnterTarget(true, "com.example.newchat", "", own))
        assertTrue(Prefs.isAutoEnterTarget(true, "com.brave.browser_shunpei", "", own))
    }

    @Test
    fun excludedPackagesAreBlockedCaseInsensitively() {
        val excl = "com.example.SkipMe\n jp.ne.line.android \n"
        assertFalse(Prefs.isAutoEnterTarget(true, "com.example.skipme", excl, own))
        assertFalse(Prefs.isAutoEnterTarget(true, "JP.NE.LINE.ANDROID", excl, own))
        assertTrue(Prefs.isAutoEnterTarget(true, "ai.sakana.app", excl, own))
    }

    @Test
    fun ownPackageAndBlankAreAlwaysBlocked() {
        assertFalse(Prefs.isAutoEnterTarget(true, own, "", own))
        assertFalse(Prefs.isAutoEnterTarget(true, "COM.SHUNP.VITMOBILE", "", own))
        assertFalse(Prefs.isAutoEnterTarget(true, "", "", own))
        assertFalse(Prefs.isAutoEnterTarget(true, "   ", "", own))
        assertFalse(Prefs.isAutoEnterTarget(true, null, "", own))
        assertFalse(Prefs.isAutoEnterAppTarget(own, "", own))
        assertFalse(Prefs.isAutoEnterAppTarget(null, "", own))
    }

    @Test
    fun globalDisabledOverridesEmptyExcludeList() {
        assertFalse(Prefs.isAutoEnterTarget(false, "ai.sakana.app", "", own))
        assertFalse(Prefs.isAutoEnterTarget(false, "com.anthropic.claude", "", own))
        // isAutoEnterAppTarget は全体スイッチに関係なく除外リストのみ見る
        assertTrue(Prefs.isAutoEnterAppTarget("ai.sakana.app", "", own))
        assertFalse(Prefs.isAutoEnterAppTarget("ai.sakana.app", "ai.sakana.app", own))
    }
}
