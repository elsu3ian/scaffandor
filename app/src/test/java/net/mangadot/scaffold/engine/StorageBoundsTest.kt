package net.mangadot.scaffold.engine

import net.mangadot.scaffold.engine.userscript.ScriptInstaller
import net.mangadot.scaffold.ui.about.Updates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageBoundsTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun prunesStaleScriptDependenciesWhileKeepingExpectedAndValues() {
        val dir = temp.newFolder("script_abc")
        val keepReq = File(dir, "require_aaa").apply { writeText("keep") }
        val staleReq = File(dir, "require_bbb").apply { writeText("old") }
        val keepRes = File(dir, "resource_ccc").apply { writeText("keep") }
        val staleRes = File(dir, "resource_ddd").apply { writeText("old") }
        val valueFile = File(dir, "value_eee").apply { writeText("user-data") }

        val removed = ScriptInstaller.pruneStaleDeps(dir, setOf("require_aaa", "resource_ccc"))
        assertEquals(2, removed)
        assertTrue(keepReq.exists())
        assertTrue(keepRes.exists())
        assertTrue(valueFile.exists())
        assertFalse(staleReq.exists())
        assertFalse(staleRes.exists())
    }

    @Test
    fun enforcesScriptValueAndTotalQuotas() {
        assertTrue(ScriptInstaller.fitsInValueQuota(1024, 0L))
        assertFalse(ScriptInstaller.fitsInValueQuota(ScriptInstaller.MAX_VALUE_BYTES + 1, 0L))
        assertFalse(
            ScriptInstaller.fitsInValueQuota(
                1024,
                ScriptInstaller.MAX_SCRIPT_STORAGE_BYTES - 512
            )
        )
    }

    @Test
    fun prunesOrphanIconsWithoutDeletingDigitEndingUuids() {
        val dir = temp.newFolder("icons")
        val digitUuid = "550e8400-e29b-41d4-a716-446655440000"
        val validPng = File(dir, "$digitUuid.png").apply { writeBytes(ByteArray(16)) }
        val validWebp = File(dir, "$digitUuid-256.webp").apply { writeBytes(ByteArray(16)) }
        val validMarker = File(dir, "$digitUuid.custom").apply { writeBytes(ByteArray(0)) }
        val orphanWebp = File(dir, "dead-app-id-384.webp").apply { writeBytes(ByteArray(16)) }
        val orphanPng = File(dir, "dead-app-id.png").apply { writeBytes(ByteArray(16)) }

        val removed = AppIcons.pruneOrphansInDir(dir, setOf(digitUuid))
        assertEquals(2, removed)
        assertTrue(validPng.exists())
        assertTrue(validWebp.exists())
        assertTrue(validMarker.exists())
        assertFalse(orphanWebp.exists())
        assertFalse(orphanPng.exists())
    }

    @Test
    fun cleansOldAndCurrentUpdateApksOnly() {
        val current = Updates.versionCodeOf("1.1.0-beta")!!
        assertTrue(Updates.shouldDeleteUpdateApk("Scaffandor-v1.0.3-beta.apk", current))
        assertTrue(Updates.shouldDeleteUpdateApk("Scaffandor-v1.1.0-beta.apk", current))
        assertFalse(Updates.shouldDeleteUpdateApk("Scaffandor-v1.1.0.apk", current))
        assertFalse(Updates.shouldDeleteUpdateApk("Scaffandor-v1.2.0-beta.apk", current))
        assertTrue(Updates.shouldDeleteUpdateApk("Scraffold-v1.1.0-beta.apk", current))
        assertFalse(Updates.shouldDeleteUpdateApk("Scraffold-v1.2.0-beta.apk", current))
        assertFalse(Updates.shouldDeleteUpdateApk("other-file.apk", current))
    }
}
