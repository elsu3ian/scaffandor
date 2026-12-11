package net.mangadot.scaffold.engine.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CacheManagerTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun webViewCacheAllowlistPreservesLoginsAndCollectsSafeCaches() {
        val webViewRoot = temp.newFolder("app_webview")
        val defaultProfile = File(webViewRoot, "Default").apply { mkdirs() }
        val appProfile = File(webViewRoot, "app_123").apply { mkdirs() }

        // Login-critical storage that must NEVER be touched
        val cookies = File(defaultProfile, "Cookies").apply { writeText("session=abc") }
        val localStorage = File(defaultProfile, "Local Storage/leveldb").apply { mkdirs() }
        val localStorageFile = File(localStorage, "000001.ldb").apply { writeText("jwt") }
        val indexedDb = File(appProfile, "IndexedDB/https_matrix.org_0.indexeddb.leveldb").apply { mkdirs() }
        val indexedDbFile = File(indexedDb, "keys.ldb").apply { writeText("e2ee") }
        val sessionStorage = File(defaultProfile, "Session Storage").apply { mkdirs() }
        val sessionFile = File(sessionStorage, "s.ldb").apply { writeText("sess") }

        // Cache-only storage that SHOULD be collected and cleared
        val swCache = File(defaultProfile, "Service Worker/CacheStorage/chunk1").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(4096))
        }
        val gpuCache = File(defaultProfile, "GPUCache/data_0").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(2048))
        }
        val appSwCache = File(appProfile, "Service Worker/ScriptCache/s1").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(1024))
        }
        val blobStorage = File(appProfile, "blob_storage/b1").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(512))
        }

        val safeDirs = CacheManager.collectSafeWebViewCacheDirs(webViewRoot)
        val totalSafeBytes = safeDirs.sumOf { CacheManager.getFolderSize(it) }
        assertEquals(4096L + 2048L + 1024L + 512L, totalSafeBytes)

        safeDirs.forEach { CacheManager.deleteContents(it) }

        // Cache-only files deleted
        assertFalse(swCache.exists())
        assertFalse(gpuCache.exists())
        assertFalse(appSwCache.exists())
        assertFalse(blobStorage.exists())

        // Login-critical files completely untouched
        assertTrue(cookies.exists())
        assertTrue(localStorageFile.exists())
        assertTrue(indexedDbFile.exists())
        assertTrue(sessionFile.exists())
    }

    @Test
    fun protectedShieldCacheDirIsNeverMeasuredOrDeleted() {
        val cacheDir = temp.newFolder("cache")
        val httpCache = File(cacheDir, "WebView/Default/HTTP Cache/data").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(3000))
        }
        val shieldDir = File(cacheDir, CacheManager.PROTECTED_CACHE_DIR).apply { mkdirs() }
        val shieldDat = File(shieldDir, "main.dat").apply { writeBytes(ByteArray(9000)) }

        assertEquals(3000L, CacheManager.getFolderSize(cacheDir, skipChildName = CacheManager.PROTECTED_CACHE_DIR))

        CacheManager.deleteContents(cacheDir, skipChildName = CacheManager.PROTECTED_CACHE_DIR)
        assertFalse(httpCache.exists())
        assertTrue(shieldDat.exists())
    }
}
