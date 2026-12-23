package xdm.app.filehosts

import xdm.app.AppContext
import xdm.app.I8N.text
import xdm.app.resolvedNoneFolder
import xdm.app.ui.components.CappedComboBox
import xdm.app.ui.components.MessageBox
import xdm.app.utils.RemixIcon
import xdm.app.utils.ScaledEmptyBorder
import xdm.app.utils.SingleWindows
import xdm.app.utils.bringToFront
import xdm.app.utils.chooseFile
import xdm.app.utils.createIcon
import xdm.app.utils.dialogHeight
import xdm.app.utils.px
import xdm.app.utils.rememberHandPickedFolder
import xdm.app.utils.scaledInsets
import xdm.app.utils.scaledSize
import xdm.app.utils.windowIconImages
import xdm.core.util.FormatHelper
import xdm.core.util.Logger
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.util.concurrent.CancellationException
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTable
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.UIManager
import javax.swing.table.AbstractTableModel

/**
 * GoFile / Bunkr / Erome download: lists the files behind the pasted links and hands the ticked ones to
 * the download engine, one download per file, in a subfolder per folder or album.
 *
 * Downloads of their own rather than one batch: each keeps the page it came from, so its link can be
 * renewed when it expires ([FileHostRefresh]), and GoFile's nested folders stay nested.
 */
class FileHostDialog internal constructor(near: Window?, private val settings: FileHostSettings) : JFrame() {
    private class Row(val file: ResolvedFile, var selected: Boolean = true)

    private val txtLinks = JTextArea(5, 40)
    private val txtPassword = JTextField(12)
    private val chkSubfolders = JCheckBox(text("FH_SUBFOLDERS"), settings.createSubfolders)
    private val btnOptions = JButton(text("FH_OPTIONS"))
    private val txtToken = JTextField(settings.gofileToken, 20)
    private val txtSalt = JTextField(settings.gofileSalt.ifBlank { GofileResolver.DEFAULT_SALT }, 20)
    private val txtInclude = JTextField(settings.include, 20)
    private val txtIgnore = JTextField(settings.ignore, 20)
    private val chkCleanName = JCheckBox(text("FH_BK_CLEAN_NAME"), settings.bunkrCleanName)
    private val chkQuiet = JCheckBox(text("FH_QUIET"), settings.quiet)
    private val pnlOptions = JPanel(GridBagLayout()).apply { isVisible = false }

    private val tableModel = FileTableModel()
    private val txtLog = JTextArea(4, 40).apply { isEditable = false }
    private val chkAll = JCheckBox(text("CTX_SELECT_ALL"), true)
    private val lblStatus = JLabel(" ")
    private val folderModel = DefaultComboBoxModel<String>()
    private val cmbSaveIn = CappedComboBox(folderModel)
    private var folderHandPicked = false

    private val btnList = JButton(text("FH_LIST"))
    private val btnLater = JButton(text("ND_DOWNLOAD_LATER"))
    private val btnNow = JButton(text("ND_DOWNLOAD"))

    private var rows: List<Row> = emptyList()

    /** The links and options the shown list was made from; null when there is no list. */
    private var listedFor: Pair<List<FileHostLink>, FileHostSettings>? = null
    private var running: FileHostContext? = null
    private var adding = false

    private inner class FileTableModel : AbstractTableModel() {
        private val columns = arrayOf("", text("ND_FILE"), text("PROP_SIZE"), text("FH_COL_FOLDER"), text("FH_COL_HOST"))

        override fun getRowCount() = rows.size
        override fun getColumnCount() = columns.size
        override fun getColumnName(col: Int) = columns[col]
        override fun getColumnClass(col: Int) = if (col == 0) Boolean::class.javaObjectType else String::class.java
        override fun isCellEditable(row: Int, col: Int) = col == 0

        override fun getValueAt(row: Int, col: Int): Any {
            val file = rows[row].file
            return when (col) {
                0 -> rows[row].selected
                1 -> file.name
                2 -> file.size?.let { FormatHelper.formatSize(it.toDouble()) } ?: "–"
                3 -> file.relativeFolder
                else -> file.host
            }
        }

        override fun setValueAt(value: Any?, row: Int, col: Int) {
            rows[row].selected = value as? Boolean ?: return
            fireTableCellUpdated(row, col)
            updateSummary()
        }
    }

    init {
        title = text("FH_TITLE")
        iconImages = windowIconImages
        defaultCloseOperation = DISPOSE_ON_CLOSE
        layout = BorderLayout()
        add(createLinksPanel(), BorderLayout.NORTH)
        add(createListPanel(), BorderLayout.CENTER)
        add(createBottomPanel(), BorderLayout.SOUTH)
        (listOf(AppContext.config.resolvedNoneFolder) + AppContext.config.folderHistory + AppContext.config.defaultDownloadFolder)
            .map { File(it).absolutePath }.distinct().forEach { folderModel.addElement(it) }
        cmbSaveIn.addActionListener { folderHandPicked = true }
        wireActions()
        updateButtons()
        size = Dimension(760.px, dialogHeight(620))
        setLocationRelativeTo(near)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                running?.cancel()
            }
        })
    }

    private fun wireActions() {
        btnList.addActionListener { running?.cancel() ?: list(thenDownload = null) }
        btnNow.addActionListener { download(now = true) }
        btnLater.addActionListener { download(now = false) }
        btnOptions.addActionListener {
            pnlOptions.isVisible = !pnlOptions.isVisible
            revalidate()
        }
        chkAll.addActionListener {
            rows.forEach { it.selected = chkAll.isSelected }
            tableModel.fireTableDataChanged()
            updateSummary()
        }
    }

    // ---- layout ----

    private fun createLinksPanel(): JComponent {
        val hint = JTextArea(text("FH_LINKS_DESC")).apply {
            isEditable = false
            isFocusable = false
            isOpaque = false
            lineWrap = true
            wrapStyleWord = true
            border = null
            font = UIManager.getFont("Label.font")
            foreground = UIManager.getColor("Label.disabledForeground") ?: Color.GRAY
            // Measured at the dialog's width, so the wrapped lines get their height.
            setSize(730.px, Short.MAX_VALUE.toInt())
        }
        val row = JPanel(GridBagLayout())
        row.add(JLabel(text("FH_PASSWORD")), cell(0, 0, right = 6))
        row.add(txtPassword, cell(1, 0, right = 12))
        row.add(chkSubfolders, cell(2, 0, weight = 1.0))
        row.add(btnOptions, cell(3, 0))

        fun option(line: Int, key: String, field: JTextField) {
            pnlOptions.add(JLabel(text(key)), cell(0, line, right = 10, bottom = 4))
            pnlOptions.add(field, cell(1, line, weight = 1.0, bottom = 4))
        }
        option(0, "FH_GF_TOKEN", txtToken)
        option(1, "FH_GF_SALT", txtSalt)
        option(2, "FH_INCLUDE", txtInclude)
        option(3, "FH_IGNORE", txtIgnore)
        pnlOptions.add(chkCleanName, cell(1, 4))
        pnlOptions.add(chkQuiet, cell(1, 5, bottom = 4))
        pnlOptions.toolTipText = text("FH_OPTIONS_HINT")

        return JPanel(GridBagLayout()).apply {
            border = ScaledEmptyBorder(10, 10, 6, 10)
            add(hint, cell(0, 0, weight = 1.0, bottom = 6))
            add(JScrollPane(txtLinks).apply { minimumSize = scaledSize(100, 90) }, cell(0, 1, weight = 1.0, bottom = 6))
            add(row, cell(0, 2, weight = 1.0, bottom = 6))
            add(pnlOptions, cell(0, 3, weight = 1.0))
        }
    }

    private fun createListPanel(): JComponent {
        val table = JTable(tableModel).apply {
            columnModel.getColumn(0).apply { minWidth = 30.px; maxWidth = 30.px; preferredWidth = 30.px }
            listOf(330, 80, 200, 70).forEachIndexed { i, width -> columnModel.getColumn(i + 1).preferredWidth = width.px }
            fillsViewportHeight = true
            rowHeight = 24.px
        }
        val status = JPanel(BorderLayout()).apply {
            add(chkAll, BorderLayout.WEST)
            add(lblStatus, BorderLayout.EAST)
        }
        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(table), JScrollPane(txtLog)).apply {
            resizeWeight = 0.75
            border = null
        }
        return JPanel(BorderLayout(0, 4.px)).apply {
            border = ScaledEmptyBorder(0, 10, 6, 10)
            add(split, BorderLayout.CENTER)
            add(status, BorderLayout.SOUTH)
        }
    }

    private fun createBottomPanel(): JComponent {
        val btnBrowse = JButton(createIcon(RemixIcon.FOLDER_FILL, 16, Color.GRAY)).apply { addActionListener { browse() } }
        val folder = JPanel(GridBagLayout())
        folder.add(JLabel(text("LBL_SAVE_IN")), cell(0, 0, right = 10))
        folder.add(cmbSaveIn, cell(1, 0, weight = 1.0, right = 5))
        folder.add(btnBrowse, cell(2, 0))
        val buttons = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            add(btnList)
            add(Box.createHorizontalGlue())
            add(JButton(text("ND_CANCEL")).apply { addActionListener { this@FileHostDialog.dispose() } })
            add(Box.createRigidArea(scaledSize(10, 0)))
            add(btnLater)
            add(Box.createRigidArea(scaledSize(10, 0)))
            add(btnNow)
        }
        rootPane.defaultButton = btnNow
        return JPanel(BorderLayout(0, 10.px)).apply {
            border = ScaledEmptyBorder(0, 10, 10, 10)
            add(folder, BorderLayout.NORTH)
            add(buttons, BorderLayout.SOUTH)
        }
    }

    private fun cell(x: Int, y: Int, weight: Double = 0.0, right: Int = 0, bottom: Int = 0) = GridBagConstraints().apply {
        gridx = x
        gridy = y
        weightx = weight
        fill = if (weight > 0) GridBagConstraints.HORIZONTAL else GridBagConstraints.NONE
        anchor = GridBagConstraints.WEST
        insets = scaledInsets(0, 0, bottom, right)
    }

    private fun browse() {
        val current = cmbSaveIn.selectedItem?.toString()?.let(::File)
        val path = chooseFile(this, directoriesOnly = true, currentDir = current)?.absolutePath ?: return
        if (folderModel.getIndexOf(path) < 0) folderModel.insertElementAt(path, 0)
        cmbSaveIn.selectedItem = path
    }

    // ---- listing ----

    private fun currentLinks() = FileHostLinks.parse(txtLinks.text, txtPassword.text.trim())

    private fun currentSettings() = FileHostSettings(
        createSubfolders = chkSubfolders.isSelected,
        gofileToken = txtToken.text.trim(),
        // The default is not saved, so a new one that ships with XDM takes over.
        gofileSalt = txtSalt.text.trim().takeUnless { it == GofileResolver.DEFAULT_SALT }.orEmpty(),
        include = txtInclude.text.trim(),
        ignore = txtIgnore.text.trim(),
        bunkrCleanName = chkCleanName.isSelected,
        quiet = chkQuiet.isSelected,
    )

    /** Lists the pasted links in the background; [thenDownload] (start now or not) takes everything found. */
    private fun list(thenDownload: Boolean?) {
        val links = currentLinks()
        if (links.isEmpty()) {
            MessageBox.show(this, title, text("FH_NO_LINKS"))
            return
        }
        val settings = currentSettings().also { it.save(AppContext.configDir) }
        val context = FileHostContext { level, message -> SwingUtilities.invokeLater { log(level, message) } }
        running = context
        listedFor = null
        txtLog.text = ""
        showRows(emptyList())
        updateButtons()
        Thread({
            val files = try {
                FileHostClient().use { resolveAll(links, FileHosts.resolvers(it, settings.toOptions()), context) }
            } catch (_: CancellationException) {
                emptyList()
            }
            SwingUtilities.invokeLater { onListed(context, links to settings, files, thenDownload) }
        }, "filehost-list").apply { isDaemon = true }.start()
    }

    /** Every file behind [links]; a link that fails is logged and the others go on. */
    private fun resolveAll(links: List<FileHostLink>, resolvers: List<FileHostResolver>, context: FileHostContext) =
        links.flatMapIndexed { i, link ->
            context.throwIfCancelled()
            SwingUtilities.invokeLater { lblStatus.text = text("FH_STATUS_RESOLVING").format(i + 1, links.size, link.url) }
            try {
                val resolver = resolvers.firstOrNull { it.canHandle(link.url) }
                    ?: throw FileHostException(text("FH_INVALID_URL").format(link.url))
                resolver.resolve(link, context).also { context.info(text("FH_LINK_DONE").format(link.url, it.size)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e !is FileHostException) Logger.error("filehosts", "Error listing ${link.url}", e)
                context.error("${link.url}: ${if (e is FileHostException) e.message else e.toString()}")
                emptyList()
            }
        }

    private fun onListed(
        context: FileHostContext, source: Pair<List<FileHostLink>, FileHostSettings>, files: List<ResolvedFile>, thenDownload: Boolean?,
    ) {
        running = null
        if (!isDisplayable) return
        if (context.isCancelled) {
            lblStatus.text = text("FH_STATUS_CANCELLED")
            updateButtons()
            return
        }
        listedFor = source
        showFiles(files)
        if (files.isEmpty()) MessageBox.show(this, title, text("FH_NOTHING_FOUND"))
        else if (thenDownload != null) add(files, thenDownload)
    }

    internal fun showFiles(files: List<ResolvedFile>) {
        chkAll.isSelected = true
        showRows(files.map { Row(it) })
        updateSummary()
    }

    private fun showRows(value: List<Row>) {
        rows = value
        tableModel.fireTableDataChanged()
    }

    private fun log(level: FileHostLogLevel, message: String) {
        val mark = when (level) {
            FileHostLogLevel.INFO -> ""
            FileHostLogLevel.WARNING -> "⚠ "
            FileHostLogLevel.ERROR -> "✖ "
        }
        txtLog.append(mark + message + "\n")
        txtLog.caretPosition = txtLog.document.length
    }

    private fun updateSummary() {
        val selected = rows.filter { it.selected }
        val known = selected.sumOf { it.file.size ?: 0L }
        val size = if (known > 0) FormatHelper.formatSize(known.toDouble()) else "–"
        lblStatus.text = text("FH_STATUS_FOUND").format(rows.size, selected.size, size)
        updateButtons()
    }

    private fun updateButtons() {
        val busy = running != null || adding
        btnList.text = text(if (running != null) "FH_STOP" else "FH_LIST")
        btnList.isEnabled = !adding
        val canDownload = !busy && (rows.isEmpty() || rows.any { it.selected })
        btnNow.isEnabled = canDownload
        btnLater.isEnabled = canDownload
        chkAll.isEnabled = rows.isNotEmpty() && !busy
    }

    // ---- downloading ----

    private fun download(now: Boolean) {
        val listed = listedFor
        when {
            // Never listed, or other links by now: list them and take everything found.
            listed == null || listed.first != currentLinks() -> list(thenDownload = now)
            // Same links, other options: list again, but the choice of files is made on the new list.
            listed.second.copy(quiet = chkQuiet.isSelected) != currentSettings() -> list(thenDownload = null)
            else -> add(rows.filter { it.selected }.map { it.file }, now)
        }
    }

    private fun add(files: List<ResolvedFile>, now: Boolean) {
        val location = cmbSaveIn.selectedItem?.toString() ?: AppContext.config.resolvedNoneFolder
        if (folderHandPicked) rememberHandPickedFolder(location, underNone = true)
        currentSettings().save(AppContext.configDir)
        adding = true
        updateButtons()
        // Hundreds of files each write their own record: not on the EDT.
        Thread({
            var added = 0
            var skipped = 0
            for (file in files) {
                try {
                    val folder = FileHostNames.combineWithin(location, file.relativeFolder)
                    if (FileHosts.isAlreadyThere(file.name, folder)) {
                        skipped++
                        SwingUtilities.invokeLater { log(FileHostLogLevel.WARNING, text("FH_SKIPPED").format(File(folder, file.name))) }
                        continue
                    }
                    AppContext.downloader.startHttpDownload(FileHosts.task(file, folder), now)
                    added++
                } catch (e: Exception) {
                    Logger.error("filehosts", "Could not add ${file.name}", e)
                    SwingUtilities.invokeLater { log(FileHostLogLevel.ERROR, "${file.name}: ${e.message}") }
                }
            }
            SwingUtilities.invokeLater {
                adding = false
                // Stays open, with its log, when nothing could be added.
                if (added > 0) dispose()
                else {
                    updateButtons()
                    if (skipped > 0) lblStatus.text = text("FH_ALL_SKIPPED").format(skipped)
                }
            }
        }, "filehost-add").apply { isDaemon = true }.start()
    }

    internal fun addLinks(links: String) {
        txtLinks.text = listOf(txtLinks.text.trim(), links.trim()).filter { it.isNotEmpty() }.joinToString("\n")
        txtLinks.caretPosition = 0
    }

    companion object {
        private var current: FileHostDialog? = null

        /**
         * Opens the dialog with [links], or with the supported ones on the clipboard; one is open at a time,
         * and further links are added to it.
         */
        fun open(near: Window?, links: String? = null) {
            val shown = current?.takeIf { it.isDisplayable }
            if (shown != null) {
                links?.let(shown::addLinks)
                bringToFront(shown)
                return
            }
            SingleWindows.show(FileHostDialog::class) {
                FileHostDialog(near, FileHostSettings.load(AppContext.configDir)).also {
                    current = it
                    it.addLinks(links ?: supportedLinks(clipboardText()))
                }
            }
        }

        /** The lines of [text] that start with a link of a supported host, password included. */
        fun supportedLinks(text: String?): String = text.orEmpty().lines().map { it.trim() }
            .filter { FileHosts.isSupported(it.substringBefore(' ').substringBefore('\t')) }.joinToString("\n")

        private fun clipboardText(): String? = runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
        }.getOrNull()
    }
}
