package xdm.app.filehosts

import xdm.app.I8N.text
import xdm.app.ui.components.MessageBox
import xdm.app.utils.ScaledEmptyBorder
import xdm.app.utils.px
import xdm.app.utils.windowIconImages
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Window
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.SwingUtilities

/** "Refresh link" for a host XDM knows: a small notice while it gets the link, gone once the download goes on. */
class RenewLinkDialog private constructor(owner: Window?) : JDialog(owner) {
    init {
        title = text("MENU_REFRESH_LINK")
        iconImages = windowIconImages
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = false
        contentPane.add(JPanel(BorderLayout(0, 12.px)).apply {
            border = ScaledEmptyBorder(16, 20, 12, 20)
            add(JLabel(text("FH_RENEWING")), BorderLayout.NORTH)
            add(JProgressBar().apply { isIndeterminate = true }, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
                add(JButton(text("ND_CANCEL")).apply { addActionListener { this@RenewLinkDialog.dispose() } })
            }, BorderLayout.SOUTH)
        })
        pack()
        setSize(maxOf(width, 360.px), height)
        setLocationRelativeTo(owner)
    }

    companion object {
        /** Renews download [id]'s link and resumes it; [byHand] opens the usual window when the site gives none. EDT. */
        fun open(owner: Window?, id: Long, byHand: () -> Unit) {
            val dialog = RenewLinkDialog(owner)
            FileHostRefresh.find(id) { link ->
                SwingUtilities.invokeLater {
                    // Closed meanwhile: cancelled.
                    if (!dialog.isDisplayable) return@invokeLater
                    dialog.dispose()
                    if (link != null) FileHostRefresh.goOn(id, link)
                    else {
                        MessageBox.show(owner, text("MENU_REFRESH_LINK"), text("FH_RENEW_FAILED"))
                        byHand()
                    }
                }
            }
            dialog.isVisible = true
        }
    }
}
