package uk.noammm.kav.ui

import androidx.compose.runtime.Composable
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
}
