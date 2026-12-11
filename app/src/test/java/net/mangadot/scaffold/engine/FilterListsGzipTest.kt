package net.mangadot.scaffold.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FilterListsGzipTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun compressesAndReadsBackIdentically() {
        val sample = (1..200).joinToString("\n") { "||ads-$it.example.com^" }.toByteArray(Charsets.UTF_8)
        val plain = File(temp.root, "easylist.txt").apply { writeBytes(sample) }
        val gz = File(temp.root, "easylist.txt.gz")

        FilterLists.compressFileToGzip(plain, gz)

        assertTrue("Gzip file should be significantly smaller than plain text", gz.length() < plain.length() / 2)
        assertArrayEquals(sample, FilterLists.readAutoBytes(gz))
        assertArrayEquals(sample, FilterLists.readAutoBytes(plain))
    }
}
