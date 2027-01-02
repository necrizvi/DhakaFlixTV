package com.dhakaflix.tv.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale

/** A link on the home page leading to a category directory. */
data class Category(val group: String, val name: String, val url: String)

enum class EntryKind { PARENT, FOLDER, FILE }

/** One row of an h5ai directory listing. */
data class Entry(
    val kind: EntryKind,
    val name: String,
    val url: String,
    val dateMs: Long?,          // epoch millis, null when absent
    val dateRaw: String,        // original "yyyy-MM-dd HH:mm" text (may be blank)
    val sizeBytes: Long?,       // null for folders / blank
    val sizeRaw: String
)

data class Listing(val url: String, val entries: List<Entry>)

data class MovieInfo(
    val title: String,
    val year: String?,
    val quality: String?,   // e.g. 720p / 1080p
    val source: String?,    // e.g. AMZN, NF, DSNP, WEBRip
    val dualAudio: Boolean,
    val parsed: Boolean
)

object Parsers {

    private val VIDEO_EXT = setOf("mkv", "mp4", "avi", "ts", "mov", "wmv", "flv", "webm", "m4v", "m2ts", "mpg", "mpeg", "3gp")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    private val SUBTITLE_EXT = setOf("srt", "ass", "ssa", "vtt", "sub")

    fun isVideo(name: String) = extOf(name) in VIDEO_EXT
    fun isImage(name: String) = extOf(name) in IMAGE_EXT
    fun isSubtitle(name: String) = extOf(name) in SUBTITLE_EXT
    fun extOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0) "" else name.substring(dot + 1).lowercase(Locale.US)
    }

    /** Decode %xx in a single path segment without touching encoded specials twice. */
    fun decodePercent(segment: String): String = try {
        java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        segment
    }

    // ------------------------------------------------------------------ home

    /**
     * Parse the custom DhakaFlix home page.
     * Group names come from the navbar dropdown headings; "h7" grid links are
     * grouped under the nearest preceding heading text (fallback "Collection").
     * Links are de-duplicated by absolute URL. Non-directory / junk links
     * (youtube, mailto, "#", relative site chrome) are dropped.
     *
     * Selector note: the anchors are matched with plain "a" (NOT an
     * attribute-filtered anchor selector) on purpose — anchors without an
     * href are already dropped by [addCandidate], so the behaviour is
     * identical, and the source stays byte-safe for the text-only GitHub
     * upload path (which eats bracket-letter sequences inside attribute
     * selectors). A mangled selector of exactly that kind shipped once and
     * crashed the app at startup with a Jsoup SelectorParseException.
     */
    fun parseHomePage(html: String, baseUrl: String): List<Category> {
        val doc: Document = Jsoup.parse(html, baseUrl)
        val base: HttpUrl = baseUrl.toHttpUrlOrNull() ?: return emptyList()
        val seen = LinkedHashMap<String, Category>()

        // 1) navbar dropdowns: <li> whose direct <a> is a dropdown-toggle
        for (li in doc.select("li:has(> a.dropdown-toggle)")) {
            val head = li.selectFirst("> a.dropdown-toggle") ?: continue
            val group = head.ownText().trim().ifEmpty { "Categories" }
            for (a in li.select("ul.dropdown-menu a")) {
                addCandidate(seen, base, group, a)
            }
        }
        // 2) MOVIE COLLECTION grid: <h7><a> links, plus any other plain anchors
        for (a in doc.select("h7 a, .work-grid a")) {
            addCandidate(seen, base, "Movie Collection", a)
        }
        return seen.values.toList()
    }

    private fun addCandidate(seen: LinkedHashMap<String, Category>, base: HttpUrl, group: String, a: Element) {
        val href = a.attr("href") ?: return
        if (href.isBlank() || href.startsWith("#")) return
        val resolved = base.resolve(href) ?: return
        val scheme = resolved.scheme
        if (scheme != "http" && scheme != "https") return
        val host = resolved.host ?: return
        // Hide links that cannot be an h5ai directory on the LAN file servers:
        // public hosts (e.g. youtube.com) and obviously non-directory targets.
        if (!isLanHost(host)) return
        val url = resolved.toString()
        if (!seen.containsKey(url)) {
            seen[url] = Category(group, a.text().trim().ifEmpty { host }, url)
        }
    }

    /**
     * Private-LAN check: 10.0.0.0/8, 172.16.0.0/12 (NOT the whole 172.0-15
     * range — 172.32+ and 172.1.x are public), 192.168.0.0/16, dot-less
     * hostnames and .local names. A compromised home page cannot point the
     * app at arbitrary public servers.
     */
    private fun isLanHost(host: String): Boolean {
        if (host.startsWith("10.") || host.startsWith("192.168.")) return true
        if (host.startsWith("172.")) {
            val second = host.removePrefix("172.").substringBefore('.').toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        return !host.contains('.') || host.endsWith(".local")
    }

    /** True when the fetched page looks like an h5ai directory (has #fallback table). */
    fun isH5aiPage(html: String): Boolean {
        val doc: Document = Jsoup.parse(html)
        return doc.selectFirst("#fallback table") != null
    }

    // -------------------------------------------------------------- listings

    /** Parse the h5ai server-rendered fallback table of a directory page. */
    fun parseListing(html: String, pageUrl: String): Listing {
        val doc: Document = Jsoup.parse(html, pageUrl)
        val page: HttpUrl = pageUrl.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("bad page url: $pageUrl")
        val entries = ArrayList<Entry>()
        val table = doc.selectFirst("#fallback table")
            ?: return Listing(pageUrl, emptyList())
        for (tr in table.select("tr")) {
            if (!tr.select("td").isNotEmpty()) continue          // header row uses <th>
            val img = tr.selectFirst("td.fb-i img")?.attr("alt") ?: ""
            val a = tr.selectFirst("td.fb-n a") ?: continue
            val href = a.attr("href")
            val name = a.text().trim()
            val date = tr.selectFirst("td.fb-d")?.text()?.trim() ?: ""
            val size = tr.selectFirst("td.fb-s")?.text()?.trim() ?: ""
            val kind = when (img) {
                "folder-parent" -> EntryKind.PARENT
                "folder" -> EntryKind.FOLDER
                else -> EntryKind.FILE
            }
            // Resolve every href against the CURRENT page URL; never re-encode.
            // ".." resolves to the parent directory.
            val url = page.resolve(href)?.toString() ?: continue
            entries.add(
                Entry(
                    kind = kind,
                    name = name,
                    url = url,
                    dateMs = parseDate(date),
                    dateRaw = date,
                    sizeBytes = parseSize(size),
                    sizeRaw = size
                )
            )
        }
        return Listing(pageUrl, entries)
    }

    // --------------------------------------------------------------- helpers

    private val df = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            isLenient = false
            timeZone = java.util.TimeZone.getTimeZone("UTC")   // server-local; used only for sorting
        }
    }

    fun parseDate(text: String): Long? {
        if (text.isBlank()) return null
        val d = df.get() ?: return null
        return try {
            d.parse(text)?.time
        } catch (_: ParseException) {
            null
        }
    }

    /** Parse "1888122 KB" / "1,234,567 KB" / "2.5 GB" / "500 B" into bytes. */
    fun parseSize(text: String): Long? {
        val t = text.trim().replace(",", "")
        if (t.isEmpty()) return null
        val m = Regex("^([0-9]*\\.?\\.?[0-9]+)\\s*([kKmMgGtT]?)([bB]?)$").find(t) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = when (m.groupValues[2].lowercase(Locale.US)) {
            "" -> 1L
            "k" -> 1024L
            "m" -> 1024L * 1024
            "g" -> 1024L * 1024 * 1024
            "t" -> 1024L * 1024 * 1024 * 1024
            else -> 1L
        }
        return (value * unit).toLong()
    }

    /** Human readable size, e.g. "1.8 GB". */
    fun humanSize(bytes: Long?): String {
        if (bytes == null) return ""
        if (bytes < 1024) return "$bytes B"
        var v = bytes.toDouble()
        val units = arrayOf("KB", "MB", "GB", "TB", "PB")
        var i = -1
        while (v >= 1024.0 && i < units.size - 1) {
            v /= 1024.0
            i++
        }
        return if (v >= 100) String.format(Locale.US, "%.0f %s", v, units[i])
        else String.format(Locale.US, "%.1f %s", v, units[i])
    }

    /**
     * Parse a movie folder name like
     * "Avengers-Endgame - Encore (2026) 720p DSNP [Dual Audio]" into
     * title / year / quality / source / audio badges.
     * Falls back to a dotted release name such as
     * "Before.and.After.1996.1080p.BluRay.H264.AAC-RARB" (dots as spaces,
     * no parentheses) so the card badge/chip still show year + quality.
     * Returns the raw name as title when parsing fails.
     */
    fun parseMovieName(raw: String): MovieInfo {
        val name = raw.trim()
        parseParenStyle(name)?.let { return it }
        parseDottedStyle(name)?.let { return it }
        return MovieInfo(name, null, null, null, false, false)
    }

    /** "Title (1996) 720p DSNP [Dual Audio]" — the classic folder style. */
    private fun parseParenStyle(name: String): MovieInfo? {
        val m = Regex("^(.*?)[ _]+\\((\\d{4})\\)[ _]*(.*)$").find(name) ?: return null
        val title = m.groupValues[1].trim()
        if (title.isEmpty()) return null
        val info = badgesFrom(m.groupValues[2], m.groupValues[3].trim()) ?: return null
        return info.copy(title = title, parsed = true)
    }

    /** "Before.and.After.1996.1080p.BluRay.H264.AAC-RARB" — release style. */
    private fun parseDottedStyle(name: String): MovieInfo? {
        // only dotted release-style names (at least 3 dots), so normal
        // "Movie Name 2026" titles keep their previous behaviour
        if (name.count { it == '.' } < 3) return null
        val spaced = name.replace('.', ' ').replace(Regex("\\s+"), " ").trim()
        val m = Regex("^(.*?)\\b((?:19|20)\\d{2})\\b[ _]*(.*)$").find(spaced) ?: return null
        val title = m.groupValues[1].trim()
        if (title.isEmpty() || title.split(' ').size < 2) return null   // too little signal
        return badgesFrom(m.groupValues[2], m.groupValues[3].trim())?.copy(title = title, parsed = true)
    }

    /** Shared year + trailing-tag extraction for both name styles. */
    private fun badgesFrom(year: String, rest: String): MovieInfo? {
        // strip trailing bracket tags like [Dual Audio] / [Hindi 5.1+English 5.1]
        var dual = false
        val bracket = Regex("\\[([^\\]]*)]")
        for (b in bracket.findAll(rest)) {
            if (b.groupValues[1].contains("Dual Audio", ignoreCase = true)) dual = true
        }
        val stripped = bracket.replace(rest, " ").trim()

        var quality: String? = null
        var source: String? = null
        val tokens = stripped.split(Regex("\\s+")).filter { it.isNotEmpty() }
        var idx = 0
        if (idx < tokens.size && Regex("^\\d{3,4}[pPiI]$").matches(tokens[idx])) {
            quality = tokens[idx]; idx++
        }
        if (idx < tokens.size && tokens[idx].matches(Regex("^[A-Za-z][A-Za-z0-9+\\-]*$"))) {
            source = tokens[idx]; idx++
        }
        return MovieInfo("", year, quality, source, dual, parsed = quality != null || source != null)
    }

    // ---------------------------------------------------------- card helpers

    /**
     * Corner chip for a card: parsed quality (1080p), else "Folder" for
     * folders, else the file kind — a video FILE never shows "Folder".
     */
    fun chipFor(entry: Entry, info: MovieInfo): String =
        info.quality ?: when {
            entry.kind == EntryKind.FOLDER -> "Folder"
            isVideo(entry.name) -> extOf(entry.name).uppercase(Locale.US).ifEmpty { "VIDEO" }
            isImage(entry.name) -> "IMG"
            isSubtitle(entry.name) -> "SUB"
            else -> "FILE"
        }

    fun subFolders(entries: List<Entry>): List<Entry> =
        entries.filter { it.kind == EntryKind.FOLDER }

    // ---------------------------------------------------------- entry utils

    fun videosIn(entries: List<Entry>): List<Entry> =
        entries.filter { it.kind == EntryKind.FILE && isVideo(it.name) }

    fun subtitlesIn(entries: List<Entry>): List<Entry> =
        entries.filter { it.kind == EntryKind.FILE && isSubtitle(it.name) }

    /**
     * Strict DIRECT-ONLY thumbnail rule (pure form, unit-testable):
     * inspect only the files inside this exact folder, in directory order —
     * first `.jpg`/`.jpeg` wins, else the first `.png`. NO recursion into
     * subfolders. Returns null when the folder has no artwork of its own —
     * callers may then fall back to the INHERITED parent-series poster.
     */
    fun directPosterIn(entries: List<Entry>): String? {
        val images = entries.filter { it.kind == EntryKind.FILE && isImage(it.name) }
        images.firstOrNull { val e = extOf(it.name); e == "jpg" || e == "jpeg" }?.let { return it.url }
        images.firstOrNull { extOf(it.name) == "png" }?.let { return it.url }
        return null
    }

    /**
     * Parent poster inheritance decision (pure form, unit-testable):
     * a folder's own direct artwork always wins; only when it has none do we
     * inherit the resolved poster of the parent series folder.
     */
    fun effectivePoster(directPoster: String?, inheritedPoster: String?): String? =
        directPoster ?: inheritedPoster

    /**
     * Natural (human) ordering for episode playlist: "S01E2" sorts before
     * "S01E10" and "Episode 2" before "Episode 10", while plain alphabetical
     * order stays for non-numeric names. h5ai serves plain alphabetical
     * order, which breaks once episode numbers lose their zero padding.
     */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ia = i; var jb = j
                while (ia < a.length && a[ia].isDigit()) ia++
                while (jb < b.length && b[jb].isDigit()) jb++
                val na = a.substring(i, ia).trimStart('0')
                val nb = b.substring(j, jb).trimStart('0')
                val cmp = na.length.compareTo(nb.length).let {
                    if (it != 0) it else na.compareTo(nb)
                }
                if (cmp != 0) return cmp
                i = ia; j = jb
            } else {
                val cmp = ca.compareTo(cb)
                if (cmp != 0) return cmp
                i++; j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }

    /**
     * The playable playlist of a folder: its video files in NATURAL episode
     * order (stable relative to the server listing otherwise).
     */
    fun videoPlaylist(entries: List<Entry>): List<Entry> =
        videosIn(entries).sortedWith { a, b -> naturalCompare(a.name, b.name) }
}
