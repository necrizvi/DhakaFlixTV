package com.dhakaflix.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Network layer. Plain HTTP on private LAN IPs; handles errors gracefully.
 * Only talks to the user-configured home URL and the hosts it links to.
 */
object Repo {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    class HttpException(val code: Int, message: String) : Exception(message)

    private const val UA = "DhakaFlixTV/1.0"

    /**
     * Hard cap on any fetched page body. fetch() is ONLY ever used for h5ai
     * directory HTML; if the server answers with something bigger (a binary
     * file, a runaway response) we abort instead of buffering it into memory.
     */
    private const val MAX_PAGE_BYTES = 8L * 1024 * 1024

    /** Fetch a page body as string. Throws HttpException with the HTTP code on failure. */
    suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw HttpException(resp.code, "HTTP ${resp.code}")
            val body = resp.body ?: throw HttpException(resp.code, "empty body")
            val declared = body.contentLength()
            if (declared > MAX_PAGE_BYTES) {
                throw HttpException(resp.code, "response too large (${declared} bytes) — not a directory page")
            }
            // stream with a hard cap; a server may lie about contentLength
            val out = java.io.ByteArrayOutputStream(minOf(declared.coerceAtLeast(0), 1L shl 20).toInt())
            val buf = ByteArray(64 * 1024)
            var total = 0L
            body.byteStream().use { src ->
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_PAGE_BYTES) {
                        throw HttpException(resp.code, "response too large — not a directory page")
                    }
                    out.write(buf, 0, n)
                }
            }
            out.toString("UTF-8")
        }
    }

    /** Fetch limited to the first ~64KB — enough to find the h5ai #fallback markup. */
    suspend fun probeH5ai(url: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).header("User-Agent", UA).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val buf = ByteArray(65536)
                val src = resp.body?.byteStream() ?: return@use false
                var n = 0
                while (n < buf.size) {
                    val r = src.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                val text = String(buf, 0, n, Charsets.UTF_8)
                text.contains("id=\"fallback\"") || Parsers.isH5aiPage(text)
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Load the home page and verify each category link actually leads to an
     * h5ai directory. Non-directory links (youtube etc.) are hidden.
     */
    suspend fun loadHome(homeUrl: String): List<Category> {
        val html = fetch(homeUrl)
        val candidates = Parsers.parseHomePage(html, homeUrl)
        val verified = coroutineScope {
            candidates.map { c ->
                async {
                    if (probeH5ai(c.url)) c else null
                }
            }.awaitAll().filterNotNull()
        }
        return verified
    }

    /**
     * Load a directory listing. Zero-cache build: ALWAYS fetched fresh from
     * the server — no memory LRU, no disk store, no stale fallback.
     */
    suspend fun loadListing(url: String, force: Boolean = false): Listing =
        fetchAndParse(url)

    /** Direct server fetch + h5ai parse (single code path, no cache layers). */
    private suspend fun fetchAndParse(url: String): Listing {
        val html = fetch(url)
        if (!Parsers.isH5aiPage(html)) throw HttpException(-1, "not an h5ai directory")
        return Parsers.parseListing(html, url)
    }
}
