package xdm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import xdm.app.AppContext
import xdm.app.BatchRequest
import xdm.app.BatchRequestItem
import xdm.app.BrowserDownloads
import xdm.app.DesktopUiSink
import xdm.app.I8N
import xdm.app.IAppInstance
import xdm.app.VideoDownloadDefaults
import xdm.app.filehosts.FileHosts
import xdm.app.filehosts.ResolvedFile
import xdm.app.ui.screens.BatchDownloadDialog
import xdm.app.ui.screens.NewDownloadWindow
import xdm.capture.StreamingVideoDisplayInfo
import xdm.core.downloaders.HttpDownloadTaskInfo
import xdm.core.util.CoreUtils
import java.awt.GraphicsEnvironment
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JTextField
import javax.swing.SwingUtilities

/** Only what was clicked in the browser opens the progress and complete windows. */
class BrowserWindowsTest : DownloadManagerTestBase() {
    private val opened = CopyOnWriteArrayList<Pair<String, Long>>()

    @BeforeEach
    fun recordWindows() {
        config.showDownloadProgressWindow = true
        config.maxParallelDownloads = 20
        I8N.loadTexts("en", { I8N::class.java.getResourceAsStream("/lang/$it.txt") }, null)
        AppContext.app = Proxy.newProxyInstance(
            IAppInstance::class.java.classLoader, arrayOf(IAppInstance::class.java)
        ) { _, method, args ->
            when (method.name) {
                "showProgressWindow" -> if (args[2] == false) opened += "progress" to args[0] as Long
                "showDownloadCompleteWindow" -> opened += "complete" to args[0] as Long
            }
            null
        } as IAppInstance
    }

    /** Offers last for the whole run, so ids must not repeat from one test to the next, as they never do in XDM. */
    private fun task() = httpTask(CoreUtils.uniqueId())

    /** The ids [start] added, once they run, after pretending they finished. */
    private fun added(start: () -> Unit): List<Long> {
        val before = appDB.filter { true }.map { it.id }.toSet()
        start()
        remember()
        val ids = appDB.filter { true }.map { it.id }.filter { it !in before }
        assertTrue(ids.isNotEmpty())
        assertTrue(waitFor { activeSessions().keys.containsAll(ids) }, "not started: $ids")
        ids.forEach { DesktopUiSink.downloadCompleteDialog(it, dir.path, "f.bin", 1) }
        return ids
    }

    private fun windowsOf(ids: List<Long>) = opened.filter { it.second in ids }.map { it.first }

    private fun assertQuiet(ids: List<Long>) = assertEquals(emptyList<String>(), windowsOf(ids))

    private fun assertShown(ids: List<Long>) = assertEquals(listOf("progress", "complete"), windowsOf(ids))

    /** Fills in the New Download window for [captured] (null: opened from the menu) and starts it. */
    private fun fromWindow(captured: HttpDownloadTaskInfo?) = added {
        assumeFalse(GraphicsEnvironment.isHeadless())
        SwingUtilities.invokeAndWait {
            val window = NewDownloadWindow()
            fun field(name: String) = NewDownloadWindow::class.java.getDeclaredField(name).apply { isAccessible = true }
            field("taskInfo").set(window, captured)
            (field("txtUrl").get(window) as JTextField).text = captured?.url ?: "$hangingBase/typed.bin"
            (field("txtFileName").get(window) as JTextField).text = "typed.bin"
            NewDownloadWindow::class.java.getDeclaredMethod("createDownload", Boolean::class.java).apply { isAccessible = true }
                .invoke(window, true)
            window.dispose()
        }
    }

    @Test
    fun aLinkClickedInTheBrowserOpensThem() {
        val captured = task().also { BrowserDownloads.offer(it.id) }
        val ids = fromWindow(captured)
        assertFalse(captured.id in ids, "the download has an id of its own")
        assertShown(ids)

        // "Start download immediately": the captured download itself, without the dialog.
        val direct = task().also { BrowserDownloads.offer(it.id) }
        assertShown(added { BrowserDownloads.startedFrom(direct.id) { dm.startHttpDownload(direct) } })
    }

    @Test
    fun aVideoPickedInTheBrowserOpensThem() {
        val video = task()
        tracker.addVideoHttp(listOf(video to StreamingVideoDisplayInfo()))
        assertQuiet(added { VideoDownloadDefaults.startWithoutDialog(video.id, "clip.mp4") })
        BrowserDownloads.offer(video.id)
        assertShown(added { VideoDownloadDefaults.startWithoutDialog(video.id, "clip.mp4") })
    }

    @Test
    fun nothingElseDoes() {
        assertQuiet(fromWindow(null))
        assertQuiet(fromWindow(task())) // a Restart fills the window in too
        val file = ResolvedFile("GoFile", "https://x.test", "https://x.test", "a.bin", "", "$hangingBase/a.bin", null, emptyMap())
        assertQuiet(added { dm.startHttpDownload(FileHosts.task(file, dir.path)) })

        // Batches, pasted or the browser's "Download all", as one download or one per link.
        for (fromBrowser in listOf(false, true)) for (asOne in listOf(false, true)) {
            config.batchAsOneFromClipboard = asOne
            config.batchAsOneFromBrowser = asOne
            val ids = added {
                SwingUtilities.invokeAndWait {
                    val items = (1..2).map { BatchRequestItem("$hangingBase/$fromBrowser-$asOne-$it.bin") }
                    BatchDownloadDialog(null, BatchRequest(items, fromBrowser, pageTitle = "Page $fromBrowser $asOne")).btnOk.doClick()
                }
            }
            assertEquals(if (asOne) 1 else 2, ids.size)
            assertQuiet(ids)
        }
    }

    @Test
    fun aRestartKeepsThePageAFileHostsLinkCameFrom() {
        val file = ResolvedFile("Bunkr", "https://x.test/a", "https://x.test/f", "a.bin", "", "$hangingBase/a.bin", null, emptyMap())
        val old = FileHosts.task(file, dir.path)
        val id = fromWindow(old.copy(id = CoreUtils.uniqueId())).single()
        assertEquals(old.extractor, taskDB.getHttpTask(id)?.extractor)
    }

    @Test
    fun resumingOpensNoWindowWhereverItCameFrom() {
        val pasted = added { dm.startHttpDownload(task()) }.single()
        val clicked = task().also { BrowserDownloads.offer(it.id) }
        val browser = added { BrowserDownloads.startedFrom(clicked.id) { dm.startHttpDownload(clicked) } }.single()
        for (id in listOf(pasted, browser)) {
            dm.stopDownload(id)
            assertTrue(waitFor(20_000) { id !in activeSessions().keys })
        }
        opened.clear()
        for (id in listOf(pasted, browser)) {
            dm.resumeDownload(id)
            assertTrue(waitFor { id in activeSessions().keys })
        }
        remember()
        assertEquals(emptyList<Pair<String, Long>>(), opened.toList())
    }

    @Test
    fun theyAreRememberedAcrossARestartUntilTheyEnd() {
        BrowserDownloads.offer(11L)
        BrowserDownloads.startedFrom(11L) { BrowserDownloads.added(12) }
        BrowserDownloads.added(13)
        assertEquals("12 new", File(dir, BrowserDownloads.FILE).readText())

        // Another data folder, then back: read from the file again, as after a restart.
        AppContext.configDir = File(dir, "other").apply { mkdirs() }.path
        assertFalse(12L in BrowserDownloads)
        AppContext.configDir = dir.absolutePath
        assertTrue(12L in BrowserDownloads)
        assertFalse(13L in BrowserDownloads)

        assertFalse(BrowserDownloads.isFirstStart(13))
        assertTrue(BrowserDownloads.isFirstStart(12), "waited in the queue until now")
        assertFalse(BrowserDownloads.isFirstStart(12))
        assertEquals("12", File(dir, BrowserDownloads.FILE).readText(), "as older versions wrote it: they had started")
        BrowserDownloads.remove(12)
        assertFalse(12L in BrowserDownloads)
    }
}
