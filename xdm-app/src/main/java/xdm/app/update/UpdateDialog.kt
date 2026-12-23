package xdm.app.update

import xdm.app.AppContext
import xdm.app.I8N.text
import xdm.app.utils.AppExit
import xdm.app.utils.ScaledEmptyBorder
import xdm.app.utils.SingleWindows
import xdm.app.utils.openInDefaultBrowser
import xdm.app.utils.px
import xdm.app.utils.sameWidth
import xdm.app.utils.scaledSize
import xdm.app.utils.windowIconImages
import xdm.core.util.FormatHelper
import xdm.core.util.Logger
import java.awt.BorderLayout
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.UIManager

/** "Check for update": looks for a release of this fork, shows what is new and, once confirmed, installs it. */
class UpdateDialog internal constructor(owner: Window?, private val current: String) : JDialog(owner) {
    private val lblMessage = message()
    private val txtNotes = JTextArea(8, 40).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
    }
    private val notes = JScrollPane(txtNotes)
    private val lblInfo = message()
    private val progress = JProgressBar(0, 1000)
    private val btnAction = JButton(text("UPD_BTN"))
    private val btnClose = JButton(text("UPD_LATER"))
    private var action: () -> Unit = {}

    @Volatile
    private var cancelled = false

    init {
        title = text("UPD_TITLE")
        iconImages = windowIconImages
        defaultCloseOperation = DISPOSE_ON_CLOSE
        val south = JPanel(BorderLayout(0, 10.px)).apply {
            add(JPanel(BorderLayout(0, 8.px)).apply {
                add(lblInfo, BorderLayout.NORTH)
                add(progress, BorderLayout.SOUTH)
            }, BorderLayout.NORTH)
            add(JPanel().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                add(Box.createHorizontalGlue())
                add(btnClose)
                add(Box.createRigidArea(scaledSize(10, 0)))
                add(btnAction)
            }, BorderLayout.SOUTH)
        }
        contentPane.add(JPanel(BorderLayout(0, 10.px)).apply {
            border = ScaledEmptyBorder(14, 14, 14, 14)
            add(lblMessage, BorderLayout.NORTH)
            add(notes, BorderLayout.CENTER)
            add(south, BorderLayout.SOUTH)
        })
        btnClose.addActionListener { dispose() }
        btnAction.addActionListener { action() }
        rootPane.defaultButton = btnAction
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                cancelled = true
            }
        })
        size = scaledSize(480, 360)
        sameWidth(btnAction, btnClose)
        setLocationRelativeTo(owner)
        showBusy(text("UPD_CHECKING"))
    }

    /** A wrapping, label-like text. */
    private fun message() = JTextArea().apply {
        isEditable = false
        isFocusable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        border = null
        font = UIManager.getFont("Label.font")
        // Measured at the dialog's width, so the wrapped lines get their height.
        setSize(440.px, Short.MAX_VALUE.toInt())
    }

    private fun show(message: String, info: String = "", notesText: String? = null, close: String, button: String? = null, onClick: () -> Unit = {}) {
        lblMessage.text = message
        lblInfo.text = info
        txtNotes.text = notesText.orEmpty()
        txtNotes.caretPosition = 0
        notes.isVisible = notesText != null
        progress.isVisible = false
        btnClose.text = close
        btnAction.isVisible = button != null
        btnAction.text = button ?: btnAction.text
        action = onClick
        revalidate()
        repaint()
    }

    private fun showBusy(message: String) {
        show(message, close = text("ND_CANCEL"))
        progress.isVisible = true
        progress.isIndeterminate = true
    }

    internal fun showNone() = show(text("UPD_NONE").format(current), close = text("UPD_CLOSE"))

    /** What the release brings, and the button that installs it, or opens its page for a copy that can't. */
    internal fun showFound(release: ForkRelease, installation: Installation?, pending: Boolean) {
        val message = text("UPD_FOUND").format(release.version, current)
        if (installation == null) {
            show(message, text("UPD_NOT_INSTALLED"), release.notes, text("UPD_LATER"), text("UPD_BTN_PAGE")) {
                UpdateChecker.loadConfig()?.let { openInDefaultBrowser(it.downloadUrl) }
                dispose()
            }
            return
        }
        val info = text("UPD_INFO").format(FormatHelper.formatSize(release.size.toDouble())) +
            if (pending) " " + text("UPD_PENDING") else ""
        show(message, info, release.notes, text("UPD_LATER"), text("UPD_BTN")) { update(release, installation) }
    }

    internal fun showDownloading(downloaded: Long, total: Long) {
        progress.isIndeterminate = false
        progress.value = (downloaded * 1000 / total).toInt()
        lblInfo.text = text("UPD_PROGRESS")
            .format(FormatHelper.formatSize(downloaded.toDouble()), FormatHelper.formatSize(total.toDouble()))
    }

    private fun showFailed(e: Throwable, retry: () -> Unit) {
        Logger.error("UPDATE", "Update failed", e)
        show(text("UPD_FAILED").format(e.message ?: e.javaClass.simpleName), close = text("UPD_CLOSE"), button = text("UPD_RETRY"), onClick = retry)
    }

    /** Runs [work] off the EDT and [done] on it, unless the dialog was closed meanwhile. */
    private fun <T> background(retry: () -> Unit, work: () -> T, done: (T) -> Unit) {
        Thread({
            val result = runCatching(work)
            SwingUtilities.invokeLater {
                if (isDisplayable && !cancelled) result.fold(done) { showFailed(it, retry) }
            }
        }, "xdm-update").apply { isDaemon = true }.start()
    }

    private fun check() {
        showBusy(text("UPD_CHECKING"))
        background(::check, { ForkUpdater.check(current) to ForkUpdater.installation() }) { (release, installation) ->
            if (release == null) showNone()
            else showFound(release, installation, AppContext.downloader.hasPendingDownloads())
        }
    }

    private fun update(release: ForkRelease, installation: Installation) {
        showBusy(text("UPD_DOWNLOADING").format(release.version))
        var shown = 0L
        background({ update(release, installation) }, {
            ForkUpdater.download(release, isCancelled = { cancelled }) { bytes ->
                val now = System.currentTimeMillis()
                if (now - shown >= PROGRESS_MS) {
                    shown = now
                    SwingUtilities.invokeLater { if (!cancelled) showDownloading(bytes, release.size) }
                }
            }
        }) { msi ->
            if (msi == null) return@background
            try {
                ForkUpdater.install(msi, installation)
            } catch (e: java.io.IOException) {
                showFailed(e) { update(release, installation) }
                return@background
            }
            AppExit.exit()
        }
    }

    companion object {
        private const val PROGRESS_MS = 100L

        fun open(owner: Window?) = SingleWindows.show(UpdateDialog::class) {
            UpdateDialog(owner, UpdateChecker.loadConfig()?.currentVersion ?: "0").also { it.check() }
        }
    }
}
