package xdm.app.ui.components

import xdm.app.AppContext
import xdm.app.DownloadStats
import xdm.app.I8N.text
import xdm.app.utils.ScaledEmptyBorder
import xdm.app.utils.px
import xdm.core.util.FormatHelper.formatSize
import xdm.core.util.FormatHelper.toLongEta
import xdm.manager.DbRecord
import xdm.manager.RecordStatus
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.event.HierarchyEvent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.Timer
import javax.swing.border.CompoundBorder
import javax.swing.border.MatteBorder

/**
 * The line under the download list: the speed of all downloads together, then how many there are of each kind
 * and how much is left. Counts the whole list, whatever the filter shows. Refreshed every second while it is
 * on screen; [onStalled] is called when a download stopped receiving, for its row to show it.
 */
class TotalsBar(private val onStalled: () -> Unit) : JPanel(BorderLayout(18.px, 0)) {
    private val lblSpeed = JLabel()
    private val lblTotals = object : JLabel() {
        // Cut short in a narrow window instead of widening it; the tooltip has everything.
        override fun getMinimumSize() = Dimension(0, super.getMinimumSize().height)
    }
    private val timer = Timer(1000) { refresh() }
    private var moving = emptySet<Long>()

    init {
        background = AppTheme.listBackground
        border = CompoundBorder(MatteBorder(1, 0, 0, 0, AppTheme.sidebarBorder), ScaledEmptyBorder(7, 14, 7, 14))
        lblSpeed.font = lblSpeed.font.deriveFont(Font.BOLD)
        lblTotals.foreground = AppTheme.listInfoForeground
        add(lblSpeed, BorderLayout.WEST)
        add(lblTotals, BorderLayout.CENTER)
        addHierarchyListener { e ->
            if (e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() == 0L) return@addHierarchyListener
            if (isShowing) {
                refresh()
                timer.start()
            } else timer.stop()
        }
    }

    private fun refresh() {
        val records = AppContext.db.filter { true }
        show(Totals.of(records), DownloadStats.snapshot())
        val now = records.filter { DownloadStats.speedOf(it.id) > 0 }.mapTo(HashSet()) { it.id }
        val stalled = moving.any { it !in now }
        moving = now
        if (stalled) onStalled()
    }

    internal fun show(totals: Totals, stats: DownloadStats.Snapshot) {
        lblSpeed.text = "↓ " + speedText(stats.speed)
        val parts = totals.describe(stats)
        lblTotals.text = parts.joinToString("   •   ")
        toolTipText = "<html>" + (parts + text("SB_PEAK").format(speedText(stats.peak))).joinToString("<br>") + "</html>"
    }

    /** What the list adds up to. */
    data class Totals(
        val downloading: Int, val waiting: Int, val stopped: Int, val finished: Int, val finishedBytes: Long,
        /** Bytes missing from the running and waiting downloads whose size is known, and how many have none yet. */
        val remaining: Long, val unknownSize: Int,
    ) {
        fun describe(stats: DownloadStats.Snapshot): List<String> = buildList {
            add(text("SB_DOWNLOADING").format(downloading))
            if (waiting > 0) add(text("SB_WAITING").format(waiting))
            if (stopped > 0) add(text("SB_STOPPED").format(stopped))
            val left = formatSize(remaining.toDouble())
            when {
                remaining <= 0 -> {}
                // A time would only be about a part of what is left.
                unknownSize > 0 -> add(text("SB_REMAINING_MORE").format(left, unknownSize))
                stats.speed > 0 -> add(text("SB_REMAINING_TIME").format(left, toLongEta((remaining / stats.speed).toLong() + 1)))
                else -> add(text("SB_REMAINING").format(left))
            }
            if (finished > 0) add(text("SB_FINISHED").format(finished, formatSize(finishedBytes.toDouble())))
            if (stats.session > 0) add(text("SB_SESSION").format(formatSize(stats.session.toDouble())))
        }

        companion object {
            fun of(records: List<DbRecord>): Totals {
                val finished = records.filter { it.status == RecordStatus.FINISHED }
                val waiting = records.filter { it.status == RecordStatus.READY }
                val stopped = records.count { it.status.isStopped }
                val running = records.filter { it.status != RecordStatus.FINISHED && it.status != RecordStatus.READY && !it.status.isStopped }
                val (known, unknown) = (running + waiting).partition { it.size > 0 }
                return Totals(
                    running.size, waiting.size, stopped, finished.size, finished.sumOf { maxOf(it.size, 0L) },
                    known.sumOf { maxOf(it.size - it.downloaded, 0L) }, unknown.size,
                )
            }
        }
    }

    companion object {
        fun speedText(bytesPerSecond: Float): String = formatSize(bytesPerSecond.toDouble()) + "/s"
    }
}
