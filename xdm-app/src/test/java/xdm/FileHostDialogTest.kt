package xdm

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import xdm.app.AppMain
import xdm.app.I8N
import xdm.app.filehosts.FileHostDialog
import xdm.app.filehosts.FileHostSettings
import xdm.app.filehosts.ResolvedFile
import xdm.app.filehosts.loadEnglish
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.AbstractButton
import javax.swing.JTable
import javax.swing.SwingUtilities

/** The dialog laid out but never shown. `-Dxdm.dumpFileHosts=<folder>` writes pictures of it. */
class FileHostDialogTest : DownloadManagerTestBase() {
    /** The texts are global: the tests that run next expect English. */
    @AfterEach
    fun restoreEnglish() = loadEnglish()

    private fun all(c: Component): List<Component> =
        listOf(c) + ((c as? Container)?.components?.flatMap(::all) ?: emptyList())

    private fun button(dialog: FileHostDialog, key: String) =
        all(dialog.contentPane).filterIsInstance<AbstractButton>().single { it.text == I8N.text(key) }

    private fun file(name: String, size: Long?, folder: String, host: String) =
        ResolvedFile(host, "https://x.test", "https://x.test", name, folder, "https://x.test/$name", size, emptyMap())

    @Test
    fun laysOutAndFollowsTheSelection() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        I8N.loadTexts("pt-br", { I8N::class.java.getResourceAsStream("/lang/$it.txt") }, null)
        val dump = System.getProperty("xdm.dumpFileHosts")?.let(::File)
        SwingUtilities.invokeAndWait {
            for (theme in listOf("dark", "light")) {
                AppMain.setupTheme(theme)
                val dialog = FileHostDialog(null, FileHostSettings())
                try {
                    val size = dialog.size
                    dialog.pack()
                    dialog.size = size
                    dialog.addLinks("https://gofile.io/d/AbC123 senha\nhttps://bunkr.si/a/Exemplo\nhttps://www.erome.com/a/Exemplo1")
                    dialog.showFiles(
                        listOf(
                            file("video de exemplo.mp4", 734_003_200, "AbC123", "GoFile"),
                            file("notas.pdf", 1_048_576, "AbC123${File.separator}Documentos", "GoFile"),
                            file("foto-XyZ.jpg", null, "Album de exemplo", "Bunkr"),
                            file("clip.mp4", null, "Praia & Sol", "Erome"),
                        )
                    )
                    val table = all(dialog.contentPane).filterIsInstance<JTable>().single()
                    assertEquals(4, table.rowCount)
                    assertTrue(button(dialog, "ND_DOWNLOAD").isEnabled)
                    dump?.let { picture(dialog, File(it, "filehosts-$theme.png")) }

                    button(dialog, "CTX_SELECT_ALL").doClick()
                    assertFalse(button(dialog, "ND_DOWNLOAD").isEnabled, "nothing is selected")
                    table.setValueAt(true, 1, 0)
                    assertTrue(button(dialog, "ND_DOWNLOAD").isEnabled)

                    button(dialog, "FH_OPTIONS").doClick()
                    dump?.let { picture(dialog, File(it, "filehosts-$theme-options.png")) }
                } finally {
                    dialog.dispose()
                }
            }
        }
    }

    private fun picture(dialog: FileHostDialog, target: File) {
        dialog.validate()
        val pane = dialog.contentPane
        val image = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_RGB)
        image.createGraphics().let { pane.printAll(it); it.dispose() }
        target.parentFile.mkdirs()
        ImageIO.write(image, "png", target)
    }
}
