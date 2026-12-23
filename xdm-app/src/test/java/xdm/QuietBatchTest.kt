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
import xdm.app.DesktopUiSink
import xdm.app.I8N
import xdm.app.IAppInstance
import xdm.app.QuietDownloads
import xdm.app.ui.screens.BatchDownloadDialog
import java.awt.GraphicsEnvironment
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities

/** Several links pasted at once open no windows; one link, or the browser's "Download all", still does. */
class QuietBatchTest : DownloadManagerTestBase() {
    private val windows = CopyOnWriteArrayList<Pair<String, Long>>()

    @BeforeEach
    fun recordWindows() {
        config.showDownloadProgressWindow = true
        config.maxParallelDownloads = 10
        I8N.loadTexts("en", { I8N::class.java.getResourceAsStream("/lang/$it.txt") }, null)
        AppContext.app = Proxy.newProxyInstance(
            IAppInstance::class.java.classLoader, arrayOf(IAppInstance::class.java)
        ) { _, method, args ->
            if (method.name == "showProgressWindow" || method.name == "showDownloadCompleteWindow") windows += method.name to args[0] as Long
            null
        } as IAppInstance
    }

    /** Presses Download in the batch dialog and returns the ids it added. */
    private fun download(count: Int, fromBrowser: Boolean, asOne: Boolean): List<Long> {
        assumeFalse(GraphicsEnvironment.isHeadless())
        config.batchAsOneFromClipboard = asOne
        config.batchAsOneFromBrowser = asOne
        val before = appDB.filter { true }.map { it.id }.toSet()
        SwingUtilities.invokeAndWait {
            val items = (1..count).map { BatchRequestItem("$hangingBase/$count-$it.bin") }
            BatchDownloadDialog(null, BatchRequest(items, fromBrowser, pageTitle = "Page $count $fromBrowser $asOne")).btnOk.doClick()
        }
        remember()
        return appDB.filter { true }.map { it.id }.filter { it !in before }
    }

    private fun opened(ids: List<Long>) = windows.filter { it.second in ids }.map { it.first }

    @Test
    fun pastedLinksOpenNoWindows() {
        val each = download(3, fromBrowser = false, asOne = false)
        assertEquals(3, each.size)
        assertTrue(waitFor { activeSessions().keys.containsAll(each) })
        assertEquals(emptyList<String>(), opened(each))
        each.forEach { DesktopUiSink.downloadCompleteDialog(it, dir.path, "f.bin", 1) }
        assertEquals(emptyList<String>(), opened(each))

        val one = download(2, fromBrowser = false, asOne = true)
        assertEquals(1, one.size)
        assertTrue(waitFor { activeSessions().keys.containsAll(one) })
        assertEquals(emptyList<String>(), opened(one))
    }

    @Test
    fun aSingleLinkAndTheBrowsersBatchStillDo() {
        val single = download(1, fromBrowser = false, asOne = false)
        val browser = download(2, fromBrowser = true, asOne = false)
        val browserAsOne = download(2, fromBrowser = true, asOne = true)
        assertEquals(listOf(1, 2, 1), listOf(single.size, browser.size, browserAsOne.size))
        for (ids in listOf(single, browser, browserAsOne)) {
            assertTrue(waitFor { opened(ids).size == ids.size }, "windows for $ids: ${opened(ids)}")
        }
        DesktopUiSink.downloadCompleteDialog(single[0], dir.path, "f.bin", 1)
        assertEquals(listOf("showProgressWindow", "showDownloadCompleteWindow"), opened(single))
    }

    @Test
    fun theyAreRememberedAcrossARestartUntilTheyEnd() {
        QuietDownloads.add(listOf(11, 12))
        assertEquals("11\n12", File(dir, QuietDownloads.FILE).readText())

        // Another data folder, then back: read from the file again, as after a restart.
        AppContext.configDir = File(dir, "other").apply { mkdirs() }.path
        assertFalse(11L in QuietDownloads)
        AppContext.configDir = dir.absolutePath
        assertTrue(11L in QuietDownloads)

        QuietDownloads.remove(11)
        assertFalse(11L in QuietDownloads)
        assertTrue(12L in QuietDownloads)
    }
}
