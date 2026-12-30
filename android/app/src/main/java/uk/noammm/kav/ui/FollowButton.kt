package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.BusAt
import uk.noammm.kav.KavModel
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.OnBoard
import uk.noammm.kav.follows
import uk.noammm.kav.stopFollowing

// Has Kav follow a bus from its stop, with no trip planned (FollowBus.kt), and stops that at a second tap. A trip under
// way is ended for it only once the rider says so; another followed bus just gives way.
@Composable
internal fun FollowButton(model: KavModel, net: Net, bus: BusAt) {
    val ask = askBeforeStart(model, follow = true)
    val on = follows(model.activeJourney?.trip, net, bus)
    val rail = modeOf(net.rType[net.tripRoute[net.tripOf(bus.st)]]).let { it == Mode.TRAIN || it == Mode.TRAM || it == Mode.SUBWAY }
    // Followed with Kav's notifications off, nothing would tell the rider when to be at the stop. Looked at a moment after
    // Android's own question about them, which the first bus followed brings up, has closed.
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var silent by remember { mutableStateOf(false) }
    LaunchedEffect(on, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (on) delay(1_000)
            silent = on && !NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        }
    }
    Column {
        KavButton(
            when {
                on -> stopFollowing()
                rail -> T("Follow this train", "מעקב אחרי הרכבת")
                else -> T("Follow this bus", "מעקב אחרי האוטובוס")
            },
            {
                if (on) model.activeJourney = null
                else ask(null) {
                    val built = OnBoard.follow(net, bus.st, bus.dep, bus.live, System.currentTimeMillis() / 1000)
                    model.journeyStep = 0
                    model.activeJourney = ActiveJourney(built.trip, built.resolved, built.from, built.to)
                }
            },
            style = if (on) ButtonStyle.Primary else ButtonStyle.Secondary,
        )
        AnimatedVisibility(silent, enter = problemIn, exit = problemOut) {
            Text(T("Kav's notifications are off, so it can't tell you when to be at the stop.", "ההתראות של Kav כבויות, אז היא לא תוכל להגיד לכם מתי להיות בתחנה."),
                style = K.type.subhead, color = K.problem, modifier = Modifier.padding(top = K.gap2))
        }
    }
}
