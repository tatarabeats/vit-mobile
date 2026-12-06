package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SecureLabelsTest {
    private val labels = mapOf("Vpass" to "com.smbc_card.vpass", "楽天カード" to "jp.co.rakuten.kc.rakutencardapp.android")

    @Test fun exactLabel() = assertEquals("com.smbc_card.vpass", SecureLabels.match(labels, listOf("Vpass")))
    @Test fun labelWithBadge() = assertEquals("com.smbc_card.vpass", SecureLabels.match(labels, listOf("Vpass, 新着通知 1件")))
    @Test fun otherAppIgnored() = assertNull(SecureLabels.match(labels, listOf("Vpassport"), ))
    @Test fun unrelated() = assertNull(SecureLabels.match(labels, listOf("Chrome", "")))
    @Test fun japaneseLabel() = assertEquals("jp.co.rakuten.kc.rakutencardapp.android", SecureLabels.match(labels, listOf("楽天カード")))
}
