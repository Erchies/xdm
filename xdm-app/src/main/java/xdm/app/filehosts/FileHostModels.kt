package xdm.app.filehosts

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xdm.app.I8N.text
import xdm.core.network.http.HeaderMap
import java.io.File
import java.nio.file.InvalidPathException
import java.text.Normalizer
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/*
 * GoFile, Bunkr and Erome support of this fork. Everything of it lives in this package, so merging a
 * new XDM release touches only the few places that call it.
 */

enum class FileHostLogLevel { INFO, WARNING, ERROR }

/** A file found on a file host page, ready to be handed to the download engine. */
data class ResolvedFile(
    val host: String,
    /** The link the user pasted (album, folder or file page). */
    val sourceUrl: String,
    /**
     * The page that lists this one file again (the file page on Bunkr), else the album or folder. Links
     * are signed and expire, so this is what is asked for a fresh one.
     */
    val pageUrl: String,
    val name: String,
    /** Relative to the download folder; built only from sanitized names. */
    val relativeFolder: String,
    val url: String,
    val size: Long? = null,
    val headers: HeaderMap,
    val cookie: String? = null,
    /** Upload date (epoch ms), given to the finished file as its modified date. */
    val lastModified: Long? = null,
)

data class FileHostLink(val url: String, val password: String? = null)

data class FileHostOptions(
    val gofileAccountToken: String = "",
    /** Blank uses [GofileResolver.DEFAULT_SALT]. */
    val gofileSalt: String = "",
    /** When not empty, only names containing one of these words are kept. */
    val include: List<String> = emptyList(),
    /** Names containing any of these words are skipped. */
    val ignore: List<String> = emptyList(),
    /** Bunkr: name files after the page title only, without the server's code. */
    val bunkrCleanName: Boolean = false,
    /** Put the files of each folder or album in a subfolder of its own. */
    val createSubfolders: Boolean = true,
    val retries: Int = 5,
    val maxParallelRequests: Int = 4,
    /** The first retry waits this long, doubling each time up to [FileHostRequest.MAX_DELAY_MS]. */
    val retryBaseDelayMs: Long = 1000,
) {
    /** The name filters. GoFile is left out: its links name whole folders, picked from in the dialog. */
    fun shouldSkip(name: String): Boolean {
        fun List<String>.matches() = any { it.isNotEmpty() && name.contains(it, ignoreCase = true) }
        if (ignore.matches()) return true
        return include.any { it.isNotEmpty() } && !include.matches()
    }
}

open class FileHostException(message: String, cause: Throwable? = null) : Exception(message, cause)

class FileHostPasswordException(message: String) : FileHostException(message)

/** No HTTP response at all; always worth a retry. */
class FileHostNetworkException(message: String, cause: Throwable? = null) : FileHostException(message, cause)

/** Carries the log and cooperative cancellation through a listing. */
class FileHostContext(private val log: ((FileHostLogLevel, String) -> Unit)? = null) {
    private val cancelled = CountDownLatch(1)

    val isCancelled: Boolean get() = cancelled.count == 0L

    fun cancel() = cancelled.countDown()

    fun throwIfCancelled() {
        if (isCancelled) throw CancellationException()
    }

    /** Waits [ms]; throws if cancelled meanwhile. */
    fun delay(ms: Long) {
        if (cancelled.await(ms, TimeUnit.MILLISECONDS)) throw CancellationException()
    }

    fun info(message: String) = emit(FileHostLogLevel.INFO, message)
    fun warn(message: String) = emit(FileHostLogLevel.WARNING, message)
    fun error(message: String) = emit(FileHostLogLevel.ERROR, message)

    private fun emit(level: FileHostLogLevel, message: String) {
        log?.invoke(level, message)
    }
}

interface FileHostResolver {
    val name: String

    fun canHandle(url: String): Boolean

    /**
     * Lists every downloadable file behind [link]. Throws [FileHostException] when the host refuses or
     * answers something unusable, [CancellationException] when [context] was cancelled.
     */
    fun resolve(link: FileHostLink, context: FileHostContext): List<ResolvedFile>
}

class FileHostHttpResponse(val status: Int, val body: String, val finalUrl: String? = null) {
    val isSuccess: Boolean get() = status in 200..299
}

/** What the resolvers need of HTTP. Error responses keep their body: the host APIs explain failures there. */
fun interface FileHostHttp {
    /** Throws [FileHostNetworkException] when no response came. */
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): FileHostHttpResponse
}

object FileHostRequest {
    const val MAX_DELAY_MS = 15_000L

    /** Sends a request, retrying connection failures, 429 and 5xx. Any other status is returned as it is. */
    fun send(
        http: FileHostHttp,
        context: FileHostContext,
        options: FileHostOptions,
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
    ): FileHostHttpResponse {
        val retries = maxOf(1, options.retries)
        // The query can carry a password hash; it stays out of the log.
        val shown = url.substringBefore('?')
        var lastError = ""
        for (attempt in 1..retries) {
            context.throwIfCancelled()
            try {
                val response = http.send(method, url, headers, body)
                if (!isTransient(response.status) || attempt == retries) return response
                lastError = "HTTP ${response.status}"
            } catch (e: FileHostNetworkException) {
                lastError = e.message.orEmpty()
                if (attempt == retries) break
            }
            context.warn(text("FH_RETRY").format(attempt, retries, shown, lastError))
            context.delay(minOf(options.retryBaseDelayMs shl (attempt - 1), MAX_DELAY_MS))
        }
        throw FileHostException(text("FH_GAVE_UP").format(shown, retries, lastError))
    }

    fun isTransient(status: Int): Boolean = status == 429 || status >= 500
}

object FileHostNames {
    const val MAX_LENGTH = 150

    private val illegal = Regex("""[<>:"/\\|?*\x00-\x1f]""")
    private val reserved: Set<String> =
        setOf("CON", "PRN", "AUX", "NUL") + (1..9).map { "COM$it" } + (1..9).map { "LPT$it" }

    /**
     * Turns a name from a host into a safe file or folder name: drops any path in it (so it cannot
     * leave the download folder), replaces what Windows rejects, avoids device names, caps the length.
     */
    fun sanitize(raw: String?, fallback: String = "unnamed"): String {
        var name = Normalizer.normalize(raw.orEmpty(), Normalizer.Form.NFC)
        name = name.replace('\\', '/').substringAfterLast('/')
        name = illegal.replace(name, "_").trim()
        if (name.isEmpty() || name == "." || name == "..") return fallback
        // Windows does not accept names ending with a dot or a space.
        name = name.trimEnd(' ', '.')
        if (name.isEmpty()) return fallback
        if (name.substringBefore('.').uppercase() in reserved) name = "_$name"
        if (name.length > MAX_LENGTH) {
            val (root, ext) = splitExtension(name)
            val extension = if (ext.length >= MAX_LENGTH) "" else ext
            name = root.take(MAX_LENGTH - extension.length).trimEnd(' ', '.') + extension
        }
        return name
    }

    /** `name.ext` as `name` and `.ext`. */
    fun splitExtension(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return name to ""
        return name.substring(0, dot) to name.substring(dot)
    }

    fun joinRelative(parent: String, child: String): String = when {
        parent.isEmpty() -> child
        child.isEmpty() -> parent
        else -> parent + File.separator + child
    }

    /** The absolute folder for [relative] under [root]; refuses anything that would land outside it. */
    fun combineWithin(root: String, relative: String): String {
        try {
            val base = File(root).toPath().toAbsolutePath().normalize()
            if (relative.isEmpty()) return base.toString()
            val target = base.resolve(relative).normalize()
            if (target == base || !target.startsWith(base)) {
                throw FileHostException("Refused a folder outside the download location: $target")
            }
            return target.toString()
        } catch (e: InvalidPathException) {
            throw FileHostException("Invalid folder: ${e.message}", e)
        }
    }
}

/** Hands out names that do not collide in one folder, adding `(1)`, `(2)`... Case is ignored, as Windows does. */
class FileHostNameRegistry {
    private val used = HashSet<String>()

    fun reserve(folder: String, name: String, isFolder: Boolean = false): String {
        val (root, extension) = if (isFolder) name to "" else FileHostNames.splitExtension(name)
        var candidate = name
        var n = 0
        while (!used.add(FileHostNames.joinRelative(folder, candidate).lowercase())) {
            candidate = "$root(${++n})$extension"
        }
        return candidate
    }
}

object FileHostLinks {
    private val blanks = Regex("[ \t]+")

    /**
     * One link per line; anything after the first blank is that link's password, lines without one use
     * [defaultPassword]. Empty lines and lines starting with `#` are ignored, repeated links dropped.
     */
    fun parse(text: String?, defaultPassword: String? = null): List<FileHostLink> {
        val seen = HashSet<String>()
        return text.orEmpty().lines().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
            val parts = line.split(blanks, limit = 2)
            val password = parts.getOrNull(1)?.trim() ?: defaultPassword
            if (seen.add(parts[0].lowercase())) FileHostLink(parts[0], password?.ifEmpty { null }) else null
        }
    }

    /** [url] parsed as http(s), adding `https://` when it was pasted without a scheme; null if it is not one. */
    fun parseUrl(url: String): HttpUrl? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val hasScheme = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
        return (if (hasScheme) trimmed else "https://$trimmed").toHttpUrlOrNull()
    }

    /** The last non-empty path segment, decoded. */
    fun lastSegment(url: HttpUrl): String = url.pathSegments.lastOrNull { it.isNotEmpty() }.orEmpty()
}
