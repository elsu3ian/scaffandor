package net.mangadot.scaffold.engine.userscript

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GmBridgeGrantsTest {

    @Test
    fun enforcesTampermonkey5GrantsStrictly() {
        val batchMeta = UserscriptMeta(grants = listOf("GM_getValues", "GM.setValues", "GM.getResourceUrl", "GM.xmlHttpRequest"))
        assertTrue(GmBridge.hasGrant(batchMeta, "getValues"))
        assertTrue(GmBridge.hasGrant(batchMeta, "setValues"))
        assertFalse(GmBridge.hasGrant(batchMeta, "deleteValues"))
        assertFalse(GmBridge.hasGrant(batchMeta, "getValue"))
        assertTrue(GmBridge.hasGrant(batchMeta, "resourceUrl"))
        assertTrue(GmBridge.hasGrant(batchMeta, "xhr"))
        assertTrue(GmBridge.hasGrant(batchMeta, "xhrAbort"))
        assertTrue(GmBridge.hasGrant(batchMeta, "log"))
        assertFalse(GmBridge.hasGrant(batchMeta, "download"))
    }
}
