package xdm.app.filehosts

import xdm.app.I8N
import java.util.concurrent.CopyOnWriteArrayList

class FakeRequest(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

/** Answers requests from registered routes; the most recently added matching one wins. */
class FakeHttp : FileHostHttp {
    private class Route(val method: String, val matches: (String) -> Boolean, val respond: (FakeRequest) -> FileHostHttpResponse)

    private val routes = ArrayList<Route>()
    val requests = CopyOnWriteArrayList<FakeRequest>()

    fun on(method: String, prefix: String, status: Int, body: String) =
        on(method, { it.startsWith(prefix) }) { FileHostHttpResponse(status, body) }

    fun on(method: String, matches: (String) -> Boolean, respond: (FakeRequest) -> FileHostHttpResponse) =
        apply { routes += Route(method, matches, respond) }

    fun requestsTo(prefix: String): List<FakeRequest> = requests.filter { it.url.startsWith(prefix) }

    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): FileHostHttpResponse {
        val request = FakeRequest(method, url, headers, body?.decodeToString())
        requests += request
        return routes.lastOrNull { it.method == method && it.matches(url) }?.respond?.invoke(request)
            ?: FileHostHttpResponse(404, "not found: $url")
    }
}

/** Messages come from the bundled English file, so tests can check what the user would read. */
fun loadEnglish() {
    I8N.loadTexts("en", { I8N::class.java.getResourceAsStream("/lang/$it.txt") }, null)
}
