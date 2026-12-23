package xdm.app.filehosts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

class GofileResolverTest {
    private val now = 123456L * 14400 + 7
    private val accounts = GofileResolver.API + "/accounts"
    private val contents = GofileResolver.API + "/contents/"
    private val options = FileHostOptions(retryBaseDelayMs = 0)

    @BeforeEach
    fun texts() = loadEnglish()

    private fun guest() = FakeHttp().on("POST", accounts, 200, """{"status":"ok","data":{"token":"tok"}}""")

    private fun resolver(http: FakeHttp, options: FileHostOptions = this.options) = GofileResolver(http, options) { now }

    private fun resolve(http: FakeHttp, id: String = "abcd", password: String? = null, options: FileHostOptions = this.options) =
        resolver(http, options).resolve(FileHostLink("https://gofile.io/d/$id", password), FileHostContext())

    // Reference values computed with hashlib.sha256 in the Python gofile_core.
    @Test
    fun hashesMatchThePythonImplementation() {
        assertEquals(
            "0159fb106119c9b0af9a9a559e06b751804d682968f27385c8b0045b3fbeed96",
            GofileResolver.websiteToken("Mozilla/5.0", "abc", "12af056dacea0b", now),
        )
        assertEquals(
            "3484cf6c1475a9494d157c405663687d543d6492dc4352f2057673d526be7e6a",
            GofileResolver.websiteToken("Mozilla/5.0", "", "saltX", now, slotOffset = -1),
        )
        assertEquals("afdd5ee7b28f2221159badc5643ec03361d0fb5f54dfe7003ffac023742a2fa9", GofileResolver.sha256("senha-çã"))
    }

    @Test
    fun parsesContentIds() {
        assertEquals("AbC123", GofileResolver.parseContentId("https://gofile.io/d/AbC123"))
        assertEquals("AbC123", GofileResolver.parseContentId("https://gofile.io/d/AbC123/?utm=x#frag"))
        assertEquals("xyz9", GofileResolver.parseContentId("gofile.io/w/xyz9"))
        assertEquals("abcd12", GofileResolver.parseContentId("  abcd12  "))
        for (bad in listOf("", "https://example.com/d/abc", "ab")) {
            assertThrows(FileHostException::class.java, { GofileResolver.parseContentId(bad) }, bad)
        }
    }

    @Test
    fun walksFoldersKeepingStructureAndHeaders() {
        val http = guest()
            .on("GET", contents + "root1", 200, """{"status":"ok","data":{
                "type":"folder","name":"ignored root name","passwordStatus":"passwordOk","children":{
                "c1":{"type":"file","name":"video.mp4","size":1048576,"link":"https://store1.gofile.io/download/web/c1/video.mp4"},
                "c2":{"type":"folder","id":"sub1","name":"Sub"},
                "c3":{"type":"file","name":"VIDEO.mp4","link":"https://store1.gofile.io/download/web/c3/VIDEO.mp4"},
                "c4":{"type":"file","name":"no-link.bin"},
                "c5":{"type":"file","name":"../../escape.bat","size":12.0,"link":"https://store1.gofile.io/download/web/c5/x"}}}}""")
            .on("GET", contents + "sub1", 200, """{"status":"ok","data":{"type":"folder","name":"Sub","children":{
                "d1":{"type":"file","name":"a.txt","size":3,"link":"https://store2.gofile.io/download/web/d1/a.txt"}}}}""")
        var warnings = 0
        val files = resolver(http).resolve(
            FileHostLink("https://gofile.io/d/root1"),
            FileHostContext { level, _ -> if (level == FileHostLogLevel.WARNING) warnings++ },
        )

        assertEquals(listOf("video.mp4", "a.txt", "VIDEO(1).mp4", "escape.bat"), files.map { it.name })
        assertEquals(listOf("root1", "root1" + File.separator + "Sub"), files.take(2).map { it.relativeFolder })
        assertEquals(listOf(1048576L, 3L, null, 12L), files.map { it.size })
        assertEquals(1, warnings, "the file without a link is reported")
        assertEquals("https://gofile.io/d/root1", files[0].sourceUrl)
        assertEquals("accountToken=tok", files[0].cookie)
        assertEquals(listOf("Bearer tok"), files[0].headers["Authorization"])

        val listing = http.requestsTo(contents + "root1").single()
        assertTrue("cache=true" in listing.url)
        assertFalse("password=" in listing.url)
        assertEquals("Bearer tok", listing.headers["Authorization"])
        assertEquals("accountToken=tok", listing.headers["Cookie"])
        assertEquals(GofileResolver.websiteToken("Mozilla/5.0", "tok", GofileResolver.DEFAULT_SALT, now), listing.headers["X-Website-Token"])
        val account = http.requestsTo(accounts).single()
        assertFalse("Authorization" in account.headers)
        assertEquals(GofileResolver.websiteToken("Mozilla/5.0", "", GofileResolver.DEFAULT_SALT, now), account.headers["X-Website-Token"])
    }

    @Test
    fun aSingleFileWithoutSubfolder() {
        val http = guest().on("GET", contents + "file1", 200,
            """{"status":"ok","data":{"type":"file","name":"doc.pdf","size":5,"link":"https://s.gofile.io/doc.pdf"}}""")
        val file = resolve(http, "file1", options = options.copy(createSubfolders = false)).single()
        assertEquals("doc.pdf", file.name)
        assertEquals("", file.relativeFolder)
    }

    @Test
    fun sendsTheHashedPasswordAndTheConfiguredTokenAndSalt() {
        val http = FakeHttp().on("GET", contents + "locked", 200, """{"status":"ok","data":{"type":"folder","children":{}}}""")
        resolve(http, "locked", "senha-çã", options.copy(gofileAccountToken = " mytoken ", gofileSalt = "newsalt"))
        val request = http.requests.single() // no guest account is made
        assertTrue("password=afdd5ee7b28f2221159badc5643ec03361d0fb5f54dfe7003ffac023742a2fa9" in request.url)
        assertEquals("Bearer mytoken", request.headers["Authorization"])
        assertEquals(GofileResolver.websiteToken("Mozilla/5.0", "mytoken", "newsalt", now), request.headers["X-Website-Token"])
    }

    @Test
    fun passwordProblemsAreTheirOwnError() {
        val bodies = listOf(
            """{"status":"error-passwordRequired"}""", """{"status":"error-passwordWrong"}""",
            """{"status":"ok","data":{"type":"folder","passwordStatus":"passwordRequired"}}""",
        )
        for (body in bodies) {
            assertThrows(FileHostPasswordException::class.java, { resolve(guest().on("GET", contents, 200, body)) }, body)
        }
    }

    @Test
    fun aRefusedListingIsTriedWithThePreviousSlotToo() {
        val http = guest().on("GET", contents, 401, """{"status":"error-notPremium"}""")
        val e = assertThrows(FileHostException::class.java) { resolve(http) }
        assertFalse(e is FileHostPasswordException)
        assertEquals(
            listOf(0, -1).map { GofileResolver.websiteToken("Mozilla/5.0", "tok", GofileResolver.DEFAULT_SALT, now, it) },
            http.requestsTo(contents).map { it.headers["X-Website-Token"] },
        )
    }

    @Test
    fun otherProblemsAreReported() {
        val missing = guest().on("GET", contents, 404, """{"status":"error-notFound"}""")
        assertThrows(FileHostException::class.java) { resolve(missing) }
        assertEquals(1, missing.requestsTo(contents).size)
        val e = assertThrows(FileHostException::class.java) {
            resolve(FakeHttp().on("POST", accounts, 403, "<html>Cloudflare</html>"))
        }
        assertTrue("403" in e.message!!, e.message)
    }

    @Test
    fun oneGuestAccountServesAllLinks() {
        val http = guest().on("GET", contents, 200, """{"status":"ok","data":{"type":"folder","children":{}}}""")
        val resolver = resolver(http)
        resolver.resolve(FileHostLink("https://gofile.io/d/aaaa"), FileHostContext())
        resolver.resolve(FileHostLink("https://gofile.io/d/bbbb"), FileHostContext())
        assertEquals(1, http.requestsTo(accounts).size)
    }
}
