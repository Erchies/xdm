package xdm.app.filehosts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xdm.app.I8N.text
import java.net.URLEncoder
import java.nio.charset.CharacterCodingException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Turns Bunkr album (`/a/`) and file (`/f/`, `/i/`, `/v/`) pages into signed CDN links. Port of the
 * crawler in ZeroHackz/BunkrDownloader-Portable (from Lysagxra/BunkrDownloader).
 */
class BunkrResolver(private val http: FileHostHttp, private val options: FileHostOptions) : FileHostResolver {
    private class Page(val url: HttpUrl, val html: String)

    private var serverStatus: Map<String, String>? = null

    override val name: String get() = NAME

    override fun canHandle(url: String): Boolean = isBunkrLink(url)

    override fun resolve(link: FileHostLink, context: FileHostContext): List<ResolvedFile> {
        val url = FileHostLinks.parseUrl(link.url)
        val type = url?.let(::urlType) ?: throw FileHostException(text("FH_INVALID_URL").format(link.url))
        val pageUrl = withoutPageNumber(url)
        if (type in ALBUM_TYPES) return resolveAlbum(pageUrl, link.url, context)
        val page = fetchPage(pageUrl, context)
        return listOfNotNull(resolveItem(page, "", link.url, null, context))
    }

    private fun resolveAlbum(albumUrl: HttpUrl, sourceUrl: String, context: FileHostContext): List<ResolvedFile> {
        val first = fetchPage(albumUrl, context)
        val albumId = FileHostLinks.lastSegment(albumUrl)
        val albumName = BunkrHtml.albumName(first.html) ?: albumId
        val items = LinkedHashSet(BunkrHtml.itemPages(first.html, first.url))
        val dates = HashMap(BunkrHtml.itemDates(first.html, first.url))
        val base = withoutPageNumber(first.url)
        for (n in 2..BunkrHtml.pageCount(first.html)) {
            val page = fetchPage(base.newBuilder().addQueryParameter("page", n.toString()).build(), context)
            items += BunkrHtml.itemPages(page.html, first.url)
            dates += BunkrHtml.itemDates(page.html, first.url)
        }
        context.info(text("FH_ALBUM").format(albumName, items.size))
        if (items.isEmpty()) throw FileHostException(text("FH_ALBUM_EMPTY").format(sourceUrl))

        val folder = if (options.createSubfolders) {
            FileHostNames.sanitize(albumName, FileHostNames.sanitize(albumId, "bunkr"))
        } else ""
        val pages = items.toList()
        val results = arrayOfNulls<ResolvedFile>(pages.size)
        val next = AtomicInteger()
        (1..options.maxParallelRequests.coerceIn(1, pages.size)).map {
            thread(isDaemon = true, name = "bunkr-resolver") {
                while (!context.isCancelled) {
                    val i = next.getAndIncrement()
                    if (i >= pages.size) break
                    results[i] = resolveItemPage(pages[i], folder, sourceUrl, dates[pages[i]], context)
                }
            }
        }.forEach { it.join() }
        context.throwIfCancelled()

        // Made unique afterwards, so the result does not depend on thread timing.
        val names = FileHostNameRegistry()
        return results.filterNotNull().map { it.copy(name = names.reserve(it.relativeFolder, it.name)) }
    }

    /** One file of an album; a broken one is reported and left out instead of failing the album. */
    private fun resolveItemPage(
        url: String, folder: String, sourceUrl: String, albumDate: Long?, context: FileHostContext,
    ): ResolvedFile? = try {
        val page = fetchPage(url.toHttpUrlOrNull() ?: throw FileHostException(text("FH_INVALID_URL").format(url)), context)
        resolveItem(page, folder, sourceUrl, albumDate, context)
    } catch (_: CancellationException) {
        null
    } catch (e: FileHostException) {
        context.error(e.message.orEmpty())
        null
    } catch (e: Exception) {
        context.error("$url: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    /** [albumDate] is the upload date from the album's list, more reliable than the file page's. */
    private fun resolveItem(
        page: Page, folder: String, sourceUrl: String, albumDate: Long?, context: FileHostContext,
    ): ResolvedFile? {
        val download = downloadLink(page, context)
        val pageName = BunkrHtml.itemFileName(page.html)
        if (download == null) {
            val shown = pageName ?: BunkrHtml.mediaSlug(page.html) ?: FileHostLinks.lastSegment(page.url)
            context.error(text("FH_BK_UNRESOLVED").format(shown))
            return null
        }
        val urlName = FileHostLinks.lastSegment(download)
        val raw = when {
            pageName == null -> urlName
            options.bunkrCleanName -> pageName
            else -> formatItemFileName(pageName, urlName)
        }
        val name = FileHostNames.sanitize(raw, FileHostNames.sanitize(urlName, "bunkr-file"))
        if (options.shouldSkip(name)) {
            context.info(text("FH_FILTERED").format(name))
            return null
        }
        warnIfServerOffline(download, name)?.let(context::warn)
        return ResolvedFile(
            host = NAME,
            sourceUrl = sourceUrl,
            pageUrl = page.url.toString(),
            name = name,
            relativeFolder = folder,
            url = download.toString(),
            headers = mapOf("User-Agent" to listOf(USER_AGENT), "Referer" to listOf(DOWNLOAD_REFERER)),
            lastModified = albumDate ?: BunkrHtml.itemDate(page.html),
        )
    }

    /**
     * The CDN address from the page's variables (`jsCDN`), or from the download API for files without
     * them, with a token from the signing API.
     */
    private fun downloadLink(page: Page, context: FileHostContext): HttpUrl? {
        val variables = BunkrHtml.pageVariables(page.html)
        val cdn = variables["jsCDN"]?.let { if (it.startsWith("//")) "https:$it" else it }?.toHttpUrlOrNull()
        val unsigned = if (variables.isEmpty()) BunkrHtml.fileId(page.html)?.let { unsignedUrl(it, context) } else null
        val base = cdn ?: unsigned ?: return null
        val mediaPath = if (cdn != null) cdn.encodedPath
        else "/storage/media/" + base.encodedPathSegments.last { it.isNotEmpty() }

        val response = try {
            requestSignature(mediaPath, context)
        } catch (e: FileHostException) {
            context.warn(e.message.orEmpty())
            return null
        }
        // Without a signature the plain CDN link is still worth a try.
        val (token, expires) = signature(response) ?: return cdn
        return base.newBuilder().addQueryParameter("token", token).addQueryParameter("ex", expires).build()
    }

    private fun requestSignature(mediaPath: String, context: FileHostContext) =
        FileHostRequest.send(http, context, options, "GET", "$SIGN_API?path=${percentEncode(mediaPath)}", JSON_HEADERS)

    /** The token and the time it expires. */
    private fun signature(response: FileHostHttpResponse): Pair<String, String>? {
        val payload = if (response.isSuccess) json(response) else null
        return (payload.string("token") ?: return null) to (payload.string("ex") ?: return null)
    }

    /**
     * [url], a CDN link whose signature ran out, signed again; null when it is none or the API refuses. It needs
     * only the link, so it also works for a download that came from the browser, whose page is not known.
     */
    fun signAgain(url: String, context: FileHostContext): String? {
        val link = url.toHttpUrlOrNull()?.takeIf { expiresAt(url) != null } ?: return null
        val (token, expires) = try {
            signature(requestSignature(link.encodedPath, context))
        } catch (e: FileHostException) {
            context.warn(e.message.orEmpty())
            null
        } ?: return null
        return link.newBuilder().setQueryParameter("token", token).setQueryParameter("ex", expires).build().toString()
    }

    private fun unsignedUrl(fileId: String, context: FileHostContext): HttpUrl? {
        val body = buildJsonObject { put("id", fileId) }.toString().toByteArray()
        val response = try {
            FileHostRequest.send(
                http, context, options, "POST", DOWNLOAD_API, JSON_HEADERS + ("Content-Type" to "application/json"), body,
            )
        } catch (e: FileHostException) {
            context.warn(e.message.orEmpty())
            return null
        }
        val payload = if (response.isSuccess) json(response) else null
        val server = payload.string("mediafiles")?.toHttpUrlOrNull() ?: return null
        val path = payload.string("path")?.trim('/')?.ifEmpty { null } ?: return null
        return server.newBuilder().encodedPath("/$path").build()
    }

    /** Loads a page, switching once to the fallback domain when the mirror answers 403. */
    private fun fetchPage(url: HttpUrl, context: FileHostContext): Page {
        var current = url
        var triedFallback = false
        while (true) {
            val response = FileHostRequest.send(http, context, options, "GET", current.toString(), PAGE_HEADERS)
            if (response.status == 403 && !triedFallback) {
                triedFallback = true
                current = current.newBuilder().host(FALLBACK_DOMAIN).build()
                continue
            }
            if (!response.isSuccess) throw FileHostException(text("FH_PAGE_FAILED").format(current, response.status))
            return Page(response.finalUrl?.toHttpUrlOrNull() ?: current, response.body)
        }
    }

    private fun warnIfServerOffline(download: HttpUrl, name: String): String? {
        val server = download.host.substringBefore('.')
        val state = serverStatus()[server.lowercase()] ?: return null
        return if (state.equals("Operational", ignoreCase = true)) null else text("FH_BK_OFFLINE").format(server, name)
    }

    /** Read once, and only for warnings: carry on without it when the status page does not answer. */
    @Synchronized
    private fun serverStatus(): Map<String, String> = serverStatus ?: try {
        val response = http.send("GET", STATUS_PAGE, PAGE_HEADERS, null)
        if (response.isSuccess) BunkrHtml.serverStatus(response.body) else emptyMap()
    } catch (_: FileHostException) {
        emptyMap()
    }.also { serverStatus = it }

    companion object {
        const val NAME = "Bunkr"
        const val SIGN_API = "https://glb-apisign.cdn.cr/sign"
        const val DOWNLOAD_API = "https://dl.bunkr.cr/api/_001_v2"
        const val DOWNLOAD_REFERER = "https://dl.bunkrr.cr/"
        const val FALLBACK_DOMAIN = "bunkr.cr"
        const val STATUS_PAGE = "https://status.bunkr.ru/"
        const val USER_AGENT = "Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"

        private val hostPattern = Regex("""(^|\.)bunkrr?\.[a-z]{2,}$""", RegexOption.IGNORE_CASE)
        private val illegalInBase = Regex("""[<>:"/\\|?*\x00-\x1f]""")
        private val ALBUM_TYPES = setOf("a")
        private val FILE_TYPES = setOf("f", "i", "v")
        private val PAGE_HEADERS = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        )
        private val JSON_HEADERS = mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json, text/plain, */*")

        fun isBunkrLink(url: String): Boolean =
            FileHostLinks.parseUrl(url)?.let { hostPattern.containsMatchIn(it.host) && urlType(it) != null } ?: false

        /** Whether [url] is of Bunkr's site, whatever the page; its files are on other domains. */
        fun isBunkrSite(url: String?): Boolean =
            url?.let(FileHostLinks::parseUrl)?.let { hostPattern.containsMatchIn(it.host) } ?: false

        /** When the signature of CDN link [url] runs out (seconds since 1970), or null for a link without one. */
        fun expiresAt(url: String): Long? {
            val link = url.toHttpUrlOrNull() ?: return null
            return if (link.queryParameter("token") == null) null else link.queryParameter("ex")?.toLongOrNull()
        }

        private fun urlType(url: HttpUrl): String? {
            val segments = url.pathSegments.filter { it.isNotEmpty() }
            if (segments.size < 2) return null
            return segments[segments.size - 2].lowercase().takeIf { it in ALBUM_TYPES || it in FILE_TYPES }
        }

        private fun withoutPageNumber(url: HttpUrl): HttpUrl {
            val builder = HttpUrl.Builder().scheme("https").host(url.host).encodedPath(url.encodedPath)
            for (i in 0 until url.querySize) {
                val key = url.queryParameterName(i)
                if (!key.equals("page", ignoreCase = true)) builder.addQueryParameter(key, url.queryParameterValue(i))
            }
            return builder.build()
        }

        /**
         * Combines the page's title with the CDN name as the original crawler does: identical names stay,
         * a CDN name that is the title or starts with `title-` / `title_` is kept, anything else becomes
         * `title-cdnname.ext`.
         */
        fun formatItemFileName(original: String, urlName: String): String {
            if (original == urlName) return original
            val (originalBase, extension) = FileHostNames.splitExtension(original)
            val (urlBase, _) = FileHostNames.splitExtension(urlName)
            if (urlBase == originalBase || urlBase.startsWith("$originalBase-") || urlBase.startsWith("${originalBase}_")) {
                return urlName
            }
            return illegalInBase.replace(originalBase, "") + "-" + urlBase + extension
        }

        /** Everything but RFC 3986's unreserved characters as `%XX`, `/` included. */
        private fun percentEncode(value: String): String =
            URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

        private fun json(response: FileHostHttpResponse): JsonObject? =
            runCatching { Json.parseToJsonElement(response.body) as? JsonObject }.getOrNull()

        private fun JsonObject?.string(key: String): String? =
            (this?.get(key) as? JsonPrimitive)?.contentOrNull?.ifEmpty { null }
    }
}

/** Reads what the resolver needs from Bunkr's album, file and status pages. */
object BunkrHtml {
    private val script = Regex(
        """<script\b[^>]*>(.*?)</script\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val jsVariable = Regex("""var\s+(\w+)\s*=\s*(".*?"|'.*?'|[^;]+);""", RegexOption.DOT_MATCHES_ALL)
    private val slug = Regex("""const\s+slug\s*=\s*"([a-zA-Z0-9_-]+)"""")
    private val unicodeEscape = Regex("""\\u([0-9a-fA-F]{4})""")
    private val number = Regex("""\d+""")
    private val blanks = Regex("""\s+""")
    private val relativeDate = Regex("""\bago\b|\byesterday\b|\btoday\b""", RegexOption.IGNORE_CASE)
    private val voidElements = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr",
    )

    /** ISO 8601 first, then the formats of the crawler's date_utils.py. Without a zone the date is UTC. */
    private val dateFormats: List<DateTimeFormatter> = listOf(
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("uuuu-MM-dd")
            .optionalStart().appendPattern("['T'][' ']HH:mm")
            .optionalStart().appendPattern(":ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .optionalEnd()
            .optionalStart().appendOffset("+HH:MM", "Z").optionalEnd()
            .optionalEnd(),
        pattern("d/M/uuuu"), pattern("MMMM d, uuuu"), pattern("MMM d, uuuu"), pattern("H:mm:ss d/M/uuuu"),
    ).map { it.toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT) }

    private fun pattern(p: String) = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p)

    /** The file pages an album page links to, once each. */
    fun itemPages(html: String, page: HttpUrl): List<String> = itemLinks(html, page).distinct()

    /**
     * Upload date (epoch ms) of each file of an album page, by file page. The `theDate` elements are
     * paired with the links by position, so the links are taken with their repeats.
     */
    fun itemDates(html: String, page: HttpUrl): Map<String, Long> {
        val dates = SimpleHtml.findTags(html, null).filter { it.hasClasses("theDate") }
            .map { parseDate(SimpleHtml.text(SimpleHtml.innerHtml(html, it))) }.toList()
        val result = HashMap<String, Long>()
        itemLinks(html, page).zip(dates) { link, date -> if (date != null) result[link] = date else result.remove(link) }
        return result
    }

    private fun itemLinks(html: String, page: HttpUrl): List<String> = SimpleHtml.findTags(html, "a")
        .filter { it.hasClasses("after:absolute", "after:z-10", "after:inset-0") }
        .mapNotNull { tag -> tag["href"]?.ifEmpty { null }?.let { page.resolve(it) }?.toString() }
        .toList()

    /** Upload date on a file page: `<time datetime>`, or the tooltip of a relative date ("3 days ago"). */
    fun itemDate(html: String): Long? {
        SimpleHtml.findTags(html, "time").firstOrNull()?.get("datetime")?.let(::parseDate)?.let { return it }
        return SimpleHtml.findTags(html, null)
            // Void elements have no text; innerHtml would run on into the rest of the page.
            .filter { it.name !in voidElements && it["title"] != null }
            .filter { relativeDate.containsMatchIn(SimpleHtml.text(SimpleHtml.innerHtml(html, it))) }
            .firstNotNullOfOrNull { parseDate(it["title"]) }
    }

    fun parseDate(text: String?): Long? {
        val value = blanks.replace(text.orEmpty().trim(), " ").ifEmpty { return null }
        for (format in dateFormats) {
            val parsed = try {
                format.parseBest(value, OffsetDateTime::from, LocalDateTime::from, LocalDate::from)
            } catch (_: DateTimeParseException) {
                continue
            }
            return when (parsed) {
                is OffsetDateTime -> parsed.toInstant()
                is LocalDateTime -> parsed.toInstant(ZoneOffset.UTC)
                else -> (parsed as LocalDate).atStartOfDay(ZoneOffset.UTC).toInstant()
            }.toEpochMilli()
        }
        return null
    }

    /** The highest page number in an album's pagination, 1 without one. */
    fun pageCount(html: String): Int {
        val nav = SimpleHtml.findTags(html, "nav").firstOrNull { it.hasClasses("pagination") } ?: return 1
        return number.findAll(SimpleHtml.text(SimpleHtml.innerHtml(html, nav), " "))
            .mapNotNull { it.value.toIntOrNull() }.maxOrNull()?.coerceAtLeast(1) ?: 1
    }

    fun albumName(html: String): String? {
        val div = SimpleHtml.findTags(html, "div")
            .firstOrNull { it.hasClasses("text-subs", "font-semibold", "flex", "text-base", "sm:text-lg") } ?: return null
        val h1 = SimpleHtml.findTags(html, "h1", div.end).firstOrNull() ?: return null
        return fixMojibake(SimpleHtml.text(SimpleHtml.innerHtml(html, h1))).ifEmpty { null }
    }

    fun itemFileName(html: String): String? {
        val h1 = SimpleHtml.findTags(html, "h1")
            .firstOrNull { it.hasClasses("text-subs", "font-semibold", "text-base", "sm:text-lg", "truncate") } ?: return null
        return fixMojibake(SimpleHtml.text(replaceCloudflareEmails(SimpleHtml.innerHtml(html, h1)))).ifEmpty { null }
    }

    /** The variables of the inline script that sets `jsCDN`. */
    fun pageVariables(html: String): Map<String, String> {
        val body = script.findAll(html).map { it.groupValues[1] }.firstOrNull { "var jsCDN" in it } ?: return emptyMap()
        return jsVariable.findAll(body).associate {
            it.groupValues[1] to unescapeJsPath(it.groupValues[2]).trim().trim('"', '\'')
        }
    }

    /** Undoes JavaScript's escapes in a path; `\uXXXX` left as it is reached the CDN literally and gave a 404. */
    fun unescapeJsPath(value: String): String =
        unicodeEscape.replace(value) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace("\\/", "/").replace("\\\\", "\\")

    fun fileId(html: String): String? =
        SimpleHtml.findTags(html, "script").firstNotNullOfOrNull { it["data-file-id"]?.ifEmpty { null } }

    fun mediaSlug(html: String): String? = slug.find(html)?.groupValues?.get(1)

    /** Lower-case server name to its state, from the status page. */
    fun serverStatus(html: String): Map<String, String> {
        val rows = SimpleHtml.findTags(html, "div")
            .filter { it.hasClasses("flex", "items-center", "gap-4", "py-4", "border-b", "border-soft") }.toList()
        val status = HashMap<String, String>()
        rows.forEachIndexed { i, row ->
            val part = html.substring(row.end, rows.getOrNull(i + 1)?.start ?: html.length)
            val name = SimpleHtml.findTags(part, "p").firstOrNull() ?: return@forEachIndexed
            val state = SimpleHtml.findTags(part, "span").firstOrNull() ?: return@forEachIndexed
            status[SimpleHtml.text(SimpleHtml.innerHtml(part, name)).lowercase()] =
                SimpleHtml.text(SimpleHtml.innerHtml(part, state))
        }
        return status
    }

    /** Cloudflare replaces whatever looks like an e-mail address with an XOR-ed tag; puts the text back. */
    private fun replaceCloudflareEmails(fragment: String): String {
        var result = fragment
        val tags = SimpleHtml.findTags(fragment, null)
            .filter { (it.name == "a" || it.name == "span") && it.hasClasses("__cf_email__") }
        for (tag in tags.sortedByDescending { it.start }) {
            val decoded = tag["data-cfemail"]?.let(::decodeCloudflareEmail) ?: continue
            val close = result.indexOf("</" + tag.name, tag.end, ignoreCase = true)
            val end = if (close < 0) tag.end else result.indexOf('>', close) + 1
            val escaped = decoded.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            result = result.substring(0, tag.start) + escaped + result.substring(end)
        }
        return result
    }

    /** The address in a `data-cfemail` value: hex bytes, each XOR-ed with the first; null if it is not one. */
    fun decodeCloudflareEmail(hex: String): String? {
        if (hex.length < 2 || hex.length % 2 != 0) return null
        val bytes = hex.chunked(2).map { it.toIntOrNull(16) ?: return null }
        return bytes.drop(1).map { (it xor bytes[0]).toByte() }.toByteArray().decodeToString()
    }

    /** Repairs UTF-8 that was read as Latin-1 (`CafÃ©`); any other text comes back unchanged. */
    fun fixMojibake(text: String): String {
        if (text.all { it.code < 0x80 } || text.any { it.code > 0xFF }) return text
        return try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(text.toByteArray(Charsets.ISO_8859_1))).toString()
        } catch (_: CharacterCodingException) {
            text
        }
    }
}
