package uk.noammm.kav.ui

// Whether a map's own streets have come in, so it may show, and whether it's stuck and should be loaded again.
// MapLibre counts a piece that failed to load as loaded, so a frame it calls whole (RenderMode Full) can be the style's
// empty ground with Kav's marks on it. The pieces' own news (MapView.OnTileActionListener) tell the two apart: a whole
// frame shows the streets only when no piece in it failed without a picture. A piece that came from the phone's cache
// and then failed to be checked online keeps its picture, so it isn't counted as failed. A source whose file can't be
// read at all sends no news and never gets a whole frame: heard nothing for STUCK_MS, it's stuck.
internal class MapArrival {
    enum class News { CAME, FAILED, BUSY }

    private val came = HashSet<String>()
    private val failed = HashSet<String>()
    // Only this source's pieces count, when set: the satellite photos, whose names on top may be left out.
    private var only: String? = null
    private var heardAt = 0L
    // A whole frame came with failed pieces in it.
    var failing = false
        private set

    // A style set or set again: what was heard before was of the last one.
    fun start(now: Long, only: String? = null) {
        came.clear(); failed.clear(); failing = false
        this.only = only
        heardAt = now
    }

    fun piece(news: News, source: String, key: String, now: Long) {
        if (only != null && source != only) return
        val id = "$source/$key"
        when (news) {
            News.CAME -> { came += id; failed -= id }
            News.FAILED -> if (id !in came) failed += id
            News.BUSY -> {}
        }
        if (news != News.FAILED) heardAt = now
    }

    // A whole frame: true when it shows the streets.
    fun whole(): Boolean {
        failing = failed.isNotEmpty()
        return !failing
    }

    // Nothing failed so far: a map closed before it showed may still be kept for the next screen (MapPool).
    val clean get() = failed.isEmpty()

    fun stuck(now: Long) = failing || now - heardAt >= STUCK_MS

    // Not drawing for now (Kav out of sight, the map scrolled away): no news isn't a sign of being stuck.
    fun paused(now: Long) { heardAt = now }

    companion object {
        // Longer than any piece takes on a slow network, which keeps sending news as pieces come.
        const val STUCK_MS = 10_000L

        // The wait before the next try, after the tries already failed: 2, 4 and 8 seconds, then every 15 while the
        // map is on screen, so it shows within moments of its pieces being reachable again.
        fun pause(tries: Int): Long = (2_000L shl tries.coerceIn(0, 3)).coerceAtMost(15_000L)
    }
}
