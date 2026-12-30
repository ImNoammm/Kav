package uk.noammm.kav.ui

import uk.noammm.kav.data.Transit

// A walk's turns in words, and the one coming next.

// A turn as said: "Turn right onto Kaplan"; a way with no name of its own (a pavement, a crossing, a path) isn't named, so
// "Turn left" alone. At a roundabout on foot, which way it takes the rider, from the walk's own road: the planner only
// says "round the roundabout" (issue 74: "At the roundabout, take the path" where Yair just turned left along the
// pavement). The first one says where to set out along.
internal fun turnText(t: Transit.Turn, walk: Transit.Leg? = null, platform: String = "", last: Boolean = false): String {
    // The last turn of a walk that ends at a train's stop, onto a way named for a platform of the station's: the platform
    // the train leaves from is the one to go to, and the way's own name says another.
    if (last && platform.isNotBlank() && isPlatformWay(t.street)) {
        return T("Continue to platform $platform", "המשיכו לרציף $platform")
    }
    // A street in the other language's script kept whole, so it doesn't turn the sentence round it.
    val named = t.street.takeIf { it.isNotBlank() && !isPlatformWay(it) }?.let { "\u2068$it\u2069" }
    return when (t.way) {
        "DEPART" -> if (named == null) T("Start walking", "התחילו ללכת") else T("Head along $named", "התחילו ללכת ב$named")
        "LEFT" -> if (named == null) T("Turn left", "פנו שמאלה") else T("Turn left onto $named", "פנו שמאלה ל$named")
        "RIGHT" -> if (named == null) T("Turn right", "פנו ימינה") else T("Turn right onto $named", "פנו ימינה ל$named")
        "SLIGHTLY_LEFT" -> if (named == null) T("Bear left", "המשיכו קלות שמאלה") else T("Bear left onto $named", "המשיכו קלות שמאלה ל$named")
        "SLIGHTLY_RIGHT" -> if (named == null) T("Bear right", "המשיכו קלות ימינה") else T("Bear right onto $named", "המשיכו קלות ימינה ל$named")
        "HARD_LEFT" -> if (named == null) T("Turn sharp left", "פנו חדות שמאלה") else T("Turn sharp left onto $named", "פנו חדות שמאלה ל$named")
        "HARD_RIGHT" -> if (named == null) T("Turn sharp right", "פנו חדות ימינה") else T("Turn sharp right onto $named", "פנו חדות ימינה ל$named")
        "UTURN_LEFT", "UTURN_RIGHT" -> if (named == null) T("Turn back", "הסתובבו לאחור") else T("Turn back along $named", "חזרו לאחור ב$named")
        "CIRCLE_CLOCKWISE", "CIRCLE_COUNTERCLOCKWISE" -> when (walk?.let { roundaboutTurn(t, it) }) {
            -1 -> T("At the roundabout, turn left", "בכיכר, פנו שמאלה")
            1 -> T("At the roundabout, turn right", "בכיכר, פנו ימינה")
            0 -> T("At the roundabout, go straight on", "בכיכר, המשיכו ישר")
            else -> if (named != null) T("At the roundabout, take $named", "בכיכר, המשיכו ל$named")
                else T("Go round the roundabout", "המשיכו מסביב לכיכר")
        }
        "ELEVATOR" -> T("Take the lift", "עלו במעלית")
        "ENTER_STATION" -> T("Enter the station", "היכנסו לתחנה")
        "EXIT_STATION" -> T("Leave the station", "צאו מהתחנה")
        "FOLLOW_SIGNS" -> T("Follow the signs", "עקבו אחרי השילוט")
        else -> if (named == null) T("Continue straight", "המשיכו ישר") else T("Continue along $named", "המשיכו ב$named")
    }
}

// A way named only for a platform ("Platform 3;4", "רציף 3;4", "3;4"): the footpaths inside a station are named after
// the platforms they run along, so a turn onto one says nothing of the platform the train leaves from, which the card
// gives beside the stop. Such a name is left out and the turn says where to go alone, never a platform to walk to.
private val PLATFORM_WAY = Regex(
    """^\s*(platform|platforms|רציף|רציפים|פלטפורמה)\s*[0-9א-תA-Za-z]{1,3}(\s*[;,\-/]\s*[0-9א-תA-Za-z]{1,3})*\s*$|^\s*[0-9]{1,2}\s*[;,]\s*[0-9]{1,2}\s*$""",
    RegexOption.IGNORE_CASE,
)

internal fun isPlatformWay(name: String): Boolean = PLATFORM_WAY.matches(name)

// A turn as said to the rider, and where along the walk's road it begins and ends, in metres. The planner tells a roundabout
// in steps (round it, then the turn off it, sometimes a bend into it), so a rider going straight on was told to turn right and
// then left: those are one turn here, from the way in to the way out.
private class SaidTurn(val turn: Transit.Turn, val from: Double, val to: Double)

private fun isRoundabout(t: Transit.Turn) = t.way.startsWith("CIRCLE_")

private fun saidTurns(walk: Transit.Leg): List<SaidTurn> {
    val turns = walk.turns.drop(1).filter { it.lat.isFinite() && it.lon.isFinite() && (it.lat != 0.0 || it.lon != 0.0) }
        .map { it to alongPath(it.lat, it.lon, walk.shape) }
    val out = ArrayList<SaidTurn>()
    var i = 0
    while (i < turns.size) {
        val (turn, at) = turns[i++]
        if (!isRoundabout(turn)) { out.add(SaidTurn(turn, at, at)); continue }
        var from = at
        var to = at + turn.metres
        while (out.isNotEmpty() && out.last().turn.way in BENDS && from - out.last().from in 0.0..ROUNDABOUT_NEAR_M) from = out.removeAt(out.lastIndex).from
        while (i < turns.size && turns[i].first.way in BENDS && turns[i].second <= to + ROUNDABOUT_NEAR_M) to = maxOf(to, turns[i++].second)
        out.add(SaidTurn(turn, from, to))
    }
    return out
}

// Which way a roundabout takes the rider on foot: the way the walk's road goes on after it against the way it came in,
// -1 left, 1 right, 0 straight on; null without a road to tell by, and for one that takes them back the way they came.
internal fun roundaboutTurn(t: Transit.Turn, walk: Transit.Leg): Int? {
    val road = walk.shape
    if (road.size < 2) return null
    val turns = saidTurns(walk)
    val i = turns.indexOfFirst { it.turn === t }
    val said = turns.getOrNull(i) ?: return null
    // Read only as far as the turns before and after it, which are said on their own.
    val back = maxOf(said.from - ROUNDABOUT_LOOK_M, minOf(turns.getOrNull(i - 1)?.to ?: 0.0, said.from - ROUNDABOUT_NEAR_M), 0.0)
    val on = minOf(said.to + ROUNDABOUT_LOOK_M, maxOf(turns.getOrNull(i + 1)?.from ?: Double.MAX_VALUE, said.to + ROUNDABOUT_NEAR_M))
    val start = pointAlong(road, said.from) ?: return null
    val end = pointAlong(road, said.to) ?: return null
    val before = pointAlong(road, back) ?: return null
    val after = pointAlong(road, on) ?: return null
    // A walk that ends as it leaves the roundabout goes the way it went round it.
    val (out, way) = if (metres(end.first, end.second, after.first, after.second) < 3.0) start to end else end to after
    if (metres(before.first, before.second, start.first, start.second) < 3.0 ||
        metres(out.first, out.second, way.first, way.second) < 3.0) return null
    val came = bearing(before.first, before.second, start.first, start.second)
    val goes = bearing(out.first, out.second, way.first, way.second)
    val turn = ((goes - came + 540f) % 360f) - 180f
    return when {
        kotlin.math.abs(turn) > ROUNDABOUT_BACK_DEG -> null
        turn < -ROUNDABOUT_STRAIGHT_DEG -> -1
        turn > ROUNDABOUT_STRAIGHT_DEG -> 1
        else -> 0
    }
}

// The steps that can be a part of going round a roundabout.
private val BENDS = setOf("LEFT", "RIGHT", "SLIGHTLY_LEFT", "SLIGHTLY_RIGHT", "HARD_LEFT", "HARD_RIGHT", "CONTINUE")
// How far from the roundabout such a step can still be a part of it.
private const val ROUNDABOUT_NEAR_M = 10.0
// How far the way in and the way out are read, how far a way out can bend and still be straight on, and from where it goes back.
private const val ROUNDABOUT_LOOK_M = 40.0
private const val ROUNDABOUT_STRAIGHT_DEG = 30f
private const val ROUNDABOUT_BACK_DEG = 150f

// The walk's next turn from where the rider is on it (fix), with the metres to it; from its start without a fix. Null
// past its last turn, or for a walk without turns. A turn counts as ahead until 5 m past it, a roundabout until 5 m past
// the way out of it.
internal fun nextTurn(walk: Transit.Leg, fix: Fix?): Pair<Transit.Turn, Double>? {
    if (walk.shape.size < 2) return null
    val turns = saidTurns(walk)
    if (turns.isEmpty()) return null
    val at = fix?.let { alongPath(it.lat, it.lon, walk.shape) } ?: 0.0
    return turns.firstOrNull { it.to - at > -5.0 }?.let { it.turn to it.from - at }
}
