package com.dhakaflix.tv

import com.dhakaflix.tv.data.EntryKind
import com.dhakaflix.tv.data.Parsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser tests against the four captured fixtures (Chrome view-source
 * captures already stripped back to the original HTML).
 */
class ParserTest {

    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/fixtures/$name")!!.readBytes().toString(Charsets.UTF_8)

    // ------------------------------------------------------------- fixtures

    @Test
    fun homePageYieldsCategories() {
        val cats = Parsers.parseHomePage(fixture("home.html"), "http://172.16.50.4/")
        // 22 unique navbar links + 1 grid-only (Satyajit Ray Films) after de-dup
        assertTrue("expected many categories, got ${cats.size}", cats.size >= 23)
        assertTrue(cats.any { it.name == "Satyajit Ray Films" })

        val groups = cats.map { it.group }.toSet()
        assertTrue(groups.contains("Movies"))
        assertTrue(groups.contains("TV Series"))
        assertTrue(groups.contains("Games"))
        assertTrue(groups.contains("Software"))
        assertTrue(groups.contains("Movie Collection"))

        // all links must be http(s) on private LAN hosts; no youtube
        assertTrue(cats.none { it.url.contains("youtube.com") })
        assertTrue(cats.all { it.url.startsWith("http://172.16.50.") })

        // de-duplication by absolute URL: English Movies appears in navbar AND grid
        val urls = cats.map { it.url }
        assertEquals(urls.size, urls.toSet().size)
        val english = cats.first { it.url == "http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/" }
        assertEquals("English Movies", english.name)

        // multiple hosts covered
        val hosts = cats.map { it.url.substringBefore("/DHAKA").substringAfter("http://") }.toSet()
        assertTrue("expected hosts .7 .8 .10 .12 .14, got $hosts", hosts.containsAll(listOf("172.16.50.7", "172.16.50.8", "172.16.50.10", "172.16.50.12", "172.16.50.14")))
    }

    @Test
    fun englishMoviesYields36FoldersPlusParent() {
        val l = Parsers.parseListing(
            fixture("english_movies.html"), "http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/"
        )
        assertEquals(37, l.entries.size)
        assertEquals(36, l.entries.count { it.kind == EntryKind.FOLDER })
        assertEquals(1, l.entries.count { it.kind == EntryKind.PARENT })

        val parent = l.entries.first { it.kind == EntryKind.PARENT }
        assertEquals("Parent Directory", parent.name)
        // ".." resolves one level up: /English%20Movies/ -> /DHAKA-FLIX-7/
        assertEquals("http://172.16.50.7/DHAKA-FLIX-7/", parent.url)

        val first = l.entries.first { it.kind == EntryKind.FOLDER }
        assertEquals("(1960-1994)", first.name)
        assertEquals("http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/%281960-1994%29/", first.url)
        assertNull(first.sizeBytes)
    }

    @Test
    fun year2026Yields174FoldersPlusParent() {
        val l = Parsers.parseListing(
            fixture("year_2026.html"),
            "http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/%282026%29/"
        )
        assertEquals(175, l.entries.size)
        assertEquals(174, l.entries.count { it.kind == EntryKind.FOLDER })
        assertEquals(1, l.entries.count { it.kind == EntryKind.PARENT })
        assertEquals(0, l.entries.count { it.kind == EntryKind.FILE })

        // dates parse as yyyy-MM-dd HH:mm
        val dated = l.entries.filter { it.dateMs != null }
        assertTrue("expected dates on folder rows", dated.size >= 100)
        assertTrue(dated.all { it.dateRaw.matches(Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")) })

        // a known folder resolves correctly with percent-encoded brackets/spaces
        val rose = l.entries.first { it.name.startsWith("18th Rose") }
        assertEquals(
            "http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/%282026%29/18th%20Rose%20%282026%29%20720p%20NF%20%5BDual%20Audio%5D/",
            rose.url
        )
    }

    @Test
    fun movieFolderYields1Image1Mkv1888122KB() {
        val url = "http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/%282026%29/Avengers-Endgame%20-%20Encore%20%282026%29%20720p%20DSNP%20%5BDual%20Audio%5D/"
        val l = Parsers.parseListing(fixture("movie_folder.html"), url)
        val files = l.entries.filter { it.kind == EntryKind.FILE }
        assertEquals(2, files.size)
        assertEquals(1, files.count { Parsers.isImage(it.name) })
        assertEquals(1, files.count { Parsers.isVideo(it.name) })

        val mkv = files.first { Parsers.isVideo(it.name) }
        assertEquals(1888122L * 1024, mkv.sizeBytes)
        assertEquals("1.8 GB", Parsers.humanSize(mkv.sizeBytes))

        // poster: first image file present (direct-only rule lives in PosterLoader)
        assertEquals(
            1, l.entries.count { it.kind == EntryKind.FILE && Parsers.isImage(it.name) }
        )
        // subtitle detection on the mkv name itself (no external subs here)
        assertTrue(Parsers.subtitlesIn(l.entries).isEmpty())
        assertFalse(Parsers.isSubtitle(mkv.name))
        assertTrue(Parsers.isVideo(mkv.name))
    }

    // ---------------------------------------------------------- name parser

    @Test
    fun movieNameParsing() {
        val m1 = Parsers.parseMovieName("Avengers-Endgame - Encore (2026) 720p DSNP [Dual Audio]")
        assertEquals("Avengers-Endgame - Encore", m1.title)
        assertEquals("2026", m1.year)
        assertEquals("720p", m1.quality)
        assertEquals("DSNP", m1.source)
        assertTrue(m1.dualAudio)
        assertTrue(m1.parsed)

        val m2 = Parsers.parseMovieName("18th Rose (2026) 720p NF [Dual Audio]")
        assertEquals("18th Rose", m2.title)
        assertEquals("NF", m2.source)

        val m3 = Parsers.parseMovieName("A Great Awakening (2026) 720p WEBRip")
        assertEquals("WEBRip", m3.source)
        assertFalse(m3.dualAudio)

        // failure keeps the raw name
        val m4 = Parsers.parseMovieName("(1995)")
        assertFalse(m4.parsed)
        assertEquals("(1995)", m4.title)
        assertNull(m4.year)
        val m5 = Parsers.parseMovieName("Just A Folder")
        assertFalse(m5.parsed)
        assertEquals("Just A Folder", m5.title)
    }

    // ------------------------------------------------------------ sizes etc

    @Test
    fun sizeParsing() {
        assertEquals(489L * 1024, Parsers.parseSize("489 KB"))
        assertEquals(1888122L * 1024, Parsers.parseSize("1888122 KB"))
        assertEquals(1234567L * 1024, Parsers.parseSize("1,234,567 KB"))
        assertEquals(2L * 1024 * 1024 * 1024, Parsers.parseSize("2 GB"))
        assertEquals(500L, Parsers.parseSize("500 B"))
        assertEquals(500L, Parsers.parseSize("500"))
        assertEquals(1536L * 1024 * 1024, Parsers.parseSize("1.5 GB"))
        assertEquals(1024L * 1024 * 1024 * 1024, Parsers.parseSize("1 TB"))
        assertNull(Parsers.parseSize(""))
        assertNull(Parsers.parseSize("   "))
        assertNull(Parsers.parseSize("n/a"))
    }

    @Test
    fun humanSize() {
        assertEquals("0 B", Parsers.humanSize(0L))
        assertEquals("500 B", Parsers.humanSize(500L))
        assertEquals("489 KB", Parsers.humanSize(489L * 1024))
        assertEquals("1.8 GB", Parsers.humanSize(1888122L * 1024))
        assertEquals("1.0 TB", Parsers.humanSize(1024L * 1024 * 1024 * 1024))
        assertEquals("", Parsers.humanSize(null))
    }

    @Test
    fun dateParsing() {
        val ms = Parsers.parseDate("2026-12-05 22:57")
        assertTrue(ms != null && ms > 0)
        assertNull(Parsers.parseDate(""))
        assertNull(Parsers.parseDate("garbage"))
    }

    @Test
    fun hrefResolutionSpecialChars() {
        // names with ' & ! , + must survive resolve() without re-encoding
        val html = """<!DOCTYPE html><html><body><div id="fallback"><table>
<tr><td class="fb-i"><img alt="folder"></td><td class="fb-n"><a href="It%27s%20%26%20Us%21%20%2B%20More%2C%20%5B2020%5D/">It's &amp; Us! + More, [2020]</a></td><td class="fb-d"></td><td class="fb-s"></td></tr>
</table></div></body></html>"""
        val l = Parsers.parseListing(html, "http://172.16.50.9/DHAKA-FLIX-9/")
        assertEquals(1, l.entries.size)
        assertEquals(
            "http://172.16.50.9/DHAKA-FLIX-9/It%27s%20%26%20Us%21%20%2B%20More%2C%20%5B2020%5D/",
            l.entries[0].url
        )
        assertEquals("It's & Us! + More, [2020]", l.entries[0].name)
    }

    @Test
    fun nonH5aiPage() {
        assertFalse(Parsers.isH5aiPage("<html><body><h1>404 Not Found</h1></body></html>"))
        assertTrue(Parsers.isH5aiPage(fixture("movie_folder.html")))
    }

    // --------------------------------------- movie file inside folder (v1.13b)

    private val movieFolder = Parsers.parseListing(
        fixture("movie_folder.html"),
        "http://172.16.50.7/DHAKA-FLIX-7/English%20Movies/%282026%29/Avengers-Endgame%20-%20Encore%20%282026%29%20720p%20DSNP%20%5BDual%20Audio%5D/"
    )

    @Test
    fun movieFolderContainsOnlyFiles() {
        // regression: both children are FILES (alt="file") — the jpg and the
        // movie itself; the old chip fallback mislabelled them as "Folder"
        assertEquals(3, movieFolder.entries.size)
        assertEquals(1, movieFolder.entries.count { it.kind == EntryKind.PARENT })
        assertEquals(2, movieFolder.entries.count { it.kind == EntryKind.FILE })
        assertEquals(0, movieFolder.entries.count { it.kind == EntryKind.FOLDER })
    }

    @Test
    fun movieFileIsAVideo() {
        val mkv = movieFolder.entries.single { Parsers.isVideo(it.name) }
        assertTrue(mkv.name.endsWith(".mkv"))
        // the jpg is the poster, not a play target
        assertEquals(1, Parsers.videosIn(movieFolder.entries).size)
    }

    @Test
    fun chipForFilesNeverSaysFolder() {
        val jpg = movieFolder.entries.single { Parsers.isImage(it.name) }
        val mkv = movieFolder.entries.single { Parsers.isVideo(it.name) }
        assertEquals("IMG", Parsers.chipFor(jpg, Parsers.parseMovieName(jpg.name)))
        // dotted release name parses year+quality, so the chip shows it
        assertEquals("MKV", Parsers.chipFor(mkv, Parsers.parseMovieName(mkv.name)))
        // folder entries keep the "Folder" chip
        val folder = movieFolder.entries[0].copy(kind = EntryKind.FOLDER)
        assertEquals("Folder", Parsers.chipFor(folder, Parsers.parseMovieName(folder.name)))
    }

    @Test
    fun dottedReleaseNameParsesBadges() {
        val m = Parsers.parseMovieName("Before.and.After.1996.1080p.BluRay.H264.AAC-RARB")
        assertEquals("Before and After", m.title)
        assertEquals("1996", m.year)
        assertEquals("1080p", m.quality)
        assertEquals("BluRay", m.source)
        assertFalse(m.dualAudio)
        assertTrue(m.parsed)
    }

    @Test
    fun plainNamesKeepOldBehaviour() {
        // no dots / short names must not be "parsed" into fake badges
        val m1 = Parsers.parseMovieName("Just A Folder")
        assertEquals("Just A Folder", m1.title)
        assertNull(m1.year)
        val m2 = Parsers.parseMovieName("a_AL_.jpg")
        assertNull(m2.year)
        assertNull(m2.quality)
        assertFalse(m2.parsed)
    }
}
