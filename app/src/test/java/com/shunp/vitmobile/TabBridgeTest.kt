package com.shunp.vitmobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabBridgeTest {
    @Test
    fun parsePcBrowserOpen_usesHeliumOpenWhenPresent() {
        assertTrue(TabBridge.parsePcBrowserOpen("""{"ext_ws_connected":false,"helium_open":true}"""))
        assertFalse(TabBridge.parsePcBrowserOpen("""{"ext_ws_connected":true,"helium_open":false}"""))
    }

    @Test
    fun parsePcBrowserOpen_fallsBackToExtWsForLegacyServer() {
        assertTrue(TabBridge.parsePcBrowserOpen("""{"ext_ws_connected":true}"""))
        assertFalse(TabBridge.parsePcBrowserOpen("""{"ext_ws_connected":false}"""))
    }

    @Test
    fun parsePcBrowserOpen_returnsFalseOnInvalidJson() {
        assertFalse(TabBridge.parsePcBrowserOpen("not-json"))
        assertFalse(TabBridge.parsePcBrowserOpen(""))
    }
}
