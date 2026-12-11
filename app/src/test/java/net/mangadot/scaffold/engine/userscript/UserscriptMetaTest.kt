package net.mangadot.scaffold.engine.userscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserscriptMetaTest {

    @Test
    fun parsesMetadataAndMatchesUrls() {
        val code = """
            // ==UserScript==
            // @name         Demo Script
            // @namespace    https://example.com
            // @version      1.2.3
            // @match        https://*.example.com/app/*
            // @exclude      https://admin.example.com/*
            // @grant        GM_getValue
            // @grant        GM_xmlhttpRequest
            // @connect      api.example.com
            // @updateURL    https://example.com/demo.meta.js
            // @downloadURL  https://example.com/demo.user.js
            // @noframes
            // ==/UserScript==
            console.log("hi");
        """.trimIndent()

        val meta = UserscriptMeta.parse(code)
        assertEquals("Demo Script", meta.name)
        assertEquals("1.2.3", meta.version)
        assertEquals(listOf("GM_getValue", "GM_xmlhttpRequest"), meta.grants)
        assertEquals(listOf("api.example.com"), meta.connects)
        assertEquals("https://example.com/demo.meta.js", meta.updateUrl)
        assertEquals("https://example.com/demo.user.js", meta.downloadUrl)
        assertTrue(meta.noframes)

        assertTrue(meta.appliesTo("https://example.com/app/home"))
        assertTrue(meta.appliesTo("https://sub.example.com/app/123"))
        assertFalse(meta.appliesTo("https://admin.example.com/app/123"))
        assertFalse(meta.appliesTo("https://other.org/app/123"))
    }

    @Test
    fun updatesHeaderValuesInPlace() {
        val original = """
            // ==UserScript==
            // @name         Test
            // @match        https://old.example/*
            // ==/UserScript==
            alert(1);
        """.trimIndent()

        val updated = UserscriptMeta.withHeaderValues(original, "match", listOf("https://new.example/*"))
        val meta = UserscriptMeta.parse(updated)
        assertEquals(listOf("https://new.example/*"), meta.matches)
        assertTrue(meta.appliesTo("https://new.example/page"))
        assertFalse(meta.appliesTo("https://old.example/page"))
    }
}
