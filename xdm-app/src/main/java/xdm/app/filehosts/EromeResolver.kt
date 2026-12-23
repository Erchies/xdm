package xdm.app.filehosts

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import xdm.app.I8N.text

/**
 * Lists the videos and images of an erome.com album. Port of the collecting half of
 * M4p4/EromeDownloader; the CDN refuses requests without the album page as Referer.
 */
class EromeResolver(private val http: FileHostHttp, private val options: FileHostOptions) : FileHostResolver {
    override val name: String get() = NAME

    override fun canHandle(url: String): Boolean = isEromeLink(url)

    override fun resolve(link: FileHostLink, context: FileHostContext): List<ResolvedFile> {
        val albumId = albumId(link.url) ?: throw FileHostException(text("FH_INVALID_URL").format(link.url))
        // Albums are served from www only; a bare erome.com link would just redirect.
        val albumUrl = "https://$HOST/a/$albumId"
        val response = FileHostRequest.send(http, context, options, "GET", albumUrl, PAGE_HEADERS)
        if (!response.isSuccess) throw FileHostException(text("FH_PAGE_FAILED").format(albumUrl, response.status))

        // The CDN checks the Referer, so send the address the page really came from.
        val pageUrl = response.finalUrl ?: albumUrl
        val title = albumTitle(response.body) ?: albumId
        val media = mediaUrls(response.body, pageUrl)
        context.info(text("FH_ALBUM").format(title, media.size))
        if (media.isEmpty()) throw FileHostException(text("FH_ALBUM_EMPTY").format(link.url))

        val folder = if (options.createSubfolders) FileHostNames.sanitize(title, albumId) else ""
        val names = FileHostNameRegistry()
        return media.mapNotNull { url ->
            val name = FileHostNames.sanitize(url.toHttpUrlOrNull()?.let(FileHostLinks::lastSegment), "erome-file")
            if (options.shouldSkip(name)) {
                context.info(text("FH_FILTERED").format(name))
                return@mapNotNull null
            }
            ResolvedFile(
                host = NAME,
                sourceUrl = link.url,
                pageUrl = pageUrl,
                name = names.reserve(folder, name),
                relativeFolder = folder,
                url = url,
                headers = mapOf("User-Agent" to listOf(USER_AGENT), "Referer" to listOf(pageUrl)),
            )
        }
    }

    companion object {
        const val NAME = "Erome"
        const val HOST = "www.erome.com"
        const val USER_AGENT = "Mozilla/5.0"

        private val hostPattern = Regex("""(^|\.)erome\.com$""", RegexOption.IGNORE_CASE)
        private val albumPath = Regex("""^/a/([A-Za-z0-9]+)/?$""", RegexOption.IGNORE_CASE)
        private val PAGE_HEADERS = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        )

        fun isEromeLink(url: String): Boolean = albumId(url) != null

        private fun albumId(url: String): String? {
            val parsed = FileHostLinks.parseUrl(url)?.takeIf { hostPattern.containsMatchIn(it.host) } ?: return null
            return albumPath.find(parsed.encodedPath)?.groupValues?.get(1)
        }

        /** The album's name, from the Open Graph title. */
        fun albumTitle(html: String): String? =
            SimpleHtml.findTags(html, "meta").firstOrNull { it["property"].equals("og:title", ignoreCase = true) }
                ?.get("content")?.trim()?.ifEmpty { null }

        /** Every video (`<source src>`), then every image (`<div class="img" data-src>`), in page order, once each. */
        fun mediaUrls(html: String, pageUrl: String): List<String> {
            val base = pageUrl.toHttpUrlOrNull()
            val videos = SimpleHtml.findTags(html, "source").map { it["src"] }
            val images = SimpleHtml.findTags(html, "div").filter { it.hasClasses("img") }.map { it["data-src"] }
            return (videos + images)
                .mapNotNull { value -> value?.trim()?.ifEmpty { null } }
                .mapNotNull { value -> (base?.resolve(value) ?: value.toHttpUrlOrNull())?.toString() }
                .distinctBy { it.lowercase() }
                .toList()
        }
    }
}
