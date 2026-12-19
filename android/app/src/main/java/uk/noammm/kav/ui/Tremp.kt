package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Traffic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uk.noammm.kav.Prefs
import uk.noammm.kav.data.GoogleRoads
import uk.noammm.kav.data.Transit
import java.util.Date
import kotlin.math.roundToInt

// A tremp: a ride the rider already has for part of the way, with a driver going somewhere of their own. Kav's planner
// says where to get off it and how to go on from there (KavPlan.tremp()). Its routes start with a leg of its own
// (Transit.LegKind.TREMP) and are followed as any trip is; the car has no live position but the rider's phone.

// The tremp of the search on screen: where the driver is going, how many minutes longer they may take (0, they stay on
// their way), and the road the rider picked, by its name; "" for the fastest.
internal data class TrempAsk(val to: Transit.Place, val detourMin: Int, val road: String = "")

// One being set up: as it was, or with the detour as it was last set.
internal class TrempDraft(ctx: android.content.Context, was: TrempAsk?) {
    var to by mutableStateOf(was?.to)
    var detours by mutableStateOf(was?.let { it.detourMin > 0 } ?: Prefs.trempDetour(ctx))
    var most by mutableIntStateOf(was?.detourMin?.takeIf { it > 0 } ?: Prefs.trempDetourMin(ctx))
    var road by mutableStateOf(was?.road.orEmpty())
}

// -- Where and when the rider gets off ----------------------------------------------------------------------------------

// The place the rider gets off at: the stop there, or the one the place is named by, else the trip's own destination.
internal fun trempPlace(leg: Transit.Leg, r: Transit.Resolved, toLabel: String): String =
    r.stop(leg.toStop)?.shown() ?: leg.tremp?.let { r.stop(it.near) }?.shown() ?: toLabel

// The rider stays in the car until the driver's own destination.
internal fun trempToEnd(leg: Transit.Leg): Boolean {
    val t = leg.tremp ?: return false
    val off = leg.shape.lastOrNull() ?: return false
    return t.driverTo.isNotBlank() && metres(off.first, off.second, t.driverLat, t.driverLon) < TO_END_M
}

private const val TO_END_M = 150.0

// "Get off at <place>", or "Stay until <place>" when that is as far as the driver goes.
internal fun trempOffWords(leg: Transit.Leg, r: Transit.Resolved, toLabel: String): String =
    if (trempToEnd(leg)) T("Stay until ${leg.tremp!!.driverTo}", "להישאר עד ${leg.tremp.driverTo}")
    else trempPlace(leg, r, toLabel).let { T("Get off at $it", "ירידה ב${hePlace(it)}") }

// A place's name after a Hebrew prefix: one that starts with a number takes a hyphen.
internal fun hePlace(name: String): String = if (name.firstOrNull()?.isDigit() == true) "-$name" else name

// How long the drive takes from metres along its road to its end, as it was planned (Tremp.at).
internal fun trempPlanned(leg: Transit.Leg, along: Double): Double {
    val whole = (leg.arr - leg.dep).coerceAtLeast(0).toDouble()
    val length = pathLength(leg.shape)
    if (length <= 0.0) return whole
    val share = (along / length).coerceIn(0.0, 1.0)
    val marks = leg.tremp?.at.orEmpty()
    val end = marks.lastOrNull()?.first ?: 0
    if (marks.size < 2 || end <= 0) return whole * (1 - share)
    val at = share * end
    for ((a, b) in marks.zipWithNext()) if (at <= b.first) {
        val part = if (b.first > a.first) (at - a.first) / (b.first - a.first) else 1.0
        return (whole - (a.second + part * (b.second - a.second))).coerceAtLeast(0.0)
    }
    return 0.0
}

// On the tremp's road, by a fix as good as any the trip goes by.
private fun onRoad(leg: Transit.Leg, fix: Fix): Boolean =
    leg.shape.size >= 2 && distanceToPath(fix.lat, fix.lon, leg.shape) < TREMP_ROAD_M + fix.slack

private const val TREMP_ROAD_M = 200.0

internal fun trempAlong(leg: Transit.Leg, fix: Fix): Double = WalkAlong.of(leg.shape, leg.dep, fix)

// Seconds until the rider gets off: by where the phone is on the road, at the drive's planned pace or the one Google's
// traffic has for what is left (TrempTraffic); with no such fix, by the plan's time.
internal fun trempLeft(leg: Transit.Leg, fix: Fix?, now: Long): Long {
    val live = fix?.takeIf { it.isFresh(now) && onRoad(leg, it) } ?: return (leg.arr - now).coerceAtLeast(0)
    return (trempPlanned(leg, trempAlong(leg, live)) * TrempTraffic.pace(leg)).toLong()
}

internal fun trempOffAt(leg: Transit.Leg, fix: Fix?, now: Long): Long = now + trempLeft(leg, fix, now)

// How much longer or shorter than planned the rest of the drive takes with the traffic now, where the rider let Google
// say it: asked again every few minutes on the way, between where the phone is and where the rider gets off.
internal object TrempTraffic {
    private const val EVERY_S = 5 * 60L
    private const val LEAST_S = 4 * 60L
    @Volatile private var held: Triple<Transit.Leg, Double, Long>? = null

    fun pace(leg: Transit.Leg): Double = held?.takeIf { it.first == leg }?.second ?: 1.0

    fun due(leg: Transit.Leg, fix: Fix?, now: Long): Boolean =
        GoogleRoads.enabled && fix != null && fix.isFresh(now) && onRoad(leg, fix) && now - (held?.takeIf { it.first == leg }?.third ?: leg.dep) >= EVERY_S &&
            trempPlanned(leg, trempAlong(leg, fix)) > LEAST_S

    // Network: call it off the main thread.
    suspend fun ask(leg: Transit.Leg, fix: Fix, now: Long) {
        val along = trempAlong(leg, fix)
        val left = pathLength(leg.shape) - along
        val planned = trempPlanned(leg, along)
        val kept = pace(leg)
        held = Triple(leg, kept, now)
        val end = leg.shape.lastOrNull() ?: return
        // Only of the road the driver is on: one about as long as what is left of it.
        val road = runCatching { GoogleRoads.of(fix.lat to fix.lon, end) }.getOrNull()
            ?.filter { it.metres > 0 && kotlin.math.abs(it.metres - left) < left * .15 + 500 }?.minByOrNull { kotlin.math.abs(it.metres - left) } ?: return
        held = Triple(leg, (road.seconds / planned).coerceIn(.5, 4.0), now)
    }
}

// -- The search ---------------------------------------------------------------------------------------------------------

// The car as Kav's icons have it, for the trip notification, which is drawn without a composition.
internal fun DrawScope.drawCar(tint: Color) {
    val icon = Icons.Rounded.DirectionsCar
    scale(size.width / icon.viewportWidth, size.height / icon.viewportHeight, androidx.compose.ui.geometry.Offset.Zero) {
        for (n in icon.root) if (n is VectorPath) drawPath(n.pathData.toPath(Path()), tint)
    }
}

@Composable
internal fun CarGlyph(tint: Color = Ink.muted, size: Dp = 18.dp) =
    Icon(Icons.Rounded.DirectionsCar, contentDescription = null, tint = tint, modifier = Modifier.size(size))

// The results' round button under the swap button: filled in the accent while the trip has a tremp.
@Composable
internal fun TrempButton(on: Boolean, onClick: () -> Unit) {
    val label = T("I have a tremp", "יש לי טרמפ")
    if (!on) return KavIconButton(Icons.Rounded.DirectionsCar, label, onClick, floating = true, tint = K.text)
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(K.accent)
            .semantics { contentDescription = label; stateDescription = T("On", "פועל") }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.DirectionsCar, contentDescription = null, tint = K.onAccent, modifier = Modifier.size(22.dp)) }
}

// The tremp the routes are for, under the search's chips: where the driver is going and whether they may make a detour.
// Tapped, it opens the tremp to change it; its X takes it away, once confirmed.
@Composable
internal fun TrempLine(tremp: TrempAsk, onEdit: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    var asking by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().clip(K.capsule).background(K.fill).clickable(role = Role.Button, onClickLabel = T("Change", "שינוי"), onClick = onEdit)
            .padding(start = K.gap4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(K.gap2),
    ) {
        CarGlyph(K.accentInk)
        val detour = if (tremp.detourMin > 0) T("detour up to ${durMinutes(tremp.detourMin)}", "עיקוף של עד ${durMinutes(tremp.detourMin)}")
            else T("no detour", "בלי עיקוף")
        Text(
            T("Tremp to ${tremp.to.name} · $detour", "טרמפ ל${hePlace(tremp.to.name)} · $detour"),
            style = K.type.subhead, color = K.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = K.gap3),
        )
        val remove = T("Remove tremp", "הסרת הטרמפ")
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { asking = true }.semantics { contentDescription = remove },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Close, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(18.dp)) }
    }
    if (asking) RemoveTremp({ asking = false }) { asking = false; onRemove() }
}

// Asked before a tremp is taken away, however it is, so a stray touch doesn't lose it.
@Composable
private fun RemoveTremp(onKeep: () -> Unit, onRemove: () -> Unit) = TrempDialog(
    T("Remove the tremp?", "להסיר את הטרמפ?"),
    T("Kav will look for routes without it.", "Kav תחפש מסלולים בלי הטרמפ."),
    T("Keep it", "להשאיר"), T("Remove", "הסרה"), onKeep, onRemove,
)

// Two choices in a dialog, as End trip's is.
@Composable
private fun TrempDialog(title: String, text: String, no: String, yes: String, onNo: () -> Unit, onYes: () -> Unit) =
    StartDialog(onDismissRequest = onNo) {
        Column(Modifier.fillMaxWidth().panel(K.rCard, solid = true).padding(K.gap5), verticalArrangement = Arrangement.spacedBy(K.gap4)) {
            Text(title, style = K.type.title)
            Text(text, style = K.type.subhead)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
                KavButton(no, onNo, Modifier.weight(1f).heightIn(min = 52.dp), style = ButtonStyle.Secondary)
                KavButton(yes, onYes, Modifier.weight(1f).heightIn(min = 52.dp))
            }
        }
    }

// A better way with a small detour, said above the routes when the driver is to make none: tapped, it joins them.
@Composable
internal fun TrempBetter(onShow: () -> Unit, modifier: Modifier = Modifier) =
    TrempSaid(T("Found a better route with a detour under 5 min", "נמצא מסלול טוב יותר עם עיקוף של פחות מ-5 דק׳"), onShow, modifier) {
        CarGlyph(K.accentInk, 20.dp)
    }

// Public transport all the way gets there much sooner, or leaves much later (leaves): tapped, the tremp is taken away,
// once confirmed.
@Composable
internal fun TrempWithout(time: Long, leaves: Boolean, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    var asking by remember { mutableStateOf(false) }
    val at = clockFormat().format(Date(time * 1000))
    val said = if (leaves) T("You can leave later without the tremp: at $at", "בלי הטרמפ אפשר לצאת מאוחר יותר: ב-$at")
        else T("Faster without the tremp: arrives $at", "מהר יותר בלי הטרמפ: הגעה ב-$at")
    TrempSaid(said, { asking = true }, modifier) {
        ModeGlyph(Mode.BUS, K.accentInk, 20.dp)
    }
    if (asking) RemoveTremp({ asking = false }) { asking = false; onRemove() }
}

@Composable
private fun TrempSaid(text: String, onClick: () -> Unit, modifier: Modifier, glyph: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().panel(K.rCard).clickable(role = Role.Button, onClick = onClick).padding(K.gap4),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        glyph()
        Text(text, style = K.type.body, modifier = Modifier.weight(1f))
        Chevron(K.textTertiary, 14.dp)
    }
}

// Where the search's trip ends, which names the place to get off at when it's the destination itself.
internal val LocalTripEnd = compositionLocalOf { "" }

// What a tremp's route card says in place of its departures: where to get off, how long the next ride leaves after the
// rider gets there, what it costs the driver and the trip, and what to know before taking it.
@Composable
internal fun TrempLines(trip: Transit.Itinerary, r: Transit.Resolved) {
    val leg = trip.tremp ?: return
    val tremp = leg.tremp ?: return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (tremp.leaveBy) clockFormat().format(Date(trip.dep * 1000)).let { at ->
            Text(T("The tremp must leave by $at", "הטרמפ צריך לצאת עד $at"), style = K.type.body)
        }
        Text(trempOffWords(leg, r, LocalTripEnd.current), style = K.type.body)
        val price = Shown.fareProfile.price(trip)
        trempNext(trip, r)?.let { Text(it, style = K.type.subhead) }
        val facts = listOfNotNull(
            tremp.detour.takeIf { it > 0 }?.let { trempDetour(it) },
            if (price >= 0) "%s%.2f".format(java.util.Locale.US, trip.currency, price / 100.0) else null,
        )
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = K.type.subhead)
        if (tremp.last) Text(trempLast(trip, r), style = K.type.subhead, color = K.problem)
    }
}

internal fun trempDetour(seconds: Int): String =
    maxOf(1, (seconds / 60.0).roundToInt()).let { T("$it min detour", "עיקוף של $it דק׳") }

// "Bus leaves 7 min after you get there", by its live time where it has one; null with no ride to take.
internal fun trempNext(trip: Transit.Itinerary, r: Transit.Resolved): String? {
    val i = trip.legs.indexOfFirst { it.kind == Transit.LegKind.RIDE }
    val ride = trip.legs.getOrNull(i) ?: return null
    val there = trip.legs.take(i).lastOrNull { it.kind != Transit.LegKind.WAIT }?.arr ?: return null
    val leaves = r.arrival(ride)?.rtUtc?.takeIf { it > 0 } ?: ride.dep
    val m = ((leaves - there) / 60).coerceAtLeast(0)
    return when (legMode(ride, r)) {
        Mode.TRAIN -> T("Train leaves $m min after you get there", "הרכבת יוצאת $m דק׳ אחרי שמגיעים")
        Mode.BUS -> T("Bus leaves $m min after you get there", "האוטובוס יוצא $m דק׳ אחרי שמגיעים")
        Mode.TRAM, Mode.SUBWAY -> T("Light rail leaves $m min after you get there", "הרכבת הקלה יוצאת $m דק׳ אחרי שמגיעים")
        else -> T("Your ride leaves $m min after you get there", "היציאה $m דק׳ אחרי שמגיעים")
    }
}

private fun trempLast(trip: Transit.Itinerary, r: Transit.Resolved): String =
    when (trip.rides.firstOrNull()?.let { legMode(it, r) }) {
        Mode.TRAIN -> T("This is the last train from there", "זו הרכבת האחרונה משם")
        Mode.BUS -> T("This is the last bus from there", "זה האוטובוס האחרון משם")
        else -> T("This is the last ride from there", "זו הנסיעה האחרונה משם")
    }

// Setting a tremp up: where the driver is going (onPlace opens Kav's place search, and the sheet comes back with it),
// the road they take where Google's traffic is on, and whether they can make a detour, and how long.
@Composable
internal fun TrempSheet(
    from: Pair<Double, Double>?, draft: TrempDraft, removable: Boolean, onPlace: () -> Unit, onShow: (TrempAsk) -> Unit,
    onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val to = draft.to
    var roads by remember { mutableStateOf<List<GoogleRoads.Road>>(emptyList()) }
    var offering by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(from, to, GoogleRoads.enabled) {
        roads = emptyList()
        if (to == null) return@LaunchedEffect
        // Offered once, when it first has a use.
        if (!GoogleRoads.enabled) { offering = !Prefs.trempTrafficAsked(ctx); return@LaunchedEffect }
        if (from != null) roads = withContext(Dispatchers.IO) { runCatching { GoogleRoads.of(from, to.lat to to.lon) }.getOrDefault(emptyList()) }
            .distinctBy { it.name }
    }
    BottomSheet(onDismiss, scrolls = true) { close ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(K.gap4)) {
            SheetHeader(T("I have a tremp", "יש לי טרמפ"), { close(onDismiss) })
            ListGroup {
                row {
                    ListRow(
                        to?.name ?: T("Where is the driver going?", "לאן הטרמפ נוסע?"),
                        subtitle = if (to != null) T("Where is the driver going?", "לאן הטרמפ נוסע?") else null,
                        titleColor = if (to == null) K.textSecondary else K.text, titleMaxLines = 2,
                        leading = { CarGlyph(K.textSecondary, 20.dp) }, onClick = onPlace,
                    )
                }
            }
            TrempOpens(roads.size > 1) {
                Column {
                    Text(T("Which road?", "באיזו דרך?"), style = K.type.header, modifier = Modifier.padding(start = K.gap4, bottom = K.gap2))
                    val picked = roads.indexOfFirst { it.name == draft.road }.coerceAtLeast(0)
                    ListGroup {
                        roads.forEachIndexed { i, it ->
                            row {
                                ListRow(
                                    it.name, value = durMinutes((it.seconds / 60.0).roundToInt()), titleMaxLines = 2,
                                    subtitle = if (i == 0) T("Fastest", "הכי מהר") else null, chevron = false, onClick = { draft.road = it.name },
                                    trailing = if (i == picked) ({ Icon(Icons.Rounded.Check, null, tint = K.accentInk, modifier = Modifier.size(20.dp)) }) else null,
                                )
                            }
                        }
                    }
                }
            }
            ListGroup {
                row { SwitchRow(T("The driver can make a detour", "הנהג יכול לעשות עיקוף"), draft.detours) { draft.detours = it } }
                if (draft.detours) row {
                    ListRow(T("Up to", "עד"), trailing = {
                        ExtStepper(draft.most.toDouble(), DETOUR_LEAST, DETOUR_MOST, DETOUR_STEP, T("min", "דק׳")) { draft.most = it.roundToInt() }
                    })
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                KavButton(T("Show where to get off", "איפה כדאי לרדת"), {
                    if (to != null) close {
                        Prefs.setTrempDetour(ctx, draft.detours, draft.most)
                        onShow(TrempAsk(to, if (draft.detours) draft.most else 0, draft.road))
                    }
                }, Modifier.fillMaxWidth(), wide = true, enabled = to != null)
                if (removable) KavButton(T("Remove tremp", "הסרת הטרמפ"), { removing = true }, Modifier.fillMaxWidth(), style = ButtonStyle.Plain)
            }
        }
        if (removing) RemoveTremp({ removing = false }) { removing = false; close(onRemove) }
    }
    if (offering) TrempDialog(
        T("Use live traffic?", "להשתמש בעומסי תנועה בזמן אמת?"),
        T("Google will see where the drive starts and ends, where you are on the way, and your IP address.", "Google תראה מאיפה ולאן נוסעים, איפה אתם בדרך, ואת כתובת הIP שלכם."),
        T("Not now", "לא עכשיו"), T("Turn on", "הפעלה"),
        { offering = false; Prefs.setTrempTrafficAsked(ctx) },
    ) { offering = false; Prefs.setTrempTraffic(ctx, true) }
}

private const val DETOUR_LEAST = 5.0
private const val DETOUR_MOST = 30.0
private const val DETOUR_STEP = 5.0

@Composable
private fun TrempOpens(open: Boolean, content: @Composable () -> Unit) = AnimatedVisibility(
    open,
    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 500f), expandFrom = Alignment.Top) + fadeIn(tween(200, delayMillis = 60)),
    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 500f), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
) { content() }

// Settings, Privacy: whether Google is asked how long a tremp's drive takes with the traffic.
@Composable
internal fun TrempTrafficChoice() {
    val ctx = LocalContext.current
    InfoHeader(T("Traffic for tremps", "עומסי תנועה לטרמפים"), if (GoogleRoads.enabled) T(
        "How long the driver's roads take now, from Google Maps. Google sees where the drive starts and ends, where you are on the way, and your IP address.",
        "כמה זמן לוקחות הדרכים של הנהג עכשיו, לפי Google Maps. Google רואה מאיפה ולאן נוסעים, איפה אתם בדרך, ואת כתובת הIP שלכם.",
    ) else T(
        "Kav estimates the drive by itself, without traffic, and leaves more time before the next ride.",
        "Kav מעריכה לבד את זמן הנסיעה, בלי עומסי תנועה, ומשאירה יותר זמן לפני הנסיעה הבאה.",
    ))
    KavSegmented(listOf("Google", T("Off", "כבוי")), if (GoogleRoads.enabled) 0 else 1, { Prefs.setTrempTraffic(ctx, it == 0) })
}

// -- The trip under way -------------------------------------------------------------------------------------------------

// The tremp's row on a trip's page, between where it starts and where the rider gets off.
@Composable
internal fun TrempRow(leg: Transit.Leg) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap2)) {
        CarGlyph(K.textSecondary)
        val detour = leg.tremp?.detour?.takeIf { it > 0 }?.let(::trempDetour)
        Text(listOfNotNull(T("Ride in the tremp", "נסיעה בטרמפ"), durMinutes(leg.minutes), detour).joinToString(" · "), style = K.type.subhead)
    }
}
