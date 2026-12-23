package xdm.app.update

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import xdm.DownloadManagerTestBase
import xdm.app.AppMain
import xdm.app.I8N
import xdm.app.filehosts.loadEnglish
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.SwingUtilities

/** The dialog laid out but never shown. `-Dxdm.dumpUpdate=<folder>` writes pictures of it. */
class UpdateDialogTest : DownloadManagerTestBase() {
    private val release = ForkRelease(
        "9.0.1303", "- Atualização em um clique\n- Downloads em lote sem janelas", "xdm-9.0.1303-x64.msi", "https://github.com/x", 67_512_900, "",
    )

    /** The texts are global: the tests that run next expect English. */
    @AfterEach
    fun restoreEnglish() = loadEnglish()

    private fun buttons(c: Component): List<JButton> =
        (if (c is JButton) listOf(c) else emptyList()) + ((c as? Container)?.components?.flatMap(::buttons) ?: emptyList())

    @Test
    fun offersToInstallOnlyWhereItCan() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        I8N.loadTexts("pt-br", { I8N::class.java.getResourceAsStream("/lang/$it.txt") }, null)
        SwingUtilities.invokeAndWait {
            AppMain.setupTheme("dark")
            val dialog = UpdateDialog(null, "9.0.1302")
            try {
                val size = dialog.size
                dialog.pack()
                dialog.size = size
                fun shown() = buttons(dialog.contentPane).filter { it.isVisible && it.text.isNotEmpty() }.map { it.text }

                dialog.showFound(release, Installation(File("xdm-app.exe"), perUser = false), pending = true)
                assertEquals(listOf("Agora não", "Atualizar"), shown())
                picture(dialog, "encontrada")
                dialog.showDownloading(30_000_000, release.size)
                dialog.showFound(release, installation = null, pending = false)
                assertEquals(listOf("Agora não", "Abrir a página"), shown())
                picture(dialog, "portatil")
                dialog.showNone()
                assertEquals(listOf("Fechar"), shown())
                picture(dialog, "nenhuma")
            } finally {
                dialog.dispose()
            }
        }
    }

    private fun picture(dialog: UpdateDialog, name: String) {
        val folder = System.getProperty("xdm.dumpUpdate")?.let(::File) ?: return
        dialog.validate()
        val pane = dialog.contentPane
        val image = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().let { pane.printAll(it); it.dispose() }
        folder.mkdirs()
        ImageIO.write(image, "png", File(folder, "update-$name.png"))
    }
}
