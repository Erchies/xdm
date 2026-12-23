package xdm.app.filehosts

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xdm.app.AppContext
import xdm.app.DesktopPlatformHooks
import xdm.core.downloaders.DownloadError
import xdm.core.downloaders.DownloadType
import xdm.core.downloaders.ExtractorSource
import xdm.core.downloaders.HttpDownloadTaskInfo
import xdm.core.network.http.HeaderMap
import xdm.core.network.http.impl.HttpClientImpl
import xdm.core.util.CoreUtils
import xdm.core.util.Logger
import xdm.manager.RecordStatus
import java.io.File
import java.net.InetAddress
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The file hosts XDM can list, and how their downloads are recorded. */
object FileHosts {
    /** Marks a download's [ExtractorSource] as one of ours; the host's name follows. */
    private const val EXTRACTOR_PREFIX = "filehost:"

    /** Fourth in `formatIds` of a download the browser sent. */
    private const val FROM_BROWSER = "browser"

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

    /**
     * The source of a download the browser sent, when one of [pages] (where the user was) is one XDM can list;
     * null otherwise. Bunkr's rule of one download at a time is for XDM's own queue: a file clicked in the
     * browser starts at once, as any other.
     */
    fun capturedFrom(task: HttpDownloadTaskInfo, vararg pages: String?): ExtractorSource? {
        val page = pages.filterNotNull().firstOrNull { isSupported(it) } ?: return null
        val host = when {
            GofileResolver.isGofileLink(page) -> GofileResolver.NAME
            BunkrResolver.isBunkrLink(page) -> BunkrResolver.NAME
            else -> EromeResolver.NAME
        }
        return ExtractorSource(EXTRACTOR_PREFIX + host, page, listOf(task.fileName, page, "0", FROM_BROWSER))
    }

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
        hosts.getOrPut(id) {
            hostOf(AppContext.taskInfoDB.getHttpTask(id)?.extractor?.takeIf { it.formatIds.getOrNull(3) != FROM_BROWSER }).orEmpty()
        }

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

/** Where a download goes on: a fresh link and what must be sent with it. */
class RenewedLink(val url: String, val headers: HeaderMap?, val cookie: String?)

/**
 * Gives a failed file host download a fresh link. The links are signed and expire, so resuming with the
 * saved one fails again: the page the file came from is asked for a new one, and the download carries on
 * from what it already has. The counterpart of [xdm.app.ytdlp.YtDlpRefresh].
 *
 * Works for downloads that came from the browser too ([canRenew]).
 */
object FileHostRefresh {
    /** The waits before each automatic attempt; after the last one the error is shown. */
    internal var delaysMs = longArrayOf(5_000, 15_000, 45_000, 120_000, 300_000)

    /** Asks for a download's link again; tests put their own here. */
    internal var locate: (HttpDownloadTaskInfo) -> RenewedLink? = ::renewOnline

    /** A download left alone this long starts counting again, so retrying it by hand days later still works. */
    private const val RESET_AFTER_MS = 60 * 60 * 1000L

    /** A signature this close to its end counts as ended: the download has to start with it. */
    private const val EXPIRY_MARGIN_SECONDS = 60L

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

    private fun task(id: Long): HttpDownloadTaskInfo? = AppContext.taskInfoDB.getHttpTask(id)

    /** Whether XDM knows how to get download [id] a fresh link by itself. */
    fun canRenew(id: Long): Boolean = task(id)?.let(::canRenew) ?: false

    internal fun canRenew(task: HttpDownloadTaskInfo): Boolean = sourceFor(task) != null || canSignAgain(task)

    /** The page that lists [task]'s file: the one noted when it was added, else the one the browser was on. */
    internal fun sourceFor(task: HttpDownloadTaskInfo): ExtractorSource? = when {
        FileHosts.hostOf(task.extractor) != null -> task.extractor
        task.extractor != null -> null // yt-dlp's, which has a refresh of its own
        else -> FileHosts.capturedFrom(task, task.origin, referer(task))
    }

    private fun canSignAgain(task: HttpDownloadTaskInfo): Boolean = BunkrResolver.expiresAt(task.url) != null &&
        (task.extractor == null || FileHosts.hostOf(task.extractor) == BunkrResolver.NAME) &&
        (BunkrResolver.isBunkrSite(task.origin) || BunkrResolver.isBunkrSite(referer(task)))

    private fun referer(task: HttpDownloadTaskInfo): String? =
        task.headers?.entries?.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value?.firstOrNull()

    /** One thread: after an outage the whole queue may ask at once, and the sites get one request at a time. */
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "filehost-refresh").apply { isDaemon = true } }

    /** Downloads that failed because the PC had no network, in order; [worker] only. */
    private val offline = LinkedHashMap<Long, HttpDownloadTaskInfo>()
    internal var networkPollMs = 10_000L

    /** Whether the PC has a network: some server of the download can be found. Tests put their own here. */
    internal var online: (HttpDownloadTaskInfo) -> Boolean = { task ->
        AppContext.config.useProxy || listOfNotNull(task.extractor?.pageUrl, task.origin, task.url)
            .mapNotNull { it.toHttpUrlOrNull()?.host }.distinct()
            .any { host -> runCatching { InetAddress.getByName(host) }.isSuccess }
    }

    /**
     * Called when download [id] failed with [error]. True when it is taken care of: the caller then shows
     * nothing, and [onGiveUp] gets the error if there is no fresh link or there are no attempts left.
     */
    fun tryHandle(id: Long, error: DownloadError, onGiveUp: (DownloadError) -> Unit): Boolean {
        if (error !in worthRetrying) return false
        val task = task(id)?.takeIf(::canRenew) ?: return false
        worker.execute {
            // Without a network every download of the queue fails, one after another, and none is to blame:
            // they wait for it, and no attempt is spent.
            if (error == DownloadError.NetworkError && !online(task)) return@execute awaitNetwork(id, task)
            val delay = attempts.claim(id) ?: return@execute onGiveUp(error)
            Logger.info("filehosts", "Download $id failed ($error); asking for a fresh link in ${delay / 1000} s")
            worker.schedule({ renewFailed(id, task, error, onGiveUp) }, delay, TimeUnit.MILLISECONDS)
        }
        return true
    }

    private fun renewFailed(id: Long, task: HttpDownloadTaskInfo, error: DownloadError, onGiveUp: (DownloadError) -> Unit) {
        // Resumed, paused, deleted or refreshed by hand meanwhile: that is the user's choice, left alone.
        if (!hasFailed(id)) return
        val link = try {
            locate(task)
        } catch (e: Exception) {
            Logger.error("filehosts", "Could not refresh the link of download $id", e)
            null
        }
        when {
            !hasFailed(id) -> {}
            link != null -> goOn(id, link)
            !online(task) -> awaitNetwork(id, task)
            else -> onGiveUp(error)
        }
    }

    private fun awaitNetwork(id: Long, task: HttpDownloadTaskInfo) {
        Logger.info("filehosts", "Download $id waits for the network")
        offline[id] = task
        if (offline.size == 1) worker.schedule(::resumeWhenOnline, networkPollMs, TimeUnit.MILLISECONDS)
    }

    private fun resumeWhenOnline() {
        if (!online(offline.values.first())) {
            worker.schedule(::resumeWhenOnline, networkPollMs, TimeUnit.MILLISECONDS)
            return
        }
        val ids = offline.keys.filter(::hasFailed)
        offline.clear()
        Logger.info("filehosts", "The network is back: resuming ${ids.size} downloads")
        // As they were in the queue. A link that expired meanwhile is renewed when its turn comes.
        ids.forEach(AppContext.downloader::resumeDownload)
    }

    private fun hasFailed(id: Long) = AppContext.db.getById(id)?.status == RecordStatus.ERROR

    /** Looks for a fresh link for download [id] now, off the caller's thread; [done] gets it, or null. */
    fun find(id: Long, done: (RenewedLink?) -> Unit) {
        Thread({
            val link = runCatching { task(id)?.let(locate) }
                .onFailure { Logger.error("filehosts", "Could not refresh the link of download $id", it) }.getOrNull()
            done(link)
        }, "filehost-refresh").apply { isDaemon = true }.start()
    }

    /** Download [id] goes on with [link], before the ones waiting: the link may not outlast the queue. */
    fun goOn(id: Long, link: RenewedLink) {
        Logger.info("filehosts", "Download $id: fresh link, resuming")
        AppContext.downloader.updateDownloadLink(id, link.url, link.headers, link.cookie)
        AppContext.downloader.downloadNext(listOf(id))
    }

    private fun renewOnline(task: HttpDownloadTaskInfo): RenewedLink? =
        FileHostClient().use { renew(task, it, FileHostSettings.load(AppContext.configDir).toOptions(filters = false)) }

    internal fun renew(
        task: HttpDownloadTaskInfo, http: FileHostHttp, options: FileHostOptions, now: Long = System.currentTimeMillis() / 1000,
    ): RenewedLink? {
        fun signed() = if (!canSignAgain(task)) null
        else BunkrResolver(http, options).signAgain(task.url, FileHostContext())?.let { RenewedLink(it, task.headers, task.cookie) }

        fun listed() = sourceFor(task)?.let { findAgain(it, FileHosts.resolvers(http, options), task.url) }
            ?.let { RenewedLink(it.url, it.headers, it.cookie) }

        // When only the signature ran out, a new one is all it takes. Otherwise the file may have moved to
        // another server, which its page knows.
        val expired = BunkrResolver.expiresAt(task.url)?.let { it <= now + EXPIRY_MARGIN_SECONDS } ?: false
        return if (expired) signed() ?: listed() else listed() ?: signed()
    }

    /** Lists the file's page again, then the pasted link when that page is gone. */
    internal fun findAgain(source: ExtractorSource, resolvers: List<FileHostResolver>, url: String = ""): ResolvedFile? {
        val name = source.formatIds.firstOrNull().orEmpty()
        val pages = listOfNotNull(source.pageUrl, source.formatIds.getOrNull(1)).filter { it.isNotBlank() }.distinct()
        return pages.firstNotNullOfOrNull { page ->
            val resolver = resolvers.firstOrNull { it.canHandle(page) } ?: return@firstNotNullOfOrNull null
            try {
                pickMatch(resolver.resolve(FileHostLink(page), FileHostContext()), name, url)
            } catch (e: FileHostException) {
                Logger.info("filehosts", "Could not list $page again: ${e.message}")
                null
            }
        }
    }

    /**
     * The file at the same path as [url] (only the server and the signature change), else the one named
     * [name], or the only one when a single file's page was listed.
     */
    internal fun pickMatch(files: List<ResolvedFile>, name: String, url: String = ""): ResolvedFile? {
        val path = url.toHttpUrlOrNull()?.encodedPath
        return files.firstOrNull { path != null && it.url.toHttpUrlOrNull()?.encodedPath == path }
            ?: files.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: files.singleOrNull()
    }
}
