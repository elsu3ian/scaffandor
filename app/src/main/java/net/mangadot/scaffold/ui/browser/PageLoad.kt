package net.mangadot.scaffold.ui.browser

import android.webkit.WebViewClient

/** Why a page didn't open, in words that say what to do about it. */
data class PageError(val url: String, val kind: Kind, val code: String = "") {

    enum class Kind { OFFLINE, NOT_FOUND, TOO_SLOW, REFUSED, UNSAFE, OTHER }

    private val site: String
        get() = PageText.site(url).ifEmpty { "This site" }

    val title: String
        get() = when (kind) {
            Kind.OFFLINE -> "You're offline"
            Kind.NOT_FOUND -> "Can't find this site"
            Kind.TOO_SLOW -> "This is taking too long"
            Kind.REFUSED -> "This site didn't answer"
            Kind.UNSAFE -> "This site isn't safe to open"
            Kind.OTHER -> "This page didn't open"
        }

    val message: String
        get() = when (kind) {
            Kind.OFFLINE -> "Check your Wi-Fi or mobile data, then try again."
            Kind.NOT_FOUND -> "There's no site at $site. Check the address for a typing mistake."
            Kind.TOO_SLOW -> "$site took too long to answer. It may be busy, or your connection may be slow."
            Kind.REFUSED -> "$site may be down, or something on your network may be blocking it."
            Kind.UNSAFE -> "$site couldn't prove who it is, so someone could be reading what you send. Check that your phone's date and time are right."
            Kind.OTHER -> "Something went wrong while opening $site."
        }

    companion object {

        /** [description] is Chromium's own name for the error, such as "net::ERR_TIMED_OUT". */
        fun of(url: String, code: Int, description: String, online: Boolean): PageError {
            val kind = when {
                !online || "INTERNET_DISCONNECTED" in description -> Kind.OFFLINE
                "ERR_CERT" in description || code == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> Kind.UNSAFE
                code == WebViewClient.ERROR_HOST_LOOKUP -> Kind.NOT_FOUND
                code == WebViewClient.ERROR_TIMEOUT -> Kind.TOO_SLOW
                code == WebViewClient.ERROR_CONNECT -> Kind.REFUSED
                else -> Kind.OTHER
            }
            return PageError(url, kind, description.removePrefix("net::"))
        }
    }
}

/**
 * How far one tab's page has come. WebView reports a failure first and then commits an error page of
 * its own, which looks like any other page arriving, so the failure has to be remembered until the
 * browser next sets off somewhere.
 */
class PageLoad {

    var loading = false
        private set

    /** Shown over the page until another one arrives, so trying again doesn't uncover WebView's own error. */
    var error: PageError? = null
        private set

    /** Where the tab is on its way to, or stands. */
    var target: String = ""
        private set

    /** Whether the last page to set off failed, which keeps its address out of history. */
    var failed = false
        private set

    fun setOff(url: String?) {
        if (!url.isNullOrEmpty()) target = url
        failed = false
        loading = true
    }

    fun started(url: String) {
        target = url
        loading = !failed
    }

    fun fail(error: PageError) {
        this.error = error
        failed = true
        loading = false
    }

    /** A page is on screen. Returns whether it took the place of an error. */
    fun arrived(): Boolean {
        if (failed || error == null) return false
        error = null
        return true
    }

    fun finished() {
        loading = false
    }

    /** Back on the start page. */
    fun reset() {
        error = null
        failed = false
        loading = false
        target = ""
    }
}
