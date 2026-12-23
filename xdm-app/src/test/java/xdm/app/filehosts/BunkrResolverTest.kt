package xdm.app.filehosts

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class BunkrResolverTest {
    private val site = "https://bunkr.si/".toHttpUrl()
    private val options = FileHostOptions(retryBaseDelayMs = 0, maxParallelRequests = 3)
    private val titleClasses = "text-subs font-semibold text-base sm:text-lg truncate"

    private val albumPage = """<!DOCTYPE html>
<html><head><title>Album</title>
<script>for (var i = 0; i<n; i++) { if (a > b) { x = "<a class='after:absolute after:z-10 after:inset-0' href='/f/fake'>"; } }</script>
</head><body>
<!-- <a class="after:absolute after:z-10 after:inset-0" href="/f/commented"> -->
<div class="text-subs font-semibold flex text-base sm:text-lg" x-data="{ open: false }">
  <h1 class="truncate">Caf&#195;&#169; &amp; Friends</h1>
</div>
<div class="grid">
  <div class="theItem" @click="() => open = !open">
    <a class="after:absolute after:z-10 after:inset-0" href="/f/item-one"></a>
  </div>
  <div class="theItem">
    <a href="/f/item-two" data-x='1' class="after:inset-0 after:absolute after:z-10"></a>
  </div>
  <a class="after:absolute after:z-10 after:inset-0" href="/f/item-one"></a>
  <a class="other" href="/f/not-an-item"></a>
</div>
<nav class="pagination flex"><a href="?page=1">1</a><a href="?page=2">2</a><a href="?page=3">3</a><span>Next</span></nav>
</body></html>"""

    private val itemPage = """<html><head>
<script src="/js/app.js" data-file-id="should-not-be-used-when-vars-exist"></script>
<script>
  var jsSlug = 'video-AbC';
  var jsCDN = "https:\/\/c.bunkr-cache.se\/video-AbC.mp4";
  var jsExt = '.mp4';
</script></head><body>
<h1 class="$titleClasses">clip by <a href="/cdn-cgi/l/email-protection" class="__cf_email__" data-cfemail="5a373f1a29332e3f74393537">[email&#160;protected]</a></h1>
</body></html>"""

    @BeforeEach
    fun texts() = loadEnglish()

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    // ---- pages ----

    @Test
    fun readsAnAlbumPageIgnoringScriptsAndComments() {
        assertEquals(listOf("https://bunkr.si/f/item-one", "https://bunkr.si/f/item-two"), BunkrHtml.itemPages(albumPage, site))
        assertEquals(3, BunkrHtml.pageCount(albumPage))
        assertEquals(1, BunkrHtml.pageCount("<html><body>no pages 42</body></html>"))
        assertEquals("Café & Friends", BunkrHtml.albumName(albumPage))
        assertNull(BunkrHtml.albumName("<div class='text-subs'><h1>x</h1></div>"))
    }

    @Test
    fun readsAFilePage() {
        assertEquals("clip by me@site.com", BunkrHtml.itemFileName(itemPage))
        val vars = BunkrHtml.pageVariables(itemPage)
        assertEquals("https://c.bunkr-cache.se/video-AbC.mp4", vars["jsCDN"])
        assertEquals("video-AbC", vars["jsSlug"])
        assertEquals(".mp4", vars["jsExt"])
        assertEquals("should-not-be-used-when-vars-exist", BunkrHtml.fileId(itemPage))
        assertEquals("abc_1-2", BunkrHtml.mediaSlug("<script>const slug = \"abc_1-2\";</script>"))
        assertEquals("me@site.com", BunkrHtml.decodeCloudflareEmail("5a373f1a29332e3f74393537"))
        assertNull(BunkrHtml.decodeCloudflareEmail("abc"))
    }

    @Test
    fun repairsMojibakeOnly() {
        for ((input, expected) in mapOf("CafÃ©" to "Café", "Café" to "Café", "plain" to "plain", "日本語" to "日本語")) {
            assertEquals(expected, BunkrHtml.fixMojibake(input))
        }
    }

    @Test
    fun undoesJavascriptEscapes() {
        val cases = mapOf(
            """https:\/\/cdn.test\/a.mp4""" to "https://cdn.test/a.mp4",
            "\\/storage\\/Caf\\u00e9 \\u2013 2024\\/v.mp4" to "/storage/Café – 2024/v.mp4",
            """C:\\dir\\x""" to """C:\dir\x""",
            "nothing to undo" to "nothing to undo",
            "\\u00zz not an escape" to "\\u00zz not an escape",
        )
        for ((value, expected) in cases) assertEquals(expected, BunkrHtml.unescapeJsPath(value))
        val html = "<script>var jsCDN = \"https:\\/\\/c.bunkr.test\\/Caf\\u00e9.mp4\";</script>"
        assertEquals("https://c.bunkr.test/Café.mp4", BunkrHtml.pageVariables(html)["jsCDN"])
    }

    @Test
    fun readsTheServerStatus() {
        val row = "flex items-center gap-4 py-4 border-b border-soft last:border-b-0"
        val status = BunkrHtml.serverStatus(
            """<div class="$row"><p class="x">Nachos</p><span>Operational</span></div>
               <div class="$row"><p>Kebab</p><span class="red">Non-operational</span></div>"""
        )
        assertEquals(mapOf("nachos" to "Operational", "kebab" to "Non-operational"), status)
    }

    @Test
    fun formatsNamesLikeTheOriginalCrawler() {
        val cases = listOf(
            Triple("video.mp4", "video.mp4", "video.mp4"),
            Triple("video.mp4", "video-AbCd1234.mp4", "video-AbCd1234.mp4"),
            Triple("video.mp4", "video_AbCd1234.mp4", "video_AbCd1234.mp4"),
            Triple("video.mp4", "video.mkv", "video.mkv"),
            Triple("clip.mp4", "myclip-XyZ.mp4", "clip-myclip-XyZ.mp4"),
            Triple("clip.mp4", "clipper-XyZ.mp4", "clip-clipper-XyZ.mp4"),
            Triple("My: Clip.mp4", "clip-XyZ.mp4", "My Clip-clip-XyZ.mp4"),
            Triple("noext", "file-123.bin", "noext-file-123"),
        )
        for ((original, urlName, expected) in cases) assertEquals(expected, BunkrResolver.formatItemFileName(original, urlName))
    }

    // ---- dates ----

    @Test
    fun parsesDatesAsUtc() {
        val cases = mapOf(
            "2024-03-15T10:22:03Z" to "2024-03-15T10:22:03Z",
            "2024-03-15T10:22:03.5+02:00" to "2024-03-15T08:22:03.5Z",
            "2024-03-15 10:22:03" to "2024-03-15T10:22:03Z",
            "2024-03-15T10:22" to "2024-03-15T10:22:00Z",
            "2024-03-15" to "2024-03-15T00:00:00Z",
            "15/03/2024" to "2024-03-15T00:00:00Z",
            "March 15, 2024" to "2024-03-15T00:00:00Z",
            "Mar 5, 2024" to "2024-03-05T00:00:00Z",
            " 10:22:03 15/03/2024 " to "2024-03-15T10:22:03Z",
        )
        for ((text, expected) in cases) assertEquals(millis(expected), BunkrHtml.parseDate(text), "for '$text'")
        for (bad in listOf(null, "", "3 days ago", "31/02/2024")) assertNull(BunkrHtml.parseDate(bad), "for '$bad'")
    }

    @Test
    fun pairsAlbumDatesWithFilesByPosition() {
        fun item(href: String, date: String) =
            """<div class="theItem"><a class="after:absolute after:z-10 after:inset-0" href="$href"></a>$date</div>"""
        val html = item("/f/one", """<span class="theDate text-xs">10:22:03 15/03/2024</span>""") +
            item("/f/two", """<span class="theDate">not a date</span>""") +
            item("https://cdn.test/f/three", """<p class="theDate">01/01/2023</p>""") + item("/f/four", "")
        assertEquals(
            mapOf(
                "https://bunkr.si/f/one" to millis("2024-03-15T10:22:03Z"),
                "https://cdn.test/f/three" to millis("2023-01-01T00:00:00Z"),
            ),
            BunkrHtml.itemDates(html, site),
        )
    }

    @Test
    fun readsAFilePagesDate() {
        assertEquals(millis("2024-03-15T10:22:03Z"), BunkrHtml.itemDate("""<p>Uploaded <time datetime="2024-03-15T10:22:03Z">March</time></p>"""))
        assertEquals(
            millis("2024-02-01T00:00:00Z"),
            BunkrHtml.itemDate("""<time>soon</time><img title="2020-01-01"> today <span title="Download">x</span><span title="2024-02-01">2 weeks ago</span>"""),
        )
        assertNull(BunkrHtml.itemDate("""<span title="2024-02-01">big file</span>"""))
    }

    // ---- resolving ----

    private fun item(title: String, cdn: String, extra: String = "") = """<html><head>
<script>var jsCDN = "${cdn.replace("/", "\\/")}";</script></head>
<body><h1 class="$titleClasses">$title</h1>$extra</body></html>"""

    private fun album(name: String, items: String, pages: Int = 1) = """<html><body>
<div class="text-subs font-semibold flex text-base sm:text-lg"><h1>$name</h1></div>
$items
${if (pages > 1) "<nav class=\"pagination\">" + (1..pages).joinToString("") { "<a>$it</a>" } + "</nav>" else ""}
</body></html>"""

    private fun link(href: String) = """<a class="after:absolute after:z-10 after:inset-0" href="$href"></a>"""

    private fun signing() = FakeHttp().on("GET", { it.startsWith(BunkrResolver.SIGN_API) }) {
        val path = URLDecoder.decode(it.url.substringAfter("path="), Charsets.UTF_8)
        FileHostHttpResponse(200, """{"token":"T${path.length}","ex":1700000000}""")
    }

    private fun resolve(http: FakeHttp, url: String, options: FileHostOptions = this.options, context: FileHostContext = FileHostContext()) =
        BunkrResolver(http, options).resolve(FileHostLink(url), context)

    @Test
    fun resolvesAPaginatedAlbumInOrderWithSignedLinks() {
        val http = signing()
            .on("GET", "https://bunkr.si/a/Alb1", 200, album("My Album", link("/f/a") + link("/f/b"), pages = 2))
            .on("GET", "https://bunkr.si/a/Alb1?page=2", 200, album("ignored", link("/f/c") + link("/f/b")))
            .on("GET", "https://bunkr.si/f/a", 200, item("first.mp4", "https://s1.cdn.test/first-AAA.mp4"))
            .on("GET", "https://bunkr.si/f/b", 200, item("second.jpg", "https://s2.cdn.test/second-BBB.jpg"))
            .on("GET", "https://bunkr.si/f/c", 200, item("first.mp4", "https://s1.cdn.test/first-CCC.mp4"))
        val files = resolve(http, "https://bunkr.si/a/Alb1?page=5")

        assertEquals(listOf("first-AAA.mp4", "second-BBB.jpg", "first-CCC.mp4"), files.map { it.name })
        assertTrue(files.all { it.relativeFolder == "My Album" && it.host == "Bunkr" })
        assertEquals("https://s1.cdn.test/first-AAA.mp4?token=T14&ex=1700000000", files[0].url)
        assertEquals("https://bunkr.si/f/a", files[0].pageUrl, "the file's own page gives its next link")
        assertEquals(
            mapOf("User-Agent" to listOf(BunkrResolver.USER_AGENT), "Referer" to listOf("https://dl.bunkrr.cr/")), files[0].headers,
        )
        assertTrue(http.requestsTo(BunkrResolver.SIGN_API).any { it.url == BunkrResolver.SIGN_API + "?path=%2Ffirst-AAA.mp4" })
        assertEquals(1, http.requestsTo("https://bunkr.si/f/b").size, "a file listed on two pages is fetched once")
    }

    @Test
    fun fallsBackToTheOtherDomainOn403() {
        val http = signing().on("GET", "https://bunkr.fi/f/solo", 403, "blocked")
            .on("GET", "https://bunkr.cr/f/solo", 200, item("solo.mp4", "https://s9.cdn.test/solo-Z.mp4"))
        val file = resolve(http, "bunkr.fi/f/solo").single()
        assertEquals("solo-Z.mp4", file.name)
        assertEquals("", file.relativeFolder, "a single file gets no subfolder")
        assertNull(file.lastModified)
    }

    @Test
    fun usesTheDownloadApiWhenThePageHasNoVariables() {
        val page = """<html><head><script src="x.js" data-file-id="4242"></script></head><body><h1 class="$titleClasses">archive.zip</h1></body></html>"""
        val http = signing().on("GET", "https://bunkr.si/f/zipfile", 200, page)
            .on("POST", BunkrResolver.DOWNLOAD_API, 200, """{"mediafiles":"https://m3.cdn.test/ignored","path":"/archive-QQ.zip"}""")
        val file = resolve(http, "https://bunkr.si/f/zipfile").single()
        assertEquals("https://m3.cdn.test/archive-QQ.zip?token=T29&ex=1700000000", file.url)
        assertEquals("archive-QQ.zip", file.name)
        val post = http.requestsTo(BunkrResolver.DOWNLOAD_API).single()
        assertEquals("""{"id":"4242"}""", post.body)
        assertEquals("application/json", post.headers["Content-Type"])
        assertTrue(http.requestsTo(BunkrResolver.SIGN_API).single().url.endsWith("path=%2Fstorage%2Fmedia%2Farchive-QQ.zip"))
    }

    @Test
    fun keepsThePlainLinkWhenSigningGivesNoToken() {
        val http = FakeHttp().on("GET", BunkrResolver.SIGN_API, 200, "{}")
            .on("GET", "https://bunkr.si/v/vid", 200, item("vid.mp4", "https://s1.cdn.test/vid-1.mp4"))
        assertEquals("https://s1.cdn.test/vid-1.mp4", resolve(http, "https://bunkr.si/v/vid").single().url)
    }

    @Test
    fun brokenAndFilteredFilesAreLeftOut() {
        val http = signing()
            .on("GET", "https://bunkr.si/a/Br", 200, album("Br", listOf("ok", "gone", "novars", "sample", "photo").joinToString("") { link("/f/$it") }))
            .on("GET", "https://bunkr.si/f/ok", 200, item("ok.mp4", "https://s.cdn.test/ok-1.mp4"))
            .on("GET", "https://bunkr.si/f/novars", 200, "<h1 class=\"$titleClasses\">x.mp4</h1>")
            .on("GET", "https://bunkr.si/f/sample", 200, item("sample.mp4", "https://s.cdn.test/sample-2.mp4"))
            .on("GET", "https://bunkr.si/f/photo", 200, item("photo.jpg", "https://s.cdn.test/photo-3.jpg"))
        val errors = AtomicInteger()
        val files = resolve(
            http, "https://bunkr.si/a/Br", options.copy(include = listOf("mp4"), ignore = listOf("sample")),
            FileHostContext { level, _ -> if (level == FileHostLogLevel.ERROR) errors.incrementAndGet() },
        )
        assertEquals(listOf("ok-1.mp4"), files.map { it.name })
        assertEquals(2, errors.get())
    }

    @Test
    fun albumDatesWinOverTheFilePages() {
        val items = "<div>${link("/f/a")}<span class=\"theDate\">08:00:00 02/01/2024</span></div>" +
            "<div>${link("/f/b")}<span class=\"theDate\">?</span></div>"
        val http = signing().on("GET", "https://bunkr.si/a/D", 200, album("D", items))
            .on("GET", "https://bunkr.si/f/a", 200, item("a.mp4", "https://s.cdn.test/a-1.mp4", """<time datetime="2000-01-01">x</time>"""))
            .on("GET", "https://bunkr.si/f/b", 200, item("b.mp4", "https://s.cdn.test/b-2.mp4", """<time datetime="2023-06-30">x</time>"""))
        assertEquals(
            listOf(millis("2024-01-02T08:00:00Z"), millis("2023-06-30T00:00:00Z")),
            resolve(http, "https://bunkr.si/a/D").map { it.lastModified },
        )
    }

    @Test
    fun cleanNamesKeepThePageTitleAndNumberRepeats() {
        val http = signing().on("GET", "https://bunkr.si/a/C", 200, album("C", link("/f/1") + link("/f/2") + link("/f/3")))
            .on("GET", "https://bunkr.si/f/1", 200, item("holiday.mp4", "https://s.cdn.test/holiday-AAA.mp4"))
            .on("GET", "https://bunkr.si/f/2", 200, item("holiday.mp4", "https://s.cdn.test/holiday-BBB.mp4"))
            .on("GET", "https://bunkr.si/f/3", 200, "<script>var jsCDN = \"https:\\/\\/s.cdn.test\\/untitled-CCC.jpg\";</script>")
        val files = resolve(http, "https://bunkr.si/a/C", options.copy(bunkrCleanName = true))
        assertEquals(listOf("holiday.mp4", "holiday(1).mp4", "untitled-CCC.jpg"), files.map { it.name })
        assertEquals("https://s.cdn.test/holiday-BBB.mp4?token=T16&ex=1700000000", files[1].url)
    }

    @Test
    fun anEmptyAlbumIsAnErrorAndAnOfflineServerAWarning() {
        assertThrows(FileHostException::class.java) {
            resolve(FakeHttp().on("GET", "https://bunkr.si/a/Empty", 200, album("Empty", "")), "https://bunkr.si/a/Empty")
        }
        val http = signing()
            .on("GET", BunkrResolver.STATUS_PAGE, 200, """<div class="flex items-center gap-4 py-4 border-b border-soft"><p>s1</p><span>Non-operational</span></div>""")
            .on("GET", "https://bunkr.si/f/a", 200, item("a.mp4", "https://s1.cdn.test/a-1.mp4"))
        var warnings = 0
        val files = resolve(http, "https://bunkr.si/f/a", context = FileHostContext { level, _ -> if (level == FileHostLogLevel.WARNING) warnings++ })
        assertEquals(1, files.size)
        assertEquals(1, warnings)
    }
}
