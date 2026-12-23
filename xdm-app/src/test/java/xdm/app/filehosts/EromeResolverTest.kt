package xdm.app.filehosts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class EromeResolverTest {
    private val albumUrl = "https://www.erome.com/a/AbCd1234"

    // Shaped like the album fixture of M4p4/EromeDownloader, plus the markup around it.
    private val albumPage = """<!DOCTYPE html>
<html><head>
<meta property="og:title" content="Praia &amp; Sol">
<meta property="og:description" content="ignored">
<script>var items = ["<source src='https://cdn.erome.com/fake.mp4'>"]; if (a<b) { x(); }</script>
</head><body>
<div class="media-group">
  <video preload="none" poster="https://cdn.erome.com/thumb.jpg">
    <source src="https://s11.erome.com/123/AbCd1234/video1.mp4" type="video/mp4">
  </video>
  <video><source src="https://s11.erome.com/123/AbCd1234/video2.mp4" type="video/mp4"></video>
  <div class="img-backdrop"></div>
  <div class="img" data-src="https://s11.erome.com/123/AbCd1234/image1.jpg"></div>
  <div class="media-group img lazyload" data-src="https://s11.erome.com/123/AbCd1234/image2.jpg"></div>
  <div class="img" data-src="https://s11.erome.com/123/AbCd1234/video1.mp4"></div>
  <div class="img" data-src=""></div>
  <div class="img" data-src="/123/AbCd1234/image3.jpg"></div>
</div>
</body></html>"""

    private val options = FileHostOptions(retryBaseDelayMs = 0)

    @BeforeEach
    fun texts() = loadEnglish()

    private fun album(html: String = albumPage) = FakeHttp().on("GET", albumUrl, 200, html)

    private fun resolve(
        http: FakeHttp, url: String = albumUrl, options: FileHostOptions = this.options, context: FileHostContext = FileHostContext(),
    ) = EromeResolver(http, options).resolve(FileHostLink(url), context)

    @Test
    fun detectsAlbumLinks() {
        val cases = mapOf(
            "https://www.erome.com/a/AbCd1234" to true,
            "http://www.erome.com/a/AbCd1234/" to true,
            "erome.com/a/AbCd1234" to true,
            "https://erome.com/a/AbCd1234?utm=x" to true,
            "https://www.erome.com/someuser" to false,
            "https://www.erome.com/a/" to false,
            "https://www.erome.com/" to false,
            "https://noterome.com/a/AbCd1234" to false,
            "https://erome.com.evil.test/a/AbCd1234" to false,
        )
        for ((url, supported) in cases) {
            assertEquals(supported, EromeResolver.isEromeLink(url), url)
            assertEquals(supported, FileHosts.isSupported(url), url)
        }
    }

    @Test
    fun readsTheAlbumTitle() {
        assertEquals("Praia & Sol", EromeResolver.albumTitle(albumPage))
        assertNull(EromeResolver.albumTitle("<html><head><title>x</title></head></html>"))
        assertNull(EromeResolver.albumTitle("""<meta property="og:title" content=" ">"""))
    }

    @Test
    fun collectsVideosAndImagesInOrderWithoutRepeats() {
        assertEquals(
            listOf(
                "https://s11.erome.com/123/AbCd1234/video1.mp4",
                "https://s11.erome.com/123/AbCd1234/video2.mp4",
                "https://s11.erome.com/123/AbCd1234/image1.jpg",
                "https://s11.erome.com/123/AbCd1234/image2.jpg",
                "https://www.erome.com/123/AbCd1234/image3.jpg",
            ),
            EromeResolver.mediaUrls(albumPage, albumUrl),
        )
    }

    @Test
    fun resolvesAnAlbumIntoDownloadsWithItsPageAsReferer() {
        val http = album()
        val files = resolve(http, "erome.com/a/AbCd1234")
        assertEquals(listOf("video1.mp4", "video2.mp4", "image1.jpg", "image2.jpg", "image3.jpg"), files.map { it.name })
        assertTrue(files.all { it.relativeFolder == "Praia & Sol" && it.host == "Erome" && it.size == null })
        assertEquals("erome.com/a/AbCd1234", files[0].sourceUrl)
        assertEquals(mapOf("User-Agent" to listOf("Mozilla/5.0"), "Referer" to listOf(albumUrl)), files[0].headers)
        assertEquals(albumUrl, http.requests.single().url, "a bare erome.com link is asked at www")
    }

    @Test
    fun theRefererFollowsARedirect() {
        val redirected = "$albumUrl?lang=en"
        val http = FakeHttp().on("GET", { true }) { FileHostHttpResponse(200, albumPage, redirected) }
        assertEquals(listOf(redirected), resolve(http)[0].headers["Referer"])
    }

    @Test
    fun subfolderIsOptionalAndFallsBackToTheAlbumId() {
        assertTrue(resolve(album(), options = options.copy(createSubfolders = false)).all { it.relativeFolder.isEmpty() })
        val untitled = """<html><body><video><source src="https://s1.erome.com/a.mp4"></video></body></html>"""
        assertEquals("AbCd1234", resolve(album(untitled)).single().relativeFolder)
    }

    @Test
    fun repeatedNamesGetASuffix() {
        val html = """<video><source src="https://s1.erome.com/111/clip.mp4"></video>
<video><source src="https://s2.erome.com/222/clip.mp4"></video>"""
        assertEquals(listOf("clip.mp4", "clip(1).mp4"), resolve(album(html)).map { it.name })
    }

    @Test
    fun appliesTheNameFilters() {
        var infos = 0
        val files = resolve(
            album(), options = options.copy(ignore = listOf("video2"), include = listOf(".mp4")),
            context = FileHostContext { level, _ -> if (level == FileHostLogLevel.INFO) infos++ },
        )
        assertEquals(listOf("video1.mp4"), files.map { it.name })
        assertEquals(5, infos, "one album line plus four skipped files")
    }

    @Test
    fun problemsAreReported() {
        assertThrows(FileHostException::class.java) { resolve(album("""<meta property="og:title" content="Empty">""")) }
        val e = assertThrows(FileHostException::class.java) { resolve(FakeHttp()) }
        assertTrue("404" in e.message!!, e.message)
        val http = album()
        assertThrows(FileHostException::class.java) { resolve(http, "https://www.erome.com/someuser") }
        assertTrue(http.requests.isEmpty(), "an unsupported link is not requested")
    }

    @Test
    fun eachLinkGoesToItsHost() {
        val resolvers = FileHosts.resolvers(FakeHttp(), options)
        fun host(url: String) = resolvers.firstOrNull { it.canHandle(url) }?.name
        assertEquals("Erome", host(albumUrl))
        assertEquals("Bunkr", host("https://bunkr.si/a/x"))
        assertEquals("GoFile", host("https://gofile.io/d/abcd"))
        assertNull(host("https://example.com/a/x"))
    }
}
