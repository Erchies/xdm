package xdm.app

import xdm.core.util.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * The downloads that came from something clicked in the browser: a link, a video of the extension's list, a
 * magnet link. Only these open the progress and complete windows. Links pasted into XDM, batches (the
 * browser's "Download all" too), restarts and what was in the list before stay in the list, where "Show
 * progress" opens the window.
 *
 * What the browser sends is an offer first: the user may still cancel the dialog it opens. The download made
 * from it gets an id of its own, noted here as it is added ([startedFrom], [added]). Kept in a file, as a
 * queued download may start only after XDM was restarted.
 */
object BrowserDownloads {
    const val FILE = "browser-downloads.txt"

    /** Captured download and video ids, magnet links and fetched .torrent files, for this run. */
    private val offers = ConcurrentHashMap.newKeySet<Any>()
    private val starting = ThreadLocal.withInitial { false }

    private var loadedFrom: String? = null
    private val ids = LinkedHashSet<Long>()

    /** The browser sent [key]. */
    fun offer(key: Any) {
        offers += key
    }

    fun isOffered(key: Any?): Boolean = key != null && key in offers

    /** Runs [start], which adds a download made from [key]: the browser's if [key] was. */
    fun <T> startedFrom(key: Any?, start: () -> T): T {
        if (!isOffered(key)) return start()
        starting.set(true)
        try {
            return start()
        } finally {
            starting.remove()
        }
    }

    /** A download was added on this thread; called before it starts, which is what opens its window. */
    fun added(id: Long) {
        if (starting.get()) add(id)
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

    @Synchronized
    private fun add(id: Long) {
        load()
        if (ids.add(id)) save()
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
