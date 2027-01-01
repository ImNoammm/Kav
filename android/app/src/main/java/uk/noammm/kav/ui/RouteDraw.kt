package uk.noammm.kav.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

// A trip's or a line's route drawing itself on its map as its page opens, from where it starts to where it ends, each
// stop coming in as the line gets to it: it says which way the route goes. Once a page, however often its map comes back.
// TileMap draws it, in the order of MapGeometry.route.
class RouteDraw(still: Boolean) {
    // All of it is there: the map goes on as any other, with nothing left of this.
    var done by mutableStateOf(still)
    // How far along its time it is: the line is drawn from 0 to 1, and the last marks come in from there to END.
    var at by mutableFloatStateOf(0f)
    // How far the stops are in: behind the line, a few times a second, so a line of eighty doesn't start another fade
    // at each frame.
    var stops by mutableFloatStateOf(0f)
    // The share of the way drawn.
    val share get() = FastOutSlowInEasing.transform(at.coerceIn(0f, 1f)) + (at - 1f).coerceAtLeast(0f)

    companion object {
        // How long a mark (a station's way in, the end) takes to come in, as a share of the line's time.
        const val MARK_IN = .2f
        const val END = 1f + MARK_IN
        // Half a second for all of it.
        const val LINE_MS = 500f / END
        const val STOPS_MS = 80L
    }
}

// Kept by the page, so its route isn't drawn again when the page comes back from what it opened. With Android's
// animations off or the phone's power saver on, the route is simply there.
@Composable
internal fun rememberRouteDraw(key: Any?): RouteDraw {
    val ctx = LocalContext.current
    return remember(key) { RouteDraw(still = !android.animation.ValueAnimator.areAnimatorsEnabled() || savingPower(ctx)) }
}

// A route as it is drawn: how far along it each place is and what of each line there is so far, by the share of the
// whole way, 0 to 1. legs: its roads in the order they are travelled.
internal class DrawnRoute(legs: List<List<Pair<Double, Double>>>) {
    private class Piece(val points: List<Pair<Double, Double>>, val from: Double) {
        val along = DoubleArray(points.size).also { a ->
            for (i in 1 until points.size) a[i] = a[i - 1] + metres(points[i - 1].first, points[i - 1].second, points[i].first, points[i].second)
        }
        val length get() = along.lastOrNull() ?: 0.0

        // The piece's part of the first metres of the way; null while they don't get to it.
        fun upTo(metres: Double): List<Pair<Double, Double>>? {
            val left = metres - from
            if (left <= 0.0) return null
            if (left >= length) return points
            val next = along.indexOfFirst { it > left }
            val step = along[next] - along[next - 1]
            val t = if (step <= 0.0) 0.0 else (left - along[next - 1]) / step
            val a = points[next - 1]; val b = points[next]
            return points.subList(0, next) + ((a.first + (b.first - a.first) * t) to (a.second + (b.second - a.second) * t))
        }
    }

    private val roads = ArrayList<Piece>().apply {
        var from = 0.0
        for (l in legs) { add(Piece(thinned(l), from)); from += last().length }
    }
    private val total = roads.lastOrNull()?.let { it.from + it.length } ?: 0.0
    // Whether there is a road to draw yet.
    val known get() = total > 0.0
    private val pieces = java.util.IdentityHashMap<List<Pair<Double, Double>>, Piece>()
    private val reached = HashMap<Pair<Double, Double>, Float>()

    // Where along the way a place is: on the first road that passes it, else on the nearest one.
    fun reach(lat: Double, lon: Double): Float = reached.getOrPut(lat to lon) {
        val road = if (total <= 0.0) null else roads.firstOrNull { distanceToPath(lat, lon, it.points) < NEAR_M }
            ?: roads.minByOrNull { distanceToPath(lat, lon, it.points) }
        if (road == null) 0f else ((road.from + alongPath(lat, lon, road.points)) / total).toFloat().coerceIn(0f, 1f)
    }

    // A line as far as it is drawn: whole when it's no part of the way (MapLine.leg), null before the way gets to it.
    fun drawn(line: MapLine, share: Float): MapLine? {
        val road = roads.getOrNull(line.leg)
        if (road == null || share >= 1f || line.points.size < 2) return line
        val piece = pieces.getOrPut(line.points) {
            val points = thinned(line.points)
            Piece(points, road.from + alongPath(points.first().first, points.first().second, road.points))
        }
        return piece.upTo(share * total)?.let { line.copy(points = it) }
    }

    companion object {
        private const val NEAR_M = 40.0
        private const val MOST_POINTS = 600

        // A road of thousands of points is sent at each frame while it is drawn: every second or third of them does
        // there, its ends kept. A road has the most points where it bends.
        internal fun thinned(road: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
            if (road.size <= MOST_POINTS) return road
            val every = (road.size + MOST_POINTS - 2) / (MOST_POINTS - 1)
            return road.filterIndexed { i, _ -> i % every == 0 && i != road.lastIndex } + road.last()
        }
    }
}
