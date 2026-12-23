package xdm.app.filehosts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import xdm.core.downloaders.ExtractorSource
import xdm.core.downloaders.HttpDownloadTaskInfo
import xdm.core.downloaders.TaskInfoDB
import java.io.File
import java.util.concurrent.CancellationException

class FileHostCommonTest {
    @TempDir
    lateinit var dir: File

    @BeforeEach
    fun texts() = loadEnglish()

    private fun file(name: String, host: String = "Bunkr", page: String = "https://bunkr.si/f/x", date: Long? = null) =
        ResolvedFile(host, "https://bunkr.si/a/album", page, name, "", "https://cdn.test/$name", null, emptyMap(), null, date)

    // ---- names ----

    @Test
    fun sanitizeGivesSafeNames() {
        val cases = mapOf(
            "../../evil.exe" to "evil.exe",
            "C:\\Windows\\system32\\x.dll" to "x.dll",
            "a<b>:c|d?.txt" to "a_b__c_d_.txt",
            "CON.txt" to "_CON.txt",
            "lpt1" to "_lpt1",
            "name. . " to "name",
            ".." to "unnamed",
            "   " to "unnamed",
            null to "unnamed",
        )
        for ((raw, expected) in cases) assertEquals(expected, FileHostNames.sanitize(raw), "for '$raw'")
    }

    @Test
    fun sanitizeCapsTheLengthKeepingTheExtension() {
        val name = FileHostNames.sanitize("a".repeat(400) + ".mkv")
        assertEquals(FileHostNames.MAX_LENGTH, name.length)
        assertTrue(name.endsWith(".mkv"))
    }

    @Test
    fun registryAddsSuffixesIgnoringCase() {
        val names = FileHostNameRegistry()
        assertEquals("a.txt", names.reserve("root", "a.txt"))
        assertEquals("A(1).txt", names.reserve("root", "A.txt"))
        assertEquals("a(2).txt", names.reserve("root", "a.txt"))
        assertEquals("a.txt", names.reserve("other", "a.txt"))
        assertEquals("dir", names.reserve("root", "dir", isFolder = true))
        assertEquals("dir(1)", names.reserve("root", "dir", isFolder = true))
    }

    @Test
    fun registrySkipsASuffixAlreadyTaken() {
        val names = FileHostNameRegistry()
        names.reserve("", "a(1).txt")
        names.reserve("", "a.txt")
        assertEquals("a(2).txt", names.reserve("", "a.txt"))
    }

    @Test
    fun combineWithinAcceptsSubfoldersAndRefusesEscapes() {
        val root = File(dir, "root")
        assertEquals(root.absolutePath, FileHostNames.combineWithin(root.path, ""))
        assertEquals(
            File(root, "album${File.separator}sub").absolutePath,
            FileHostNames.combineWithin(root.path, FileHostNames.joinRelative("album", "sub")),
        )
        for (bad in listOf("../outside", "../root-evil", "..", "a/../../outside")) {
            assertThrows(FileHostException::class.java, { FileHostNames.combineWithin(root.path, bad) }, bad)
        }
    }

    // ---- links ----

    @Test
    fun parsesLinksWithOptionalPasswords() {
        val text = "https://gofile.io/d/aaaaaa senha desse link\r\n\r\n# comment\n  https://gofile.io/d/bbbbbb  \n" +
            "https://gofile.io/d/aaaaaa other\nhttps://bunkr.si/a/album1\tpw"
        assertEquals(
            listOf(
                FileHostLink("https://gofile.io/d/aaaaaa", "senha desse link"),
                FileHostLink("https://gofile.io/d/bbbbbb", "default"),
                FileHostLink("https://bunkr.si/a/album1", "pw"),
            ),
            FileHostLinks.parse(text, "default"),
        )
        assertNull(FileHostLinks.parse("https://gofile.io/d/abcd", "").single().password)
    }

    @Test
    fun detectsSupportedLinks() {
        val cases = mapOf(
            "https://gofile.io/d/abc123" to true,
            "gofile.io/d/abc123" to true,
            "https://store9.gofile.io/download/web/abc/file.zip" to false,
            "https://bunkr.si/a/AbCd1234" to true,
            "https://bunkr.cr/f/video-AbCd.mp4" to true,
            "https://bunkrr.su/v/xyz" to true,
            "bunkr.fi/i/xyz" to true,
            "https://bunkr.si/" to false,
            "https://bunkr.si/albums" to false,
            "https://notbunkr.com/a/xyz" to false,
            "https://example.com/a/xyz" to false,
            "" to false,
        )
        for ((url, supported) in cases) assertEquals(supported, FileHosts.isSupported(url), "for '$url'")
        assertFalse(FileHosts.isSupported(null))
    }

    @Test
    fun parsesFilterWordsAndAppliesThem() {
        assertEquals(listOf("mp4", "sample clip", "x"), FileHosts.parseFilter(" mp4, sample clip;;x ,"))
        assertTrue(FileHosts.parseFilter(null).isEmpty())

        val options = FileHostOptions(include = listOf("mp4"), ignore = listOf("SAMPLE"))
        assertFalse(options.shouldSkip("movie.mp4"))
        assertTrue(options.shouldSkip("sample.mp4"), "ignore wins over include, whatever the case")
        assertTrue(options.shouldSkip("photo.jpg"))
        assertFalse(FileHostOptions().shouldSkip("anything.bin"))
    }

    // ---- html ----

    @Test
    fun decodesEntities() {
        assertEquals("é × ÿ \u00A0 & < \" ' – € 😀 ñ", SimpleHtml.decode("&eacute; &times; &yuml; &nbsp; &amp; &lt; &quot; &#39; &ndash; &euro; &#x1F600; &#241;"))
        assertEquals("&unknown; &#0; &#xD800; a & b", SimpleHtml.decode("&unknown; &#0; &#xD800; a & b"))
    }

    @Test
    fun aVeryLongTagDoesNotOverflowTheStack() {
        val html = "<div data-x=" + "a'b'".repeat(50_000) + " class=\"img\">x</div>"
        assertTrue(SimpleHtml.findTags(html, "div").single().hasClasses("img"))
    }

    // ---- requests ----

    @Test
    fun retriesNetworkAndServerErrors() {
        var calls = 0
        val http = FakeHttp().on("GET", { true }) {
            when (++calls) {
                1 -> throw FileHostNetworkException("reset")
                2 -> FileHostHttpResponse(503, "busy")
                else -> FileHostHttpResponse(200, "ok")
            }
        }
        val options = FileHostOptions(retries = 3, retryBaseDelayMs = 0)
        assertEquals(200, FileHostRequest.send(http, FileHostContext(), options, "GET", "https://x.test/").status)
        assertEquals(3, calls)
    }

    @Test
    fun givesUpAfterTheConfiguredAttemptsWithoutLoggingTheQuery() {
        val http = FakeHttp().on("GET", { true }) { throw FileHostNetworkException("down") }
        val log = ArrayList<String>()
        val e = assertThrows(FileHostException::class.java) {
            FileHostRequest.send(
                http, FileHostContext { _, m -> log += m }, FileHostOptions(retries = 2, retryBaseDelayMs = 0),
                "GET", "https://x.test/a?password=secret",
            )
        }
        assertEquals(2, http.requests.size)
        assertFalse((log + e.message).any { it.orEmpty().contains("secret") })
    }

    @Test
    fun clientErrorsAreReturnedAtOnce() {
        val http = FakeHttp().on("GET", "https://x.test/", 404, "missing")
        assertEquals(404, FileHostRequest.send(http, FileHostContext(), FileHostOptions(), "GET", "https://x.test/").status)
        assertEquals(1, http.requests.size)
    }

    @Test
    fun aCancelledContextSendsNothing() {
        val http = FakeHttp().on("GET", "https://x.test/", 200, "ok")
        val context = FileHostContext().apply { cancel() }
        assertThrows(CancellationException::class.java) {
            FileHostRequest.send(http, context, FileHostOptions(), "GET", "https://x.test/")
        }
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun readsTheDeclaredCharset() {
        assertEquals(Charsets.UTF_8, FileHostClient.charsetOf("text/html"))
        assertEquals(Charsets.UTF_8, FileHostClient.charsetOf(null))
        assertEquals(Charsets.ISO_8859_1, FileHostClient.charsetOf("text/html; charset=\"iso-8859-1\""))
        assertEquals(Charsets.UTF_8, FileHostClient.charsetOf("text/html; charset=nonsense"))
    }

    // ---- options, source and refresh ----

    @Test
    fun optionsSurviveSavingAndDefaultWithoutAFile() {
        assertEquals(FileHostSettings(), FileHostSettings.load(dir.path))
        val settings = FileHostSettings(false, "tök=en", "salt", "mp4, çã", "sample", true)
        settings.save(dir.path)
        assertEquals(settings, FileHostSettings.load(dir.path))
        assertEquals(listOf("mp4", "çã"), settings.toOptions().include)
        assertTrue(settings.toOptions(filters = false).include.isEmpty())
    }

    @Test
    fun aDownloadsSourceSurvivesARestart() {
        val source = FileHosts.sourceOf(file("clip.mp4", date = 1_700_000_000_000))
        val db = TaskInfoDB(dir.path)
        db.saveHttpTask(
            HttpDownloadTaskInfo(
                7, "https://cdn.test/clip.mp4", "clip.mp4", true, null, null, null, null, dir.path, 4, null, null, extractor = source,
            )
        )
        val read = TaskInfoDB(dir.path).getHttpTask(7)?.extractor
        assertEquals(source, read)
        assertEquals("Bunkr", FileHosts.hostOf(read))
        assertNull(FileHosts.hostOf(ExtractorSource("yt-dlp", "https://x.test", emptyList())))
        assertNull(FileHosts.hostOf(null))
    }

    private fun captured(url: String, origin: String?, headers: Map<String, List<String>>? = null, extractor: ExtractorSource? = null) =
        HttpDownloadTaskInfo(9, url, "video.mp4", false, "c=1", headers, origin, null, dir.path, 4, null, null, extractor = extractor)

    @Test
    fun knowsWhichBrowserDownloadsItCanRenew() {
        val signed = "https://n1.cdn.test/storage/media/ab.mp4?n=video.mp4&token=old&ex=100"
        assertTrue(FileHostRefresh.canRenew(captured(signed, "https://dl.bunkr.cr/")))
        assertTrue(FileHostRefresh.canRenew(captured(signed, null, mapOf("referer" to listOf("https://dl.bunkrr.cr/")))))
        assertTrue(FileHostRefresh.canRenew(captured("https://s.gofile.io/download/web/1/a.mp4", "https://gofile.io/d/abc123")))
        assertTrue(FileHostRefresh.canRenew(captured("https://s1.erome.com/1/2/a.mp4", "https://www.erome.com/a/AbCd")))

        assertFalse(FileHostRefresh.canRenew(captured(signed, "https://example.com/")), "another site's token and ex")
        assertFalse(FileHostRefresh.canRenew(captured("https://n1.cdn.test/a.mp4", "https://dl.bunkr.cr/")), "not signed")
        assertFalse(FileHostRefresh.canRenew(captured("https://s.gofile.io/download/web/1/a.mp4", "https://gofile.io/")), "no folder")
        assertFalse(FileHostRefresh.canRenew(captured(signed, "https://dl.bunkr.cr/", extractor = ExtractorSource("yt-dlp", "https://x.test", emptyList()))))

        val source = FileHosts.capturedFrom(captured("https://x.test/a", null), null, "https://gofile.io/", "https://gofile.io/d/abc123")
        assertEquals("GoFile", FileHosts.hostOf(source))
        assertEquals("https://gofile.io/d/abc123", source?.pageUrl)
        assertNull(FileHosts.capturedFrom(captured("https://x.test/a", null), "https://example.com/", null))
    }

    @Test
    fun anExpiredSignatureIsRenewedWithoutThePage() {
        val sign = FakeHttp().on("GET", BunkrResolver.SIGN_API, 200, """{"token":"new+/=","ex":9000}""")
        val options = FileHostOptions(retryBaseDelayMs = 0)
        val task = captured("https://n1.cdn.test/storage/media/ab.mp4?n=my%20video.mp4&token=old&ex=100", "https://dl.bunkr.cr/")
        val link = FileHostRefresh.renew(task, sign, options, now = 5000)!!
        assertEquals("https://n1.cdn.test/storage/media/ab.mp4?n=my%20video.mp4&token=new%2B%2F%3D&ex=9000", link.url)
        assertEquals("c=1", link.cookie)
        assertEquals(listOf(BunkrResolver.SIGN_API + "?path=%2Fstorage%2Fmedia%2Fab.mp4"), sign.requests.map { it.url })

        assertNull(FileHostRefresh.renew(task, FakeHttp().on("GET", BunkrResolver.SIGN_API, 200, "{}"), options, now = 5000))
        assertNull(FileHostRefresh.renew(task, FakeHttp(), options, now = 5000))
    }

    /** The signature is still good, so something else is wrong: the file's page may name another server. */
    @Test
    fun aLinkThatFailsBeforeItExpiresIsLookedUpOnItsPage() {
        val page = "<script>var jsCDN = \"https:\\/\\/n2.cdn.test\\/storage\\/media\\/ab.mp4\";</script>"
        val http = FakeHttp().on("GET", BunkrResolver.SIGN_API, 200, """{"token":"new","ex":9000}""")
            .on("GET", "https://bunkr.si/f/x", 200, page)
        val source = FileHosts.sourceOf(file("ab.mp4"))
        val task = captured("https://n1.cdn.test/storage/media/ab.mp4?token=old&ex=8000", null, extractor = source)
        val link = FileHostRefresh.renew(task, http, FileHostOptions(retryBaseDelayMs = 0), now = 5000)!!
        assertEquals("https://n2.cdn.test/storage/media/ab.mp4?token=new&ex=9000", link.url)
    }

    @Test
    fun bunkrDownloadsOneFileAtATime() {
        val hosts = mapOf(1L to "Bunkr", 2L to "Bunkr", 3L to "GoFile", 4L to "GoFile", 5L to "")
        fun may(id: Long, vararg active: Long) = FileHosts.mayStart(id, active.toSet()) { hosts.getValue(it) }
        assertTrue(may(1))
        assertFalse(may(2, 1))
        assertTrue(may(2, 3, 5))
        assertTrue(may(4, 3))
        assertTrue(may(5, 1))
        assertTrue(may(1, 1), "a download is not blocked by itself")
    }

    @Test
    fun refreshAttemptsAreLimitedAndStartOverAfterAWhile() {
        var now = 0L
        val attempts = FileHostRefresh.Attempts { now }
        assertEquals(listOf(5_000L, 15_000L, 45_000L, 120_000L, 300_000L), List(5) { attempts.claim(1) })
        assertNull(attempts.claim(1))
        assertEquals(5_000L, attempts.claim(2), "each download counts its own")
        now += 60 * 60 * 1000L + 1
        assertEquals(5_000L, attempts.claim(1))
    }

    @Test
    fun refreshFindsTheFileOnItsPageOrInTheAlbum() {
        val files = listOf(file("one.mp4"), file("Two.mp4"))
        assertEquals("Two.mp4", FileHostRefresh.pickMatch(files, "two.mp4")?.name)
        assertNull(FileHostRefresh.pickMatch(files, "three.mp4"), "a file no longer listed is not guessed")
        assertEquals("one.mp4", FileHostRefresh.pickMatch(files.take(1), "renamed.mp4")?.name)
        // The browser names files its own way; the path on the server is the same whatever the server and signature.
        assertEquals("Two.mp4", FileHostRefresh.pickMatch(files, "other.mp4", "https://old.test/Two.mp4?token=t&ex=1")?.name)

        val asked = ArrayList<String>()
        val resolver = object : FileHostResolver {
            override val name = "Bunkr"
            override fun canHandle(url: String) = true
            override fun resolve(link: FileHostLink, context: FileHostContext): List<ResolvedFile> {
                asked += link.url
                if ("/f/" in link.url) throw FileHostException("gone")
                return files
            }
        }
        assertEquals("one.mp4", FileHostRefresh.findAgain(FileHosts.sourceOf(file("one.mp4")), listOf(resolver))?.name)
        assertEquals(listOf("https://bunkr.si/f/x", "https://bunkr.si/a/album"), asked)
    }
}
