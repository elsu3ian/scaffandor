package net.mangadot.scaffold.ui.browser

import net.mangadot.scaffold.data.db.entity.BrowserHistoryEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A page the address box can suggest, from history or bookmarks. */
data class KnownPage(val url: String, val title: String, val bookmarked: Boolean = false)

/** Addresses and lists of pages, the way the browser shows them. Free of Android classes, so unit tests reach all of it. */
object PageText {

    private const val DAY_MS = 24 * 60 * 60 * 1000.0
    // How long a visit takes to count for half as much towards the most used sites
    private const val HALF_LIFE_DAYS = 7.0

    private fun authority(url: String): String =
        url.substringAfter("://", "").takeWhile { it != '/' && it != '?' && it != '#' && it != '\\' }
            // Anything before an @ is a user name, which a page could dress up as another site
            .substringAfterLast('@')

    /** The site as the address bar names it: "www." and the port tell nobody anything. */
    fun site(url: String): String {
        val authority = authority(url).lowercase(Locale.ROOT)
        // An IPv6 address is full of colons of its own
        val host = if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')
        return host.removePrefix("www.")
    }

    /** The site's front page. */
    fun home(url: String): String = url.substringBefore("://") + "://" + authority(url) + "/"

    /** The address without what two spellings of the same page differ in. */
    fun plain(url: String): String =
        url.substringAfter("://").removePrefix("www.").removeSuffix("/")

    fun samePage(a: String, b: String) = plain(a) == plain(b)

    fun isSecure(url: String) = url.startsWith("https://", ignoreCase = true)

    /** What a page is called where it's listed. */
    fun title(url: String, title: String) = title.ifBlank { site(url).ifEmpty { url } }

    /**
     * Pages with every word of [query] in their address or title, the likeliest first: a site that
     * starts with what's typed, then a title that does, then the rest. [pages] come newest first, and
     * keep that order within each group.
     */
    fun suggest(query: String, pages: List<KnownPage>, limit: Int): List<KnownPage> {
        val words = query.trim().lowercase(Locale.ROOT)
            .removePrefix("https://").removePrefix("http://").removePrefix("www.")
            .split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return pages.distinctBy { plain(it.url) }.take(limit)
        return pages.mapNotNull { page ->
            val address = plain(page.url).lowercase(Locale.ROOT)
            val title = page.title.lowercase(Locale.ROOT)
            if (words.any { it !in address && it !in title }) return@mapNotNull null
            val first = words.first()
            val rank = when {
                address.startsWith(first) -> 0
                title.startsWith(first) || " $first" in title -> 1
                first in site(page.url) -> 2
                else -> 3
            }
            // A bookmark was kept on purpose, so it beats a page of the same rank
            (rank * 2 + if (page.bookmarked) 0 else 1) to page
        }.sortedBy { it.first }.map { it.second }.distinctBy { plain(it.url) }.take(limit)
    }

    /** The sites visited most, with old visits counting for less. */
    fun topSites(visits: List<BrowserHistoryEntity>, now: Long, hidden: Set<String>, limit: Int): List<KnownPage> =
        visits.groupBy { site(it.url) }
            .filterKeys { it.isNotEmpty() && it !in hidden }
            .map { (_, pages) ->
                val score = pages.sumOf { visit ->
                    val days = ((now - visit.visitedAt) / DAY_MS).coerceAtLeast(0.0)
                    Math.pow(0.5, days / HALF_LIFE_DAYS)
                }
                score to pages.maxBy { it.visitedAt }
            }
            .sortedByDescending { it.first }
            .take(limit)
            .map { (_, latest) -> KnownPage(home(latest.url), site(latest.url)) }

    /** The heading a visit goes under in history. */
    fun day(visitedAt: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val date: LocalDate = Instant.ofEpochMilli(visitedAt).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when {
            !date.isBefore(today) -> "Today"
            date == today.minusDays(1) -> "Yesterday"
            date.year == today.year -> date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", locale))
            else -> date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale))
        }
    }
}
