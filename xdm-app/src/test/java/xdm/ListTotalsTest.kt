package xdm

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import xdm.app.AppMain
import xdm.app.DesktopUiSink
import xdm.app.DownloadStats
import xdm.app.I8N
import xdm.app.filehosts.loadEnglish
import xdm.app.ui.components.DownloadRowPanel
import xdm.app.ui.components.TotalsBar
import xdm.core.downloaders.DownloadType
import xdm.manager.DbRecord
import xdm.manager.RecordStatus
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.BoxLayout
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** The speed column and the totals under the list. `-Dxdm.dumpList=<folder>` writes a picture of them. */
class ListTotalsTest : DownloadManagerTestBase() {
    private val mb = 1024L * 1024

    @BeforeEach
    fun english() = loadEnglish()

    @AfterEach
    fun reset() {
        DownloadStats.reset()
        loadEnglish()
    }

    private fun record(id: Long, status: RecordStatus, size: Long, downloaded: Long = 0, name: String = "file-$id.mp4") = DbRecord(
        id = id, size = size, downloaded = downloaded, progress = if (size > 0) (downloaded * 100 / size).toInt() else 0,
        date = 1_766_500_000_000, fileName = name, eta = if (status == RecordStatus.DOWNLOADING) 95 else 0, speed = 0f, selected = false,
        status = status, downloadType = DownloadType.Http,
    )

    @Test
    fun speedsAreAddedUpAndForgottenWhenNothingArrives() {
        var time = 0L
        DownloadStats.now = { time }
        DownloadStats.update(1, 100f, 5000) // resumed: these bytes are from before
        DownloadStats.update(2, 50f, 0)
        DownloadStats.update(1, 120f, 5300)
        assertEquals(DownloadStats.Snapshot(170f, 300, 170f), DownloadStats.snapshot())

        time = DownloadStats.STALE_MS + 1
        DownloadStats.update(2, 60f, 40)
        assertEquals(0f, DownloadStats.speedOf(1), "nothing arrived for a while")
        assertEquals(DownloadStats.Snapshot(60f, 340, 170f), DownloadStats.snapshot())

        DesktopUiSink.progress(1, null, 5400, 9000, 30f, 0, 0, emptyList(), emptyList(), null)
        assertEquals(30f, DownloadStats.speedOf(1))
        DesktopUiSink.hideProgress(1)
        assertEquals(0f, DownloadStats.speedOf(1))
    }

    @Test
    fun totalsSayWhatIsLeftAndWhatIsNotKnown() {
        val list = listOf(
            record(1, RecordStatus.DOWNLOADING, 100 * mb, 40 * mb), record(2, RecordStatus.READY, 50 * mb, 10 * mb),
            record(3, RecordStatus.ERROR, 900 * mb), record(4, RecordStatus.PAUSED, 0),
            record(5, RecordStatus.FINISHED, 30 * mb, 30 * mb), record(6, RecordStatus.FINISHED, 20 * mb, 20 * mb),
        )
        val known = TotalsBar.Totals.of(list)
        assertEquals(TotalsBar.Totals(1, 1, 2, 2, 50 * mb, 100 * mb, 0), known)
        val size = { n: Long -> xdm.core.util.FormatHelper.formatSize((n * mb).toDouble()) }
        assertEquals(
            listOf("1 downloading", "1 waiting", "2 stopped", "${size(100)} left, about 1m", "2 completed (${size(50)})", "${size(7)} received since XDM opened"),
            known.describe(DownloadStats.Snapshot((mb).toFloat(), 7 * mb, 0f)).map { it.replace(Regex(" +"), " ") },
        )
        val some = TotalsBar.Totals.of(list + record(7, RecordStatus.READY, 0))
        assertEquals("${size(100)} left, plus 1 of unknown size", some.describe(DownloadStats.Snapshot(1f, 0, 0f))[3])
        assertEquals(listOf("0 downloading"), TotalsBar.Totals.of(emptyList()).describe(DownloadStats.Snapshot(0f, 0, 0f)))
    }

    private fun all(c: Component): List<Component> = listOf(c) + ((c as? Container)?.components?.flatMap(::all) ?: emptyList())

    @Test
    fun speedsAndBarsLineUpFromRowToRow() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        I8N.loadTexts("pt-br", { I8N::class.java.getResourceAsStream("/lang/$it.txt") }, null)
        SwingUtilities.invokeAndWait {
            AppMain.setupTheme("dark")
            DownloadStats.update(1, 3.4f * mb, 40 * mb)
            DownloadStats.update(2, 812f * 1024, 10 * mb)
            val list = listOf(
                record(1, RecordStatus.DOWNLOADING, 891 * mb, 40 * mb, "video de exemplo com um nome bem comprido.mp4"),
                record(2, RecordStatus.DOWNLOADING, 50 * mb, 10 * mb), record(3, RecordStatus.DOWNLOADING, 0),
                record(4, RecordStatus.READY, 728 * mb, 408 * mb), record(5, RecordStatus.ERROR, 922 * mb, 354 * mb),
                record(6, RecordStatus.PAUSED, 90 * mb, 30 * mb), record(7, RecordStatus.FINISHED, 250 * mb, 250 * mb),
            )
            val page = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS) }
            val rows = list.map { rec -> DownloadRowPanel().apply { update(rec, true); showFileIcon(rec) } }
            rows.forEach { page.add(it.root) }
            page.add(TotalsBar {}.apply { show(TotalsBar.Totals.of(list), DownloadStats.snapshot().copy(session = 1500 * mb)) })
            page.setSize(1100, page.preferredSize.height)
            fun layOut(c: Component) { c.doLayout(); (c as? Container)?.components?.forEach(::layOut) }
            layOut(page)

            val speeds = rows.take(3).map { row -> all(row.root).filterIsInstance<JLabel>().single { it.text.orEmpty().endsWith("/s") } }
            assertEquals(1, speeds.map { SwingUtilities.convertPoint(it, it.width, 0, page).x }.toSet().size, "one column")
            assertEquals("0 B/s", speeds[2].text)
            assertEquals(0, rows.drop(3).sumOf { row -> all(row.root).filterIsInstance<JLabel>().count { it.text.orEmpty().endsWith("/s") } })

            System.getProperty("xdm.dumpList")?.let { folder ->
                val image = BufferedImage(page.width, page.height, BufferedImage.TYPE_INT_RGB)
                image.createGraphics().let { page.printAll(it); it.dispose() }
                File(folder).mkdirs()
                ImageIO.write(image, "png", File(folder, "lista.png"))
            }
        }
    }
}
