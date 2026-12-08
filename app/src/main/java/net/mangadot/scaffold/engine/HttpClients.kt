package net.mangadot.scaffold.engine

import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp client so connection and thread pools are reused across WebApps, browser tabs,
 * filter list updates, and app update checks instead of leaking a fresh pool per instance.
 */
object HttpClients {

    val shared: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Reads [body] into memory up to [maxBytes], aborting before an oversized response can OOM the app. */
    fun readBoundedBytes(body: ResponseBody, maxBytes: Long): ByteArray {
        val declared = body.contentLength()
        if (declared > maxBytes) {
            throw IOException("Response exceeds ${maxBytes / (1024 * 1024)} MB limit")
        }
        val initial = if (declared in 1..65536) declared.toInt() else 8192
        val output = ByteArrayOutputStream(initial)
        val buffer = ByteArray(8192)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException("Response exceeds ${maxBytes / (1024 * 1024)} MB limit")
                }
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }
}
