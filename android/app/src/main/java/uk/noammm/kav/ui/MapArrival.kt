package uk.noammm.kav.ui

// Whether a map's own streets have come in, so it may show, and whether it's stuck and should be loaded again.
// MapLibre counts a piece that failed to load as loaded, so a frame it calls whole (RenderMode Full) can be the style's
// empty ground with Kav's marks on it. The pieces' own news (MapView.OnTileActionListener) tell the two apart: a whole
// frame shows the streets only when no piece in it failed without a picture. A piece that came from the phone's cache
// and then failed to be checked online keeps its picture, so it isn't counted as failed. A source whose file can't be
// read at all sends no news and never gets a whole frame: heard nothing for STUCK_MS while no piece is on its way, it's
// stuck. A piece on its way isn't silence: on a slow connection one can take far longer than STUCK_MS (MapLibre's HTTP
// client gives up only after 10 s with no byte at all), and a try (anew) would throw it away. Looked at outside the
// maps' area (outside), MapLibre asks for no piece at all, as a map file's own bounds say it has none there: no news
// there is the map as it is, empty, not a map that's stuck.
internal class MapArrival {
    enum class News { ASKED, CAME, FAILED, BUSY }

    private val came = HashSet<String>()
    private val failed = HashSet<String>()
    // Pieces asked of the network and not yet in or failed, with when they were asked.
    private val asked = HashMap<String, Long>()
    // Only this source's pieces count, when set: the satellite photos, whose names on top may be left out.
    private var only: String? = null
    private var heardAt = 0L
    // A piece of this style has come or failed, or it was kept with its pieces (MapPool).
    private var any = false
    // A whole frame came with failed pieces in it.
    var failing = false
        private set

    // A style set or set again: what was heard before was of the last one.
    fun start(now: Long, only: String? = null, kept: Boolean = false) {
        came.clear(); failed.clear(); asked.clear(); failing = false
        this.only = only
        heardAt = now
        any = kept
    }

    fun piece(news: News, source: String, key: String, now: Long) {
        if (only != null && source != only) return
        val id = "$source/$key"
        when (news) {
            News.ASKED -> { asked[id] = now; return }
            News.CAME -> { came += id; failed -= id; any = true }
            News.FAILED -> { if (id !in came) failed += id; any = true }
            // Kav's own marks (vehicles, the rider) are pieces too, parsed again with every move: only a piece that
            // came being worked on is news of the streets.
            News.BUSY -> if (id !in came) return
        }
        asked -= id
        if (news != News.FAILED) heardAt = now
    }

    // A whole frame: true when it shows the streets, false when pieces in it failed, null when no piece of the style
    // has come or failed yet: just after a style is set, MapLibre can call a frame whole before it has asked for any.
    // Outside the maps' area, with none asked, it is whole as it is.
    fun whole(outside: Boolean = false): Boolean? {
        if (!any) return if (outside && asked.isEmpty()) true else null
        failing = failed.isNotEmpty()
        return !failing
    }

    // Nothing failed so far: a map closed before it showed may still be kept for the next screen (MapPool).
    val clean get() = failed.isEmpty()

    // MapLibre says nothing of a piece it stops asking for (one the camera moved away from), so one asked
    // IN_FLIGHT_MS ago no longer counts as on its way.
    fun stuck(now: Long, outside: Boolean = false) = failing ||
        !(outside && !any && asked.isEmpty()) && now - heardAt >= STUCK_MS && asked.values.none { now - it < IN_FLIGHT_MS }

    // Not drawing for now (Kav out of sight, the map scrolled away): no news isn't a sign of being stuck.
    fun paused(now: Long) { heardAt = now }

    companion object {
        // Longer than the file's own first reads take (127 bytes of header and 1,178 of metadata, then a few KB of
        // directory with each piece), which come before any piece is asked for.
        const val STUCK_MS = 10_000L
        const val IN_FLIGHT_MS = 120_000L

        // Where Kav's maps have pieces, all of them together: the bounds in the headers of its own map's file
        // (34.15 to 35.95 east, 29.45 to 33.35 north) and of OpenFreeMap's (34.00 to 35.92, 29.44 to 33.45), and GovMap's.
        private const val WEST = 34.0
        private const val SOUTH = 29.4
        private const val EAST = 35.95
        private const val NORTH = 33.46

        // A view that takes in none of that area.
        fun outside(south: Double, west: Double, north: Double, east: Double) =
            north < SOUTH || south > NORTH || east < WEST || west > EAST

        // The wait before the next try, after the tries already failed: 2, 4 and 8 seconds, then every 15 while the
        // map is on screen, so it shows within moments of its pieces being reachable again.
        fun pause(tries: Int): Long = (2_000L shl tries.coerceIn(0, 3)).coerceAtMost(15_000L)

        // Setting the same style again keeps every piece MapLibre has of a source whose tiles didn't change, failed ones
        // too, and it never asks for those again. So each try names the style's own sources anew: MapLibre drops their
        // pieces and asks for each one again (those that came are still in its cache, kept by address).
        fun named(source: String, tries: Int) = if (tries == 0) source else "$source~$tries"

        fun anew(json: String, tries: Int): String {
            if (tries == 0) return json
            val style = org.json.JSONObject(json)
            val sources = style.optJSONObject("sources") ?: return json
            val renamed = org.json.JSONObject()
            for (id in sources.keys()) renamed.put(named(id, tries), sources.get(id))
            style.put("sources", renamed)
            val layers = style.optJSONArray("layers")
            if (layers != null) for (i in 0 until layers.length()) {
                val layer = layers.optJSONObject(i) ?: continue
                val source = layer.optString("source")
                if (source.isNotEmpty()) layer.put("source", named(source, tries))
            }
            return style.toString()
        }
    }
}
