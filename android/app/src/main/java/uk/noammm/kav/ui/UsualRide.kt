package uk.noammm.kav.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.UsualRides
import kotlin.concurrent.thread

// The bell that has Kav watch a ride the rider often takes (UsualRides). The first time it says what it does, and asks to
// post notifications where Kav may not.
@Composable
internal fun UsualRideBell(journey: ActiveJourney) {
    val ctx = LocalContext.current
    val ride = UsualRides.of(ctx, journey)
    var asking by remember { mutableStateOf(false) }
    // Refused twice, Android asks no more: its settings instead, as for a saved trip's reminder.
    var explainedBefore by remember { mutableStateOf(false) }
    // Off the main thread: a route is long to write.
    fun watch() { thread { UsualRides.add(ctx, journey) } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) watch() else if (!explainedBefore && !explains(ctx)) openNotificationSettings(ctx)
    }
    Bell(
        ride != null,
        if (ride == null) T("Watch the ride to ${journey.toLabel}", "מעקב אחרי הנסיעה אל ${journey.toLabel}")
        else T("Stop watching the ride to ${journey.toLabel}", "הפסקת המעקב אחרי הנסיעה אל ${journey.toLabel}"),
    ) {
        if (ride != null) thread { UsualRides.remove(ctx, ride.id) }
        else if (!UsualRides.explained(ctx) || !UsualRides.allowed(ctx)) asking = true
        else watch()
    }
    if (asking) AskPopup(
        T("Watch this ride?", "לעקוב אחרי הנסיעה?"),
        T("Kav checks it before you usually leave, and tells you only if something is wrong.",
            "‏Kav תבדוק אותה לפני השעה שבה אתם יוצאים בדרך כלל, ותודיע רק אם משהו השתבש."),
        T("Turn on", "הפעלה"), {
            asking = false
            UsualRides.setExplained(ctx)
            if (UsualRides.allowed(ctx)) watch()
            else if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                explainedBefore = explains(ctx)
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else openNotificationSettings(ctx)
        },
        T("Not now", "לא עכשיו"), { asking = false },
    )
}

// The rides Kav watches, with their days and hours, in Settings under what they come from; nothing without one.
@Composable
internal fun WatchedRides() {
    val ctx = LocalContext.current
    val rides = UsualRides.all(ctx)
    // The last one stays through its way out.
    var shown by remember { mutableStateOf(rides) }
    SideEffect { if (rides.isNotEmpty()) shown = rides }
    Unfolding(rides.isNotEmpty()) {
        Column {
            SectionHeader(T("Watched rides", "נסיעות במעקב"))
            ListGroup(Modifier.animateContentSize(spring(dampingRatio = 1f, stiffness = 500f))) {
                rides.ifEmpty { shown }.forEach { r ->
                    row {
                        ListRow(
                            r.journey.toLabel, subtitle = watchedLine(r), subtitleMaxLines = Int.MAX_VALUE, titleMaxLines = Int.MAX_VALUE,
                            trailing = {
                                KavIconButton(
                                    Icons.Rounded.DeleteOutline, T("Stop watching the ride to ${r.journey.toLabel}", "הפסקת המעקב אחרי הנסיעה אל ${r.journey.toLabel}"),
                                    { thread { UsualRides.remove(ctx, r.id) } }, size = 40.dp,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

// "Line 42 · Sun-Thu · about 07:50", or the earliest and the latest of hours that differ.
internal fun watchedLine(r: UsualRides.Ride): String {
    val plan = leavePlan(r.journey.trip)
    val line = plan?.let { p ->
        val type = rideType(p.ride, r.journey.resolved)
        val numbers = rideNumbers(p.ride, r.journey.resolved).map { T.iso(it) }
        if (modeOf(type) == Mode.TRAIN || numbers.isEmpty()) typeName(type) else lineDescription(type, orList(numbers))
    }
    // To five minutes: the middle of past searches is no closer than that.
    val times = r.days.values.map { (it + 2) / 5 * 5 }
    val from = times.min(); val to = times.max()
    val hours = if (from == to) hhmm(from * 60).let { T("about $it", "בערך ב-$it") } else T.ltr("${hhmm(from * 60)}-${hhmm(to * 60)}")
    return listOfNotNull(line, daysSaid(r.days.keys.sorted()), hours).joinToString(" · ")
}
