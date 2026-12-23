package xdm.app.update

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import xdm.DownloadManagerTestBase
import xdm.app.filehosts.loadEnglish
import xdm.app.utils.win.Win32Registry
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Random

class ForkUpdaterTest : DownloadManagerTestBase() {
    private val hash = "ab".repeat(32)
    private val installer = ByteArray(300_000).apply { Random(3).nextBytes(this) }
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/xdm.msi") { ex ->
            ex.sendResponseHeaders(200, installer.size.toLong())
            ex.responseBody.use { it.write(installer) }
        }
        start()
    }

    @AfterEach
    fun stop() = http.stop(0)

    private fun release(
        tag: String, asset: String = "xdm-x-x64.msi", digest: String? = "sha256:$hash", extra: String = "",
        host: String = "https://github.com",
    ) = """{"tag_name":"$tag","body":"- news of $tag","draft":false,"prerelease":false$extra,"assets":[
        {"name":"$asset","size":10,"browser_download_url":"$host/Erchies/xdm/releases/download/$tag/$asset"${digest?.let { ",\"digest\":\"$it\"" }.orEmpty()}}]}"""

    private fun newest(vararg releases: String) = ForkUpdater.newest(releases.joinToString(",", "[", "]"), "9.0.1302", "x64")

    @Test
    fun picksTheHighestReleaseWithAnInstaller() {
        val found = newest(release("v9.0.1303"), release("v9.0.1310"), release("v9.0.1302"), release("v8.0.25.9", "xdm-win.zip"))!!
        assertEquals("9.0.1310", found.version)
        assertEquals("- news of v9.0.1310", found.notes)
        assertEquals(hash, found.sha256)
        assertEquals(10L, found.size)
        assertEquals("xdm-x-x64.msi", found.fileName)
    }

    @Test
    fun leavesOutWhatItShouldNotInstall() {
        assertNull(newest(release("v9.0.1302")), "the version already running")
        assertNull(newest(release("v9.0.1303", extra = ""","draft":true""")))
        assertNull(newest(release("v9.0.1303", extra = ""","prerelease":true""")))
        assertNull(newest(release("v9.9.9", asset = "xdm-fork-win.zip")), "a release of the C# version")
        assertNull(newest(release("v9.0.1303", asset = "xdm-x-arm64.msi")), "for another processor")
        assertNull(newest(release("v9.0.1303", digest = null)), "nothing to check the file against")
        assertNull(newest(release("v9.0.1303", digest = "sha1:abc")))
        assertNull(newest(release("v9.0.1303", asset = "..\\\\x-x64.msi")), "a name that leaves the folder")
        assertNull(newest(release("v9.0.1303", host = "https://github.com.evil.test")))
        assertNull(newest(release("v9.0.1303", host = "http://github.com")))
        assertNull(newest())
    }

    private fun published(size: Long = installer.size.toLong(), sha: String? = null, path: String = "xdm.msi") = ForkRelease(
        "9.0.1303", "", "xdm-9.0.1303-x64.msi", "http://127.0.0.1:${http.address.port}/$path", size,
        sha ?: MessageDigest.getInstance("SHA-256").digest(installer).joinToString("") { "%02x".format(it) },
    )

    @Test
    fun downloadsTheInstallerAndDropsOlderOnes() {
        val folder = File(dir, "update").apply { mkdirs() }
        File(folder, "xdm-9.0.1301-x64.msi").writeText("old")
        File(folder, "install.log").writeText("kept")
        var last = 0L
        val msi = ForkUpdater.download(published(), folder, { false }) { last = it }!!
        assertArrayEquals(installer, msi.readBytes())
        assertEquals(installer.size.toLong(), last)
        assertEquals(setOf("xdm-9.0.1303-x64.msi", "install.log"), folder.list()!!.toSet())
    }

    @Test
    fun aFileThatIsNotTheOnePublishedIsNotKept() {
        loadEnglish()
        val folder = File(dir, "update")
        for (bad in listOf(published(sha = hash), published(size = 299_999), published(size = 300_001), published(path = "none"))) {
            assertThrows(IOException::class.java) { ForkUpdater.download(bad, folder, { false }) {} }
            assertTrue(folder.list()!!.isEmpty(), "left behind: ${folder.list()!!.toList()}")
        }
        assertNull(ForkUpdater.download(published(), folder, { true }) {}, "cancelled")
        assertTrue(folder.list()!!.isEmpty())
    }

    @Test
    fun theScriptInstallsAndThenOpensXdmAgain() {
        val lines = ForkUpdater.SCRIPT.lines()
        assertTrue(ForkUpdater.SCRIPT.all { it.code < 128 }, "cmd reads it in the console's code page")
        assertTrue("/wait" in lines[1] && "/passive" in lines[1], lines[1])
        assertEquals("start \"\" \"%XDM_LAUNCHER%\"", lines[2])
    }

    /** Throws if the script did not run; programs that end at once stand in for Windows Installer and XDM. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun handsOverToTheInstallerFromAFolderWithAnyName() {
        val system = File(System.getenv("SystemRoot"), "System32")
        val folder = File(dir, "João & Cia (1)").apply { mkdirs() }
        val msi = File(folder, "xdm.msi").apply { writeText("x") }
        // whoami refuses the installer's arguments and exits; the script then goes on to the "launcher".
        ForkUpdater.install(msi, Installation(File(system, "whoami.exe"), perUser = true), File(system, "whoami.exe"))
        assertEquals(ForkUpdater.SCRIPT, File(folder, "install.cmd").readText())
    }

    /** Where an installation for all users leaves its folder; read here with a value every Windows has. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun readsTheMachinesRegistry() {
        val build = Win32Registry.getMachineString("SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion", "CurrentBuildNumber")
        assertTrue(build.orEmpty().toIntOrNull() != null, "read '$build'")
        assertNull(Win32Registry.getMachineString("SOFTWARE\\XDM no such key", "InstallPath"))
    }

    @Test
    fun aDevelopmentRunIsNotAnInstallation() {
        assertNull(ForkUpdater.installation())
    }
}
