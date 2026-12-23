package xdm

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import xdm.app.filehosts.FileHostClient
import xdm.app.filehosts.FileHostException
import xdm.app.filehosts.FileHostNetworkException
import xdm.app.filehosts.FileHostRefresh
import xdm.app.filehosts.FileHostSettings
import xdm.app.filehosts.FileHosts
import xdm.app.filehosts.ResolvedFile
import xdm.core.downloaders.ExtractorSource
import xdm.manager.RecordStatus
import java.io.File
import java.net.InetSocketAddress
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList

/** File host downloads through the real [xdm.manager.DownloadManager], against a local server. */
class FileHostDownloadTest : DownloadManagerTestBase() {
    private val data = ByteArray(4 * 1024 * 1024).apply { Random(11).nextBytes(this) }
    private val fileServer = LocalFileServer(data)
    private val delays = FileHostRefresh.delaysMs
    private val locate = FileHostRefresh.locate

    @AfterEach
    fun restore() {
        FileHostRefresh.delaysMs = delays
        FileHostRefresh.locate = locate
        fileServer.stop()
    }

    private fun file(name: String, url: String, host: String = "Bunkr", date: Long? = null) = ResolvedFile(
        host, "https://bunkr.si/a/album", "https://bunkr.si/f/$name", name, "Album", url, null,
        mapOf("Referer" to listOf("https://x.test/")), null, date,
    )

    @Test
    fun anExpiredLinkIsAskedForAgainAndTheFileGetsItsUploadDate() {
        val uploaded = 1_700_000_000_000L
        val asked = CopyOnWriteArrayList<ExtractorSource>()
        FileHostRefresh.delaysMs = longArrayOf(100, 100, 100)
        FileHostRefresh.locate = { asked += it; file("clip.bin", fileServer.url("new")) }

        val folder = File(dir, "Album") // not there yet: the download makes it
        val task = FileHosts.task(file("clip.bin", fileServer.url("old"), date = uploaded), folder.path)
        dm.startHttpDownload(task)
        remember()
        assertTrue(waitFor(20_000) { (appDB.getById(task.id)?.downloaded ?: 0L) in 1 until data.size / 2L }, "no progress")

        fileServer.requests.clear()
        fileServer.validToken = "new"
        assertTrue(
            waitFor(60_000) { appDB.getById(task.id)?.status == RecordStatus.FINISHED },
            "did not finish after the link expired: ${appDB.getById(task.id)?.status}",
        )
        remember()

        val output = File(folder, "clip.bin")
        assertArrayEquals(data, output.readBytes())
        assertTrue(waitFor { output.lastModified() == uploaded }, "modified date is ${output.lastModified()}")
        assertEquals("https://bunkr.si/f/clip.bin", asked.first().pageUrl)
        assertTrue(
            fileServer.requests.any { it.query == "token=new" && it.rangeStart > 0 }, "started over instead of resuming",
        )
    }

    @Test
    fun aSecondBunkrFileWaitsForTheFirstWhileOtherHostsGoOn() {
        config.maxParallelDownloads = 4
        fun start(name: String, host: String) =
            dm.startHttpDownload(FileHosts.task(file(name, "$hangingBase/$name", host), dir.path)).also { remember() }

        val first = start("a.bin", "Bunkr")
        val second = start("b.bin", "Bunkr")
        val other = start("c.bin", "GoFile")
        assertTrue(waitFor { activeSessions().keys == setOf(first, other) }, "active: ${activeSessions().keys}")
        assertEquals(listOf(second), queuedIds())

        dm.stopDownload(first)
        assertTrue(waitFor(20_000) { activeSessions().keys == setOf(second, other) }, "active: ${activeSessions().keys}")
        remember()
    }

    @Test
    fun theClientPostsAndKeepsTheBodyOfErrors() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api") { ex ->
            val type = ex.requestHeaders.getFirst("Content-Type")
            val answer = "${ex.requestMethod} $type ${ex.requestHeaders.getFirst("X-Token")} ${ex.requestBody.readBytes().decodeToString()} é"
            val body = answer.toByteArray(Charsets.ISO_8859_1)
            ex.responseHeaders.add("Content-Type", "text/plain; charset=iso-8859-1")
            ex.sendResponseHeaders(401, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            FileHostClient().use { client ->
                val headers = mapOf("Content-Type" to "application/json", "X-Token" to "t")
                val response = client.send("POST", "$base/api", headers, """{"id":"1"}""".toByteArray())
                assertEquals(401, response.status)
                assertEquals("""POST application/json t {"id":"1"} é""", response.body)
                assertEquals(404, client.send("GET", "$base/none", emptyMap(), null).status)
            }
        } finally {
            server.stop(0)
        }
        FileHostClient().use { client ->
            assertThrows(FileHostNetworkException::class.java) { client.send("GET", "http://127.0.0.1:1/", emptyMap(), null) }
            assertThrows(FileHostException::class.java) { client.send("GET", "not a url", emptyMap(), null) }
        }
    }

    @Test
    fun onlyHostDownloadsAreQuietAndOnlyWhenAsked() {
        val album = dm.startHttpDownload(FileHosts.task(file("a.bin", "$hangingBase/a"), dir.path), runNow = false)
        val ordinary = dm.startHttpDownload(httpTask(), runNow = false)
        assertFalse(FileHosts.isQuiet(album), "XDM's own window setting decides by default")
        FileHostSettings(quiet = true).save(dir.path)
        assertTrue(FileHosts.isQuiet(album))
        assertFalse(FileHosts.isQuiet(ordinary))
    }

    @Test
    fun knowsWhatIsAlreadyDownloadedOrQueued() {
        val folder = File(dir, "Album").apply { mkdirs() }
        File(folder, "done.bin").writeText("x")
        dm.startHttpDownload(FileHosts.task(file("later.bin", "$hangingBase/later"), folder.path), runNow = false)

        assertTrue(FileHosts.isAlreadyThere("done.bin", folder.path))
        assertTrue(FileHosts.isAlreadyThere("Later.bin", folder.path))
        assertFalse(FileHosts.isAlreadyThere("later.bin", dir.path), "same name in another folder")
        assertFalse(FileHosts.isAlreadyThere("new.bin", folder.path))
    }
}
