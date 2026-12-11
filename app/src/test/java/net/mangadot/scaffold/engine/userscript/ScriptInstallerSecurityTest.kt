package net.mangadot.scaffold.engine.userscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptInstallerSecurityTest {

    @Test
    fun requiresHttpsForUpdates() {
        assertTrue(ScriptInstaller.isSafeUpdateUrl("https://greasyfork.org/scripts/1/code/a.user.js"))
        assertFalse(ScriptInstaller.isSafeUpdateUrl("http://greasyfork.org/scripts/1/code/a.user.js"))
        assertFalse(ScriptInstaller.isSafeUpdateUrl("javascript:alert(1)"))
        assertFalse(ScriptInstaller.isSafeUpdateUrl("file:///sdcard/evil.user.js"))
    }

    @Test
    fun detectsGrantAndConnectEscalation() {
        val current = UserscriptMeta(
            grants = listOf("GM_getValue", "GM_setValue"),
            connects = listOf("api.example.com")
        )
        val benign = UserscriptMeta(
            grants = listOf("GM_getValue", "none"),
            connects = listOf("API.EXAMPLE.COM")
        )
        assertFalse(ScriptInstaller.permissionDiff(current, benign).requiresApproval)

        val escalatedGrant = UserscriptMeta(
            grants = listOf("GM_getValue", "GM_setValue", "GM_xmlhttpRequest"),
            connects = listOf("api.example.com")
        )
        val grantDiff = ScriptInstaller.permissionDiff(current, escalatedGrant)
        assertTrue(grantDiff.requiresApproval)
        assertEquals(listOf("GM_xmlhttpRequest"), grantDiff.addedGrants)

        val escalatedHost = UserscriptMeta(
            grants = listOf("GM_getValue"),
            connects = listOf("api.example.com", "evil.example.org")
        )
        val hostDiff = ScriptInstaller.permissionDiff(current, escalatedHost)
        assertTrue(hostDiff.requiresApproval)
        assertEquals(listOf("evil.example.org"), hostDiff.addedConnects)

        val droppedConnectRestriction = UserscriptMeta(
            grants = listOf("GM_getValue"),
            connects = emptyList()
        )
        val dropDiff = ScriptInstaller.permissionDiff(current, droppedConnectRestriction)
        assertTrue(dropDiff.requiresApproval)
        assertTrue(dropDiff.widenedConnectToAll)

        val wildcardConnect = UserscriptMeta(
            grants = listOf("GM_getValue"),
            connects = listOf("*")
        )
        val wildcardDiff = ScriptInstaller.permissionDiff(current, wildcardConnect)
        assertTrue(wildcardDiff.requiresApproval)
        assertTrue(wildcardDiff.widenedConnectToAll)
    }
}
