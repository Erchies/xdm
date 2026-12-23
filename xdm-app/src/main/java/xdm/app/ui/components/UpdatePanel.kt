package xdm.app.ui.components

import xdm.app.I8N
import xdm.app.update.UpdateDialog
import xdm.app.utils.RemixIcon
import xdm.app.utils.shownWindow

/**
 * A slim banner shown at the bottom of the main window when a newer release is
 * available. Hidden by default; [showUpdate] makes it visible. Its button opens [UpdateDialog],
 * which installs the release. Must be mutated on the EDT.
 */
class UpdatePanel : BannerPanel(RemixIcon.INSTALL_FILL, "BTN_UPDATE_NOW", "BTN_UPDATE_DISMISS") {

    init {
        actionButton.apply {
            text = I8N.text("UPD_BTN")
            addActionListener { UpdateDialog.open(shownWindow(this)) }
        }
        badgeLabel.apply {
            text = "Pre-release"
            toolTipText = "This is a pre-release (beta) build and may be less stable"
        }
    }

    /**
     * Shows the banner with a message referencing [version]; a [preRelease] version also gets the
     * "Pre-release" badge.
     */
    fun showUpdate(version: String, preRelease: Boolean) {
        messageLabel.text = I8N.text("UPD_BANNER").format(version)
        badgeLabel.isVisible = preRelease
        setShown(true)
    }
}
