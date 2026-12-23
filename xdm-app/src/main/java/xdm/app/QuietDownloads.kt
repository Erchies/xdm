package xdm.app

import xdm.core.util.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Downloads that open no progress or complete window: those added several at a time from links pasted into
 * XDM, which would open one window each. They are in the list like any other, where "Show progress" still
 * opens the window. A single download, and whatever the browser sends, is never one of them.
 *
 * Kept in a file of its own, as a queued download may start only after XDM was restarted.
 */
object QuietDownloads {
    const val FILE = "quiet-downloads.txt"

    private var loadedFrom: String? = null
    private val ids = LinkedHashSet<Long>()

    /** Call before the downloads are started: starting one opens its window. */
    @Synchronized
    fun add(newIds: Collection<Long>) {
        load()
        if (ids.addAll(newIds)) save()
    }

    @Synchronized
    operator fun contains(id: Long): Boolean {
        load()
        return id in ids
    }

    /** The download finished or was deleted. */
    @Synchronized
    fun remove(id: Long) {
        load()
        if (ids.remove(id)) save()
    }

    private fun load() {
        val dir = AppContext.configDir
        if (dir == loadedFrom) return
        ids.clear()
        try {
            File(dir, FILE).takeIf { it.isFile }?.forEachLine { line -> line.trim().toLongOrNull()?.let(ids::add) }
        } catch (e: IOException) {
            Logger.error("XDM", "Could not read $FILE", e)
        }
        loadedFrom = dir
    }

    private fun save() {
        val dir = AppContext.configDir
        try {
            val temp = File(dir, "$FILE.tmp").apply { writeText(ids.joinToString("\n")) }
            Files.move(temp.toPath(), File(dir, FILE).toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            // Only whether a window opens after a restart is lost.
            Logger.error("XDM", "Could not save $FILE", e)
        }
    }
}
