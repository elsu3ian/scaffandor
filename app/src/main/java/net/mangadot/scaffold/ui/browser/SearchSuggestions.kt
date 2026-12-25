package net.mangadot.scaffold.ui.browser

import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import net.mangadot.scaffold.engine.HttpClients
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * What the search engine thinks is being typed. This sends the words typed so far to it, so it's only
 * used once someone has turned it on, and never from an incognito tab. No cookies go along.
 */
object SearchSuggestions {

    private const val MAX_BYTES = 64L * 1024
    private const val TIMEOUT_SECONDS = 4L

    private val client by lazy {
        HttpClients.shared.newBuilder().callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    }

    /** Addresses are nobody's business but the site's, so what looks like one isn't sent. */
    fun mayAsk(query: String): Boolean =
        query.length > 1 && (' ' in query || query.none { it in "./:@\\" })

    /** Empty when there are none, or when the engine couldn't be reached. */
    suspend fun fetch(engine: SearchEngine, query: String, userAgent: String): List<String> {
        val address = engine.suggestAddress(query) ?: return emptyList()
        return suspendCancellableCoroutine { done ->
            val call = client.newCall(Request.Builder().url(address).header("User-Agent", userAgent).build())
            done.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = done.resume(emptyList())

                override fun onResponse(call: Call, response: Response) {
                    val found = response.use {
                        runCatching {
                            if (!it.isSuccessful) return@runCatching emptyList()
                            parse(String(HttpClients.readBoundedBytes(it.body!!, MAX_BYTES), Charsets.UTF_8))
                        }.getOrDefault(emptyList())
                    }
                    done.resume(found)
                }
            })
        }
    }

    /** The form every engine here answers in: `["what was typed", ["a suggestion", "another"]]`. */
    fun parse(json: String): List<String> = runCatching {
        JsonParser.parseString(json).asJsonArray[1].asJsonArray
            .filter { it.isJsonPrimitive }.map { it.asString.trim() }.filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())
}
