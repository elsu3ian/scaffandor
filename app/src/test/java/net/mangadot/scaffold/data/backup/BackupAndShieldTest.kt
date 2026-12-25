package net.mangadot.scaffold.data.backup

import com.google.gson.Gson
import net.mangadot.scaffold.engine.ShieldSites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupAndShieldTest {

    @Test
    fun shieldSiteNormalizesHost() {
        assertEquals("example.com", ShieldSites.site("WWW.Example.COM"))
        assertEquals("", ShieldSites.site(null))
    }

    @Test
    fun v1BackupJsonDeserializesWithNullV2Fields() {
        val v1Json = """
            {
              "format": "scraffold-backup",
              "version": 1,
              "webApps": [],
              "scripts": []
            }
        """.trimIndent()
        val parsed = Gson().fromJson(v1Json, BackupManager.BackupFile::class.java)
        assertEquals(1, parsed.version)
        assertNull(parsed.userFilters)
        assertNull(parsed.shieldOffSites)
        assertNull(parsed.customTabBrowser)
        assertNull(parsed.customTabApps)
        assertNull(parsed.ownLoginApps)
    }

    @Test
    fun readsBackupsUnderAnotherName() {
        val backup = BackupManager.BackupFile(settings = mapOf("other_text_zoom" to mapOf("app" to 120), "unrelated" to mapOf("x" to 1)))

        val own = BackupManager.asOwn(backup, "other-backup")!!
        assertEquals(setOf("scraffold_text_zoom", "unrelated"), own.settings.keys)
        assertEquals("scraffold-backup", own.format)

        assertNull(BackupManager.asOwn(backup, null))
        assertNull(BackupManager.asOwn(backup, "something else"))
    }
}
