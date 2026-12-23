package xdm.app

/**
 * The speeds of the downloads transferring right now, for the list's speed column and the totals under it.
 * Fed by the engine's progress events, which only come while data does: a download that has not reported for
 * [STALE_MS] counts as standing still, though its record keeps the last speed.
 */
object DownloadStats {
    const val STALE_MS = 3000L

    private class Entry(var speed: Float, var downloaded: Long, var at: Long)

    /** [session] bytes and the [peak] speed are since XDM started. */
    data class Snapshot(val speed: Float, val session: Long, val peak: Float)

    /** Replaceable in tests. */
    internal var now: () -> Long = System::currentTimeMillis

    private val entries = HashMap<Long, Entry>()
    private var session = 0L
    private var peak = 0f

    @Synchronized
    fun update(id: Long, speed: Float, downloaded: Long) {
        val entry = entries[id]
        if (entry == null) {
            // What a resumed download already had was not received now: the first report only sets the start.
            entries[id] = Entry(maxOf(speed, 0f), downloaded, now())
            return
        }
        session += maxOf(downloaded - entry.downloaded, 0L)
        entry.speed = maxOf(speed, 0f)
        entry.downloaded = downloaded
        entry.at = now()
    }

    /** The download ended, failed or was paused. */
    @Synchronized
    fun remove(id: Long) {
        entries.remove(id)
    }

    /** Bytes per second of download [id]; 0 when it stands still. */
    @Synchronized
    fun speedOf(id: Long): Float = entries[id]?.let(::current) ?: 0f

    @Synchronized
    fun snapshot(): Snapshot {
        val total = entries.values.sumOf { current(it).toDouble() }.toFloat()
        peak = maxOf(peak, total)
        return Snapshot(total, session, peak)
    }

    @Synchronized
    internal fun reset() {
        entries.clear()
        session = 0
        peak = 0f
        now = System::currentTimeMillis
    }

    private fun current(entry: Entry): Float = if (now() - entry.at > STALE_MS) 0f else entry.speed
}
