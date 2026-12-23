package xdm.app.filehosts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import xdm.app.I8N.text
import xdm.core.network.http.HeaderMap
import java.security.MessageDigest

/**
 * Lists gofile.io folders through the site's API. Port of the core of gofile-downloader-gui (derived
 * from ltsdw/gofile-downloader). One resolver uses one account for all its links.
 */
class GofileResolver(
    private val http: FileHostHttp,
    private val options: FileHostOptions,
    private val unixSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) : FileHostResolver {
    private var token = ""
    private val salt = options.gofileSalt.ifBlank { DEFAULT_SALT }

    override val name: String get() = NAME

    override fun canHandle(url: String): Boolean = isGofileLink(url)

    override fun resolve(link: FileHostLink, context: FileHostContext): List<ResolvedFile> {
        val contentId = parseContentId(link.url)
        if (token.isEmpty()) authenticate(context)
        val root = if (options.createSubfolders) FileHostNames.sanitize(contentId, "gofile") else ""
        return Listing(link.url, link.password?.let(::sha256), context).apply { walk(contentId, root, isRoot = true) }.files
    }

    private fun authenticate(context: FileHostContext) {
        if (options.gofileAccountToken.isNotBlank()) {
            token = options.gofileAccountToken.trim()
            context.info(text("FH_GF_USING_TOKEN"))
            return
        }
        val response = FileHostRequest.send(http, context, options, "POST", "$API/accounts", apiHeaders(0), ByteArray(0))
        val payload = json(response)
        val status = payload.string("status")
        if (status != "ok") throw FileHostException(text("FH_GF_ACCOUNT_FAILED").format(response.status, status))
        token = (payload["data"] as? JsonObject)?.string("token")?.ifEmpty { null }
            ?: throw FileHostException(text("FH_GF_NO_TOKEN"))
        context.info(text("FH_GF_GUEST_CREATED"))
    }

    private inner class Listing(
        private val sourceUrl: String,
        private val passwordHash: String?,
        private val context: FileHostContext,
    ) {
        val files = ArrayList<ResolvedFile>()
        private val names = FileHostNameRegistry()

        fun walk(contentId: String, folder: String, isRoot: Boolean = false) {
            context.throwIfCancelled()
            val data = fetchContent(contentId)
            val passwordStatus = data.string("passwordStatus")
            if (!passwordStatus.isNullOrEmpty() && passwordStatus != "passwordOk") {
                throw FileHostPasswordException(text("FH_PASSWORD_REQUIRED").format(contentId))
            }
            if (data.string("type") != "folder") {
                addFile(data, folder)
                return
            }
            val path = if (isRoot) folder else {
                val name = FileHostNames.sanitize(data.string("name"))
                FileHostNames.joinRelative(folder, names.reserve(folder, name, isFolder = true))
            }
            for (child in (data["children"] as? JsonObject).orEmpty().values.filterIsInstance<JsonObject>()) {
                context.throwIfCancelled()
                if (child.string("type") != "folder") addFile(child, path)
                else child.string("id")?.ifEmpty { null }?.let { walk(it, path) }
            }
        }

        private fun fetchContent(contentId: String): JsonObject {
            var url = "$API/contents/$contentId?cache=true&sortField=createTime&sortDirection=1"
            if (passwordHash != null) url += "&password=$passwordHash"
            var status: String? = null
            // A request right at the turn of the 4 hour slot can be signed with the previous one.
            for (slotOffset in intArrayOf(0, -1)) {
                val response = FileHostRequest.send(http, context, options, "GET", url, apiHeaders(slotOffset))
                val payload = json(response)
                status = payload.string("status")
                when (status) {
                    "ok" -> return payload["data"] as? JsonObject ?: JsonObject(emptyMap())
                    "error-passwordRequired" -> throw FileHostPasswordException(text("FH_PASSWORD_REQUIRED").format(contentId))
                    "error-passwordWrong" -> throw FileHostPasswordException(text("FH_PASSWORD_WRONG").format(contentId))
                    "error-notFound" -> throw FileHostException(text("FH_NOT_FOUND").format(contentId))
                }
            }
            throw FileHostException(text("FH_GF_REFUSED").format(contentId, status))
        }

        private fun addFile(node: JsonObject, folder: String) {
            val rawName = node.string("name")
            val url = node.string("link")?.ifEmpty { null } ?: return context.warn(text("FH_NO_LINK").format(rawName))
            val size = (node["size"] as? JsonPrimitive)?.takeUnless { it.isString }
            files += ResolvedFile(
                host = NAME,
                sourceUrl = sourceUrl,
                pageUrl = sourceUrl,
                name = names.reserve(folder, FileHostNames.sanitize(rawName)),
                relativeFolder = folder,
                url = url,
                size = size?.longOrNull ?: size?.doubleOrNull?.toLong(),
                headers = downloadHeaders(),
                cookie = "accountToken=$token",
            )
        }
    }

    private fun apiHeaders(slotOffset: Int): Map<String, String> = buildMap {
        put("User-Agent", USER_AGENT)
        put("Accept", "*/*")
        put("Origin", SITE)
        put("Referer", "$SITE/")
        put("X-Website-Token", websiteToken(USER_AGENT, token, salt, unixSeconds(), slotOffset))
        put("X-BL", "en-US")
        if (token.isNotEmpty()) {
            put("Authorization", "Bearer $token")
            put("Cookie", "accountToken=$token")
        }
    }

    private fun downloadHeaders(): HeaderMap = mapOf(
        "User-Agent" to listOf(USER_AGENT),
        "Accept" to listOf("*/*"),
        "Origin" to listOf(SITE),
        "Referer" to listOf("$SITE/"),
        "Authorization" to listOf("Bearer $token"),
    )

    private fun json(response: FileHostHttpResponse): JsonObject =
        runCatching { Json.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
            ?: throw FileHostException(
                text("FH_NOT_JSON").format(response.status, response.body.take(200).replace(blanks, " "))
            )

    companion object {
        const val NAME = "GoFile"
        const val API = "https://api.gofile.io"
        const val USER_AGENT = "Mozilla/5.0"

        /** From the site's JavaScript. GoFile changes it now and then, so the options can override it. */
        const val DEFAULT_SALT = "12af056dacea0b"

        private const val SITE = "https://gofile.io"
        private const val TOKEN_SLOT_SECONDS = 14_400L
        private val linkPattern = Regex("""gofile\.io/(?:d|w)/([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
        private val bareId = Regex("""^[A-Za-z0-9]{4,}$""")
        private val blanks = Regex("""\s+""")

        fun isGofileLink(url: String): Boolean = linkPattern.containsMatchIn(url)

        fun parseContentId(url: String): String {
            val cleaned = url.trim().substringBefore('?').substringBefore('#').trimEnd('/')
            return linkPattern.find(cleaned)?.groupValues?.get(1)
                ?: cleaned.takeIf { bareId.matches(it) }
                ?: throw FileHostException(text("FH_INVALID_URL").format(url))
        }

        /** The API's X-Website-Token: a hash of the user agent, language, account token, 4 hour slot and salt. */
        fun websiteToken(userAgent: String, accountToken: String, salt: String, unixSeconds: Long, slotOffset: Int = 0): String =
            sha256("$userAgent::en-US::$accountToken::${unixSeconds / TOKEN_SLOT_SECONDS + slotOffset}::$salt")

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
