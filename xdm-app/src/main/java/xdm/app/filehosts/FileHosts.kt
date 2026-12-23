package xdm.app.filehosts

import xdm.app.AppContext
import xdm.app.DesktopPlatformHooks
import xdm.core.downloaders.DownloadError
import xdm.core.downloaders.DownloadType
import xdm.core.downloaders.ExtractorSource
import xdm.core.downloaders.HttpDownloadTaskInfo
import xdm.core.network.http.impl.HttpClientImpl
import xdm.core.util.CoreUtils
import xdm.core.util.Logger
import xdm.manager.RecordStatus
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** The file hosts XDM can list, and how their downloads are recorded. */
object FileHosts {
    /** Marks a download's [ExtractorSource] as one of ours; the host's name follows. */
    private const val EXTRACTOR_PREFIX = "filehost:"

    fun isSupported(url: String?): Boolean = !url.isNullOrBlank() &&
        (GofileResolver.isGofileLink(url) || BunkrResolver.isBunkrLink(url) || EromeResolver.isEromeLink(url))

    /** One resolver per host. A new set per listing: GoFile's keeps the guest account it made for all its links. */
    fun resolvers(http: FileHostHttp, options: FileHostOptions): List<FileHostResolver> =
        listOf(GofileResolver(http, options), BunkrResolver(http, options), EromeResolver(http, options))

    /** `word1, word2; word3` as its words. */
    fun parseFilter(text: String?): List<String> =
        text.orEmpty().split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Where [file] came from, saved with its download: the page that gives a fresh link when this one
     * expires, and in `formatIds` the file's name in the listing, the pasted link and the upload date.
     */
    fun sourceOf(file: ResolvedFile) = ExtractorSource(
        extractor = EXTRACTOR_PREFIX + file.host,
        pageUrl = file.pageUrl.ifEmpty { file.sourceUrl },
        formatIds = listOf(file.name, file.sourceUrl, (file.lastModified ?: 0L).toString()),
    )

    fun hostOf(source: ExtractorSource?): String? =
        source?.extractor?.takeIf { it.startsWith(EXTRACTOR_PREFIX) }?.removePrefix(EXTRACTOR_PREFIX)

    fun task(file: ResolvedFile, folder: String) = HttpDownloadTaskInfo(
        id = CoreUtils.uniqueId(),
        url = file.url,
        fileName = file.name,
        respectFileName = true,
        cookie = file.cookie,
        headers = file.headers,
        origin = file.pageUrl,
        categoryId = null,
        targetFolder = folder,
        maxPiece = AppContext.config.maxSegments,
        authInfo = null,
        knownFileSize = file.size,
        extractor = sourceOf(file),
    )

    /**
     * Whether [name] is already in [folder] or on its way there. Links are signed anew each time, so XDM's own
     * duplicate check by address never matches them.
     */
    fun isAlreadyThere(name: String, folder: String): Boolean =
        File(folder, name).exists() || AppContext.db
            .filter { it.status != RecordStatus.FINISHED && it.downloadType == DownloadType.Http && it.fileName.equals(name, ignoreCase = true) }
            .any { rec ->
                val target = AppContext.taskInfoDB.getHttpTask(rec.id)?.targetFolder
                target != null && File(target).absolutePath.equals(File(folder).absolutePath, ignoreCase = true)
            }

    /** Gives the finished file at [path] the upload date its host reported, if any. */
    fun applyFileDate(id: Long, path: String) {
        val source = AppContext.taskInfoDB.getHttpTask(id)?.extractor?.takeIf { hostOf(it) != null } ?: return
        val date = source.formatIds.getOrNull(2)?.toLongOrNull()?.takeIf { it > 0 } ?: return
        if (!File(path).setLastModified(date)) Logger.info("filehosts", "Could not set the date of download $id")
    }

    // ---- hosts that take one download at a time ----

    private val oneAtATime = setOf(BunkrResolver.NAME)

    /** Host of each download asked about, "" for none, so the queue does not read the disk on every pass. */
    private val hosts = ConcurrentHashMap<Long, String>()

    private fun hostOfDownload(id: Long): String =
        hosts.getOrPut(id) { hostOf(AppContext.taskInfoDB.getHttpTask(id)?.extractor).orEmpty() }

    /** Whether download [id] opens no progress or complete window: an album would open one per file. */
    fun isQuiet(id: Long): Boolean = hostOfDownload(id).isNotEmpty() && FileHostSettings.load(AppContext.configDir).quiet

    /** Whether queued download [id] may start while [active] run: false while its host is busy with another. */
    fun mayStart(id: Long, active: Set<Long>): Boolean = mayStart(id, active, ::hostOfDownload)

    internal fun mayStart(id: Long, active: Set<Long>, host: (Long) -> String): Boolean {
        val own = host(id)
        return own !in oneAtATime || active.none { it != id && host(it) == own }
    }

    fun forget(id: Long) {
        hosts.remove(id)
        FileHostRefresh.forget(id)
    }
}

/**
 * The dialog's options, kept in a file of their own: field numbers in XDM's own config belong to
 * upstream, and one taken here would clash with the next one it adds.
 */
data class FileHostSettings(
    val createSubfolders: Boolean = true,
    val gofileToken: String = "",
    val gofileSalt: String = "",
    val include: String = "",
    val ignore: String = "",
    val bunkrCleanName: Boolean = false,
    /** Host downloads open no windows of their own; they are in the list like any other. */
    val quiet: Boolean = false,
) {
    /** [filters] off lists everything: a file already chosen must not be hidden by a filter changed since. */
    fun toOptions(filters: Boolean = true) = FileHostOptions(
        gofileAccountToken = gofileToken,
        gofileSalt = gofileSalt,
        include = if (filters) FileHosts.parseFilter(include) else emptyList(),
        ignore = if (filters) FileHosts.parseFilter(ignore) else emptyList(),
        bunkrCleanName = bunkrCleanName,
        createSubfolders = createSubfolders,
    )

    fun save(configDir: String) {
        val values = Properties().apply {
            setProperty("createSubfolders", createSubfolders.toString())
            setProperty("gofileToken", gofileToken)
            setProperty("gofileSalt", gofileSalt)
            setProperty("include", include)
            setProperty("ignore", ignore)
            setProperty("bunkrCleanName", bunkrCleanName.toString())
            setProperty("quiet", quiet.toString())
        }
        try {
            val target = File(configDir, FILE)
            val temp = File(configDir, "$FILE.tmp")
            temp.writer().use { values.store(it, null) }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.io.IOException) {
            Logger.error("filehosts", "Could not save the file host options", e)
        }
    }

    companion object {
        const val FILE = "filehosts.properties"

        fun load(configDir: String): FileHostSettings {
            val values = Properties()
            try {
                File(configDir, FILE).takeIf { it.isFile }?.reader()?.use { values.load(it) }
            } catch (e: Exception) {
                Logger.error("filehosts", "Could not read the file host options", e)
            }
            fun string(key: String) = values.getProperty(key).orEmpty()
            return FileHostSettings(
                createSubfolders = string("createSubfolders") != "false",
                gofileToken = string("gofileToken"),
                gofileSalt = string("gofileSalt"),
                include = string("include"),
                ignore = string("ignore"),
                bunkrCleanName = string("bunkrCleanName") == "true",
                quiet = string("quiet") == "true",
            )
        }
    }
}

/** The resolvers' HTTP over XDM's own client, so proxy, certificates and timeouts are the user's. */
class FileHostClient : FileHostHttp, AutoCloseable {
    private val client = AppContext.config.let {
        HttpClientImpl(
            8, it.toProxy(), DesktopPlatformHooks.insecureTrust(), it.readTimeoutSeconds,
            it.proxyUser, it.proxyPass, auth = AppContext.httpAuth,
        )
    }

    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): FileHostHttpResponse {
        val lists = headers.mapValues { listOf(it.value) }
        try {
            val result = if (method == "POST") client.postResponse(url, lists, body ?: ByteArray(0))
            else client.getResponse(url, lists, null, null)
            return result.getOrThrow().use {
                FileHostHttpResponse(it.statusCode, it.inputStream.readBytes().toString(charsetOf(it.getHeader("Content-Type"))), it.finalUrl)
            }
        } catch (e: java.io.IOException) {
            throw FileHostNetworkException(e.message ?: e.javaClass.simpleName, e)
        } catch (e: IllegalArgumentException) {
            throw FileHostException("$url: ${e.message}", e)
        }
    }

    override fun close() = client.close()

    companion object {
        private val charsetPattern = Regex("""charset\s*=\s*"?([^;"\s]+)""", RegexOption.IGNORE_CASE)

        /** UTF-8 unless the response declares something else. */
        internal fun charsetOf(contentType: String?): Charset =
            contentType?.let { charsetPattern.find(it) }?.let { runCatching { Charset.forName(it.groupValues[1]) }.getOrNull() }
                ?: Charsets.UTF_8
    }
}

/**
 * Gives a failed file host download a fresh link. The links are signed and expire, so resuming with the
 * saved one fails again: the page the file came from is asked for a new one, and the download carries on
 * from what it already has. The counterpart of [xdm.app.ytdlp.YtDlpRefresh].
 */
object FileHostRefresh {
    /** The waits before each automatic attempt; after the last one the error is shown. */
    internal var delaysMs = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000)

    /** Asks a download's page for its file; tests put their own here. */
    internal var locate: (ExtractorSource) -> ResolvedFile? = ::locateOnline

    /** A download left alone this long starts counting again, so retrying it by hand days later still works. */
    private const val RESET_AFTER_MS = 60 * 60 * 1000L

    private val worthRetrying = setOf(
        DownloadError.LinkExpired, DownloadError.InvalidResponse, DownloadError.SessionExpired,
        DownloadError.NetworkError, DownloadError.ServerBusy,
    )

    internal class Attempts(private val now: () -> Long = System::currentTimeMillis) {
        private class Mark(val count: Int, val at: Long)

        private val marks = ConcurrentHashMap<Long, Mark>()

        /** Records an attempt for [id] and returns how long to wait before it, or null when none are left. */
        fun claim(id: Long): Long? {
            val time = now()
            var delay: Long? = null
            marks.compute(id) { _, last ->
                val used = if (last == null || time - last.at > RESET_AFTER_MS) 0 else last.count
                delay = delaysMs.getOrNull(used)
                if (delay == null) last else Mark(used + 1, time)
            }
            return delay
        }

        fun forget(id: Long) {
            marks.remove(id)
        }
    }

    private val attempts = Attempts()

    fun forget(id: Long) = attempts.forget(id)

    /**
     * Called when download [id] failed with [error]. True when a refresh was started: the caller then
     * shows nothing, and [onGiveUp] gets the error if the refresh finds no link.
     */
    fun tryHandle(id: Long, error: DownloadError, onGiveUp: (DownloadError) -> Unit): Boolean {
        if (error !in worthRetrying) return false
        val source = AppContext.taskInfoDB.getHttpTask(id)?.extractor?.takeIf { FileHosts.hostOf(it) != null } ?: return false
        val delay = attempts.claim(id) ?: return false
        Logger.info("filehosts", "Download $id failed ($error); asking its page for a fresh link in ${delay / 1000} s")
        Thread({
            try {
                Thread.sleep(delay)
                if (!stillFailed(id)) return@Thread
                val file = locate(source)
                // Resumed, deleted or refreshed by hand meanwhile: that is the user's choice, left alone.
                if (!stillFailed(id)) return@Thread
                if (file == null) {
                    onGiveUp(error)
                    return@Thread
                }
                Logger.info("filehosts", "Download $id: fresh link, resuming")
                AppContext.downloader.updateDownloadLink(id, file.url, file.headers, file.cookie)
                AppContext.downloader.resumeDownload(id)
            } catch (e: Exception) {
                Logger.error("filehosts", "Could not refresh the link of download $id", e)
                onGiveUp(error)
            }
        }, "filehost-refresh").apply { isDaemon = true }.start()
        return true
    }

    private fun stillFailed(id: Long) = AppContext.db.getById(id)?.status == RecordStatus.ERROR

    private fun locateOnline(source: ExtractorSource): ResolvedFile? {
        val options = FileHostSettings.load(AppContext.configDir).toOptions(filters = false)
        return FileHostClient().use { findAgain(source, FileHosts.resolvers(it, options)) }
    }

    /** Lists the file's page again, then the pasted link when that page is gone. */
    internal fun findAgain(source: ExtractorSource, resolvers: List<FileHostResolver>): ResolvedFile? {
        val name = source.formatIds.firstOrNull().orEmpty()
        val pages = listOfNotNull(source.pageUrl, source.formatIds.getOrNull(1)).filter { it.isNotBlank() }.distinct()
        return pages.firstNotNullOfOrNull { page ->
            val resolver = resolvers.firstOrNull { it.canHandle(page) } ?: return@firstNotNullOfOrNull null
            try {
                pickMatch(resolver.resolve(FileHostLink(page), FileHostContext()), name)
            } catch (e: FileHostException) {
                Logger.info("filehosts", "Could not list $page again: ${e.message}")
                null
            }
        }
    }

    /** The file named [name], or the only one when a single file's page was listed. */
    internal fun pickMatch(files: List<ResolvedFile>, name: String): ResolvedFile? =
        files.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: files.singleOrNull()
}
