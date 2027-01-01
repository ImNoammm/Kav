package uk.noammm.kav.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ShareLocation
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import uk.noammm.kav.ext.Slots
import uk.noammm.kav.ActiveJourney
import uk.noammm.kav.KavModel
import uk.noammm.kav.LiveShare
import uk.noammm.kav.Prefs
import uk.noammm.kav.RecentTrip
import uk.noammm.kav.TicketStore
import uk.noammm.kav.endsFirst
import uk.noammm.kav.followTitle
import uk.noammm.kav.followsBus
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.SavedTrips
import java.util.Date
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat

@Composable
internal fun HomeScreen(
    model: KavModel,
    // Where its list is: kept outside, or Home came back at its top from every page opened over it.
    listState: androidx.compose.foundation.lazy.LazyListState,
    recentTrips: List<RecentTrip>,
    onSearch: () -> Unit,
    onFavourite: (Transit.Place) -> Unit,
    onSetFavourite: (Favourite) -> Unit,
    onTrip: (RecentTrip) -> Unit,
    onSavedTrip: (SavedTrips.Entry) -> Unit,
    // pulled: by the handle over the cards, which Home fades from.
    onResume: (pulled: Boolean) -> Unit,
    onLatest: (ActiveJourney) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val favourites = model.favourites
    var editing by remember { mutableStateOf<Favourite?>(null) }
    var creating by remember { mutableStateOf(false) }
    var allTrips by remember { mutableStateOf(false) }
    var allSaved by remember { mutableStateOf(false) }
    val savedTrips = model.savedTrips
    // Kept here too, so one removed leaves its page and Home at once.
    var recents by remember(recentTrips) { mutableStateOf(recentTrips) }
    var reminderFor by remember { mutableStateOf<SavedTrips.Entry?>(null) }
    var sharingLive by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(allTrips || allSaved) { allTrips = false; allSaved = false }
    // Home's icon closes these pages, as the other tabs' icons close theirs.
    TopOnTap(model, uk.noammm.kav.Tab.Directions) { allTrips = false; allSaved = false }
    TabPage(model, uk.noammm.kav.Tab.Directions, allTrips || allSaved)
    val pages = androidx.compose.animation.core.updateTransition(allTrips to allSaved, "recentTrips")
    val up = statusBarHeight()
    pages.AnimatedContent(
        Modifier.behindStatusBar().fillMaxSize().noTaps { pages.currentState != pages.targetState },
        transitionSpec = { if (targetState.first || targetState.second) forward() else backward() },
    ) { (history, savedPage) -> PageRoom(history || savedPage) page@{
    if (savedPage) {
        // In the rider's own order, each row with its bell. A row opens its trip; Edit gives each row its X and, as the
        // saved stops have, a handle to move it by, so a trip is never removed by a tap that missed its row. Back ends
        // editing first.
        var arranging by remember { mutableStateOf(false) }
        androidx.activity.compose.BackHandler(arranging) { arranging = false }
        val arrange = rememberArranging(savedTrips.map { it.id }) { model.orderSavedTrips(ctx, it) }
        val rows = arrange.order.mapNotNull { id -> savedTrips.firstOrNull { it.id == id } }
        // The last one removed leaves nothing to list.
        LaunchedEffect(savedTrips.isEmpty()) { if (savedTrips.isEmpty()) allSaved = false }
        Column(Modifier.fillMaxSize().background(K.bg).padding(top = up)) {
            ScreenHeader(T("Saved trips", "נסיעות שמורות"), back = { allSaved = false }) {
                ChangingText(if (arranging) T("Done", "סיום") else T("Edit", "עריכה")) {
                    Text(it, style = K.type.caption, color = K.accentInk,
                        modifier = Modifier.clip(K.capsule).clickable(role = Role.Button) { arranging = !arranging }
                            .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = K.gap2))
                }
            }
            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = K.gap4, end = K.gap4, top = K.gap2, bottom = K.gap6 + LocalBottomBarInset.current)) {
                items(rows.size, key = { rows[it].id }) { index ->
                    val entry = rows[index]
                    val lift = arrange.lift(entry.id)
                    Box(listMotion(quick = true, glide = arrange.held != entry.id).arranged(arrange, entry.id, lift)) {
                        SavedTripRow(
                            entry, Modifier.groupItem(first = index == 0, last = index == rows.lastIndex, inset = RECENT_INSET)
                                .background(K.surfaceRaised.copy(alpha = lift)),
                            onClick = if (arranging) null else ({ allSaved = false; onSavedTrip(entry) }),
                        ) {
                            // The bell and what edits the row fade into each other as the words ease over for them.
                            androidx.compose.animation.AnimatedContent(
                                arranging, Modifier.overlapsHeight(), transitionSpec = { inPlace() }, contentAlignment = Alignment.CenterEnd, label = "savedTripEnd",
                            ) { editing ->
                                if (editing) Row(horizontalArrangement = Arrangement.spacedBy(K.gap3)) {
                                    Icon(Icons.Rounded.Close, contentDescription = T("Remove ${entry.journey.toLabel}", "הסרת ${entry.journey.toLabel}"), tint = K.textTertiary,
                                        modifier = Modifier.size(48.dp).clip(CircleShape)
                                            .clickable(role = Role.Button) { model.removeSavedTrip(ctx, entry.id) }.padding(12.dp))
                                    if (rows.size > 1) ArrangeHandle(arrange, entry.id, entry.journey.toLabel)
                                } else SavedTripBell(entry) { reminderFor = entry }
                            }
                        }
                    }
                }
            }
        }
        return@page
    }
    if (history) {
        // Edit gives each row its X, as the saved trips' page does; back ends editing first.
        var removing by remember { mutableStateOf(false) }
        androidx.activity.compose.BackHandler(removing) { removing = false }
        LaunchedEffect(recents.isEmpty()) { if (recents.isEmpty()) allTrips = false }
        Column(Modifier.fillMaxSize().background(K.bg).padding(top = up)) {
            ScreenHeader(T("Recent trips", "נסיעות אחרונות"), back = { allTrips = false }) {
                ChangingText(if (removing) T("Done", "סיום") else T("Edit", "עריכה")) {
                    Text(it, style = K.type.caption, color = K.accentInk,
                        modifier = Modifier.clip(K.capsule).clickable(role = Role.Button) { removing = !removing }
                            .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = K.gap2))
                }
            }
            val keys = remember(recents) { uniqueKeys(recents.map(Prefs::tripKey)) }
            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = K.gap4, end = K.gap4, top = K.gap2, bottom = K.gap6 + LocalBottomBarInset.current)) {
                items(recents.size, key = { keys[it] }) { index ->
                    val trip = recents[index]
                    Box(listMotion(quick = true).groupItem(first = index == 0, last = index == recents.lastIndex, inset = RECENT_INSET)) {
                        // The X takes no height of its own: a row that grew for it had the page showing between the rows as they
                        // closed up again.
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { RecentTripRow(trip, onClick = if (removing) null else ({ allTrips = false; onTrip(trip) })) }
                            AnimatedVisibility(
                                removing, Modifier.overlapsHeight(),
                                enter = fadeIn(tween(200, delayMillis = 60)) + expandHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                                exit = fadeOut(tween(120)) + shrinkHorizontally(spring(dampingRatio = 1f, stiffness = 500f)),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = T("Remove ${trip.to.name}", "הסרת ${trip.to.name}"), tint = K.textTertiary,
                                    modifier = Modifier.padding(end = K.gap1).size(48.dp).clip(CircleShape)
                                        .clickable(role = Role.Button) { Prefs.forgetTrip(ctx, trip); recents = recents - trip }.padding(12.dp))
                            }
                        }
                    }
                }
            }
        }
        return@page
    }
    fun save(list: List<Favourite>) = model.saveFavourites(ctx, list)
    // The rider's chosen extension Home body (ExtPages.kt), null when none is chosen.
    val ext = rememberExtHome()
    val recentNames = remember(recents) {
        recents.map { it.to.name.substringBefore("/").trim() }.filter { it.isNotBlank() }.distinct().take(2)
    }
    // The map at the top (MapPicture.kt), the glass of the places' tiles over it, and paying under Settings, which stays as
    // the list scrolls (Noam, 24 Dec 2026).
    // The old Home (before 5.2's map), switched in Settings > Look (OldHome).
    remember { OldHome.load(ctx); HomeOrder.load(ctx) }
    val mapShown = ext == null && !OldHome.on && HomeMap.shown(ctx, model.here)
    // It goes on up behind the status bar, as Live's does, but not under a skin's topBar, which has that place.
    val raised = mapShown && K.skin?.get("topBar") == null
    val above = if (raised) up else 0.dp
    val mapLiquid = rememberLiquidBackdrop()
    val payButton = !OldHome.on && (Shown.payments || PayMode.lost.isNotEmpty() || PayMode.offer)
    // The field and the buttons at the top are the page's own glass, never the map's (MapGlass): the list scrolls the map
    // away under them, and at each change from the one to the other their color jumped and the map's was left behind.
    TopOnTap(model, uk.noammm.kav.Tab.Directions) { listState.animateScrollToItem(0) }
    val pull = rememberHomePull()
    Box(Modifier.fillMaxSize().padding(top = up - above)) {
        Column(Modifier.fillMaxSize()) {
            // No title: where to is what this screen is for, so it leads, with Settings beside it.
            FloatingTop(top = {
                // On a skin's topBar, with room under the field.
                Row(
                    Modifier.fillMaxWidth().padding(top = above).topBar()
                        .padding(start = K.gap4, end = K.gap4, top = K.gap3, bottom = if (K.skin?.get("topBar") != null) K.gap3 else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(K.gap3),
                ) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 52.dp)
                            .then(K.skin?.get("field")?.let { Modifier.clip(RoundedCornerShape(K.rCard)).skin(it) } ?: Modifier.glassSurface(K.rCard))
                            .clickable(role = Role.Button, onClickLabel = T("Search destination", "חיפוש יעד"), onClick = onSearch)
                            .padding(horizontal = K.gap4),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(K.gap3),
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
                        WhereTo(recentNames, Modifier.weight(1f))
                    }
                    SettingsButton(model.update != null && Shown.updatePrompts) {
                        if (!uk.noammm.kav.ext.Actions.take(null, "settings.open") { org.json.JSONObject() }) model.settingsOpen = true
                    }
                }
                // Under Settings, taking no room from the list under the top.
                if (payButton) Box(
                    Modifier.fillMaxWidth().padding(end = K.gap4)
                        .layout { m, c ->
                            val p = m.measure(c.copy(minHeight = 0))
                            layout(p.width, 0) { p.place(0, K.gap3.roundToPx()) }
                        },
                    contentAlignment = Alignment.TopEnd,
                ) { PayButton() }
            }, estimate = above + K.gap3 + 52.dp, fade = if (raised) 0.dp else HOME_EDGE) { topSpace, backdrop ->
            LazyColumn(
                Modifier.fillMaxSize().then(backdrop).watchTouch(ext),
                state = listState,
                contentPadding = PaddingValues(start = K.gap4, end = K.gap4, top = topSpace + K.gap4,
                    bottom = K.gap6 + LocalBottomBarInset.current),
            ) {
                // An extension's Home body, under Kav's search, with the trip under way and the way back above it.
                val journey = model.activeJourney
                // From under the top to the places' tiles, which sit over its foot. A tap where it shows, above them, only
                // moves to the Live tab (Noam, 27 Nov 2026).
                if (mapShown) item(key = "map") {
                    HomeLiveMap(model, PaddingValues(top = topSpace, bottom = MAP_HEIGHT - MAP_WINDOW), Modifier
                        .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
                            role = Role.Button, onClickLabel = T("Open Live", "מעבר ללשונית בזמן אמת")) {
                            model.tab = uk.noammm.kav.Tab.Live
                        }
                        .layout { m, c ->
                            val side = K.gap4.roundToPx()
                            val over = (topSpace + K.gap4).roundToPx()
                            val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(c.maxWidth + 2 * side, (above + MAP_HEIGHT).roundToPx()))
                            layout(c.maxWidth, ((above + MAP_WINDOW).roundToPx() - over).coerceAtLeast(0)) { p.place(-side, -over) }
                        }
                        .glassBackdrop(mapLiquid))
                } else if (payButton) item(key = "pay-room") { Spacer(Modifier.height(48.dp)) }
                if (ext != null && ext.covers(journey != null)) {
                    extHomeItems(model, ext, journey?.let { j -> { Column { JourneyCard(model, j) { onResume(false) }; LiveLinkCard { sharingLive = true } } } })
                    return@LazyColumn
                }
                ext?.let { extHomeStrip(it) }
                // Home's cards in the rider's order (HomeOrder.kt), each extension's card a card of its own. The map
                // and the places stay on top; the old look keeps the default order.
                val homeExt = homeSlotIds()
                // Extension tickets and their ride history stay on Home after the payment extension is switched off.
                // The card only with something in it: tickets or rides.
                val showPay = Shown.payments || PayMode.lost.isNotEmpty() || PayMode.offer
                // The places stay under the map, over its foot, whatever the order of the cards.
                item(key = "favourites") { KavPart("home.places", favourites, { JSONObject() }) {
                  CompositionLocalProvider(LocalLiquidBackdrop provides if (mapShown) mapLiquid else null) {
                    FavouriteStrip(
                        favourites,
                        // A trip to a saved place goes by the name it was saved under, with where it is under that.
                        onPick = { f -> f.place?.let { onFavourite(f.named(it)) } ?: onSetFavourite(f) },
                        onAdd = { creating = true },
                        onEdit = { editing = it },
                        horizontalPadding = 0.dp,
                        onReorder = { save(it) },
                        onRemove = { f -> save(favourites.filter { it.id != f.id }) },
                        glass = mapShown,
                    )
                  }
                } }
                if (!OldHome.on) item(key = "handle") {
                    val trip = model.activeJourney
                    // Whether a card under it shows: one with nothing to say has no height.
                    val cards by remember { derivedStateOf {
                        val items = listState.layoutInfo.visibleItemsInfo
                        val at = items.indexOfFirst { it.key == "handle" }
                        at < 0 || items.drop(at + 1).any { it.size > 0 }
                    } }
                    HomeHandle(pull, cards, when {
                        trip == null -> T("Open Live", "מעבר ללשונית בזמן אמת")
                        trip.trip.followsBus -> followTitle(trip.trip, trip.resolved)
                        else -> T("Resume trip", "המשך נסיעה")
                    }, onUp = { listState.dispatchRawDelta(-it) }) {
                        if (model.activeJourney != null) onResume(true) else model.tab = uk.noammm.kav.Tab.Live
                    }
                }
                // A card's own motion, and down with the handle.
                fun androidx.compose.foundation.lazy.LazyItemScope.cardMotion() = with(pull) { listMotion().pulled() }
                fun section(id: String) {
                    when (id) {
                        // Each card comes, goes and moves with a fade and a glide: a trip starting or ending, the first recent trip.
                        HomeOrder.TRIP -> {
                            model.activeJourney?.let { journey -> item(key = "journey") {
                                KavPart("home.journey", journey, { JSONObject().put("trip", Slots.trip(journey.cutTrip(), journey.resolved)) }, ownGap = true) {
                                    Box(cardMotion().padding(top = K.gap4)) { JourneyCard(model, journey) { onResume(false) } }
                                }
                            } }
                            // With no trip too: one that ended offline, its link still to be told.
                            if (LiveShare.link != null) item(key = "live-links") { LiveLinkCard(cardMotion()) { sharingLive = true } }
                            // Where the rider is likely going now, from their past searches (RoutePredictor).
                            if (model.activeJourney == null) item(key = "predicted") {
                                PredictedTrip(model, onTrip, onLatest, cardMotion().padding(top = K.gap4))
                            }
                            if (model.activeJourney == null) item(key = "suggestions") {
                                KavPart("home.suggestions", Unit, { JSONObject() }, ownGap = true) { HomeSuggestions(model, onLatest, onTrip, cardMotion().padding(top = K.gap4)) }
                            }
                        }
                        // The bus the phone travels with, to follow (OnBus.kt).
                        HomeOrder.ON_BUS -> item(key = "on-bus") { OnBusCard(model, cardMotion()) }
                        HomeOrder.PAYMENTS -> {
                            if ((showPay || TicketStore.kept.any { it.key.startsWith("ext:") } || TicketStore.history.any { it.key.startsWith("ext:") }) &&
                                (OldHome.on || TicketStore.kept.isNotEmpty() || TicketStore.history.isNotEmpty())) item(key = "payments") {
                                KavPart("home.pay", Unit, { JSONObject() }, ownGap = true) { PayCard(cardMotion().padding(top = K.gap4), showPay) }
                            }
                        }
                        // Its caption and See all inside the card, as the suggestions card has its pages' captions. See all always, as
                        // its page is where a trip is removed.
                        HomeOrder.RECENT -> if (recents.isNotEmpty()) item(key = "recent") { KavPart("home.recent", recents, { JSONObject() }, ownGap = true) {
                            Column(cardMotion().padding(top = K.gap4).fillMaxWidth().panel(K.rCard)
                                .animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f))) {
                                Row(Modifier.fillMaxWidth()) {
                                    Text(T("Recent trips", "נסיעות אחרונות"), style = K.type.caption, color = K.textSecondary,
                                        modifier = Modifier.weight(1f).padding(start = K.gap4, end = K.gap2, top = K.gap4, bottom = K.gap1))
                                    // As tall as the caption's row, so the trips sit where the suggestions card's rows do.
                                    Text(
                                        T("See all", "הכול"), style = K.type.caption, color = K.accentInk,
                                        modifier = Modifier.clip(RoundedCornerShape(K.rTile)).clickable(role = Role.Button) { allTrips = true }
                                            .padding(start = K.gap2, end = K.gap4, top = K.gap4, bottom = K.gap1),
                                    )
                                }
                                recents.take(if (model.activeJourney != null) 2 else 3).forEachIndexed { i, trip ->
                                    if (i > 0) Separator(RECENT_INSET)
                                    RecentTripRow(trip, { onTrip(trip) })
                                }
                            }
                        } }
                        // The trips the rider kept, the first few: the page with all of them is where one is removed
                        // and they are put in order, so the card always leads to it.
                        HomeOrder.SAVED -> if (savedTrips.isNotEmpty()) item(key = "saved") {
                            val shown = if (model.activeJourney != null) 2 else 3
                            Column(cardMotion().padding(top = K.gap4).fillMaxWidth().panel(K.rCard)
                                .animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f))) {
                                Row(Modifier.fillMaxWidth()) {
                                    Text(T("Saved trips", "נסיעות שמורות"), style = K.type.caption, color = K.textSecondary,
                                        modifier = Modifier.weight(1f).padding(start = K.gap4, end = K.gap2, top = K.gap4, bottom = K.gap1))
                                    Text(
                                        T("See all", "הכול"), style = K.type.caption, color = K.accentInk,
                                        modifier = Modifier.clip(RoundedCornerShape(K.rTile)).clickable(role = Role.Button) { allSaved = true }
                                            .padding(start = K.gap2, end = K.gap4, top = K.gap4, bottom = K.gap1),
                                    )
                                }
                                savedTrips.take(shown).forEachIndexed { i, entry ->
                                    if (i > 0) Separator(RECENT_INSET)
                                    SavedTripRow(entry, onClick = { onSavedTrip(entry) }) { SavedTripBell(entry) { reminderFor = entry } }
                                }
                            }
                        }
                        else -> if (id.startsWith("ext:")) item(key = id) {
                            HomeSlot(model, id.removePrefix("ext:"), cardMotion())
                        }
                    }
                }
                for (id in if (OldHome.on) HomeOrder.defaults(homeExt) else HomeOrder.order(HomeOrder.saved, homeExt)) section(id)
            }
            if (raised) HomeTop(listState)
            }
        }
    }

    // Follow's sheet, from the on-bus card in the list above (OnBus.kt).
    OnBusSheet(model)
    if (sharingLive) {
        val trip = model.activeJourney
        LaunchedEffect(trip == null) { if (trip == null) sharingLive = false }
        if (trip != null) TripShareSheet(model, trip) { sharingLive = false }
    }
    if (creating) FavouriteEditor(
        existing = null,
        onSave = { name, icon ->
            val fresh = Favourite("f${System.currentTimeMillis()}", name, icon, null)
            save(favourites + fresh)
            creating = false
            onSetFavourite(fresh)
        },
        onRemove = null,
        onDismiss = { creating = false },
    )
    editing?.let { f ->
        FavouriteEditor(
            existing = f,
            onSave = { name, icon ->
                save(favourites.map { if (it.id == f.id) it.copy(name = name, icon = icon) else it })
                editing = null
            },
            onRemove = if (f.id == Favourite.HOME) null else { { save(favourites.filter { it.id != f.id }); editing = null } },
            onDismiss = { editing = null },
            onChangePlace = { editing = null; onSetFavourite(f) },
        )
    }
    } }
    // A saved trip's reminder, from its bell on Home's card or on the page of all saved trips.
    reminderFor?.let { SavedTripReminderSheet(it) { reminderFor = null } }
}

// Which look Home has, kept on the phone: the old one (before 5.2's map, the pay button under Settings and the pay card
// shown with nothing in it), or the new one. The default is the new.
internal object OldHome {
    var on by mutableStateOf(false)
    private var read = false
    private fun store(ctx: android.content.Context) = ctx.applicationContext.getSharedPreferences("home-look", android.content.Context.MODE_PRIVATE)
    fun load(ctx: android.content.Context) {
        if (read) return
        read = true
        on = store(ctx).getBoolean("old", false)
    }
    fun set(ctx: android.content.Context, value: Boolean) {
        on = value
        store(ctx).edit().putBoolean("old", value).apply()
    }
}

// What's up behind the status bar on Home: its map under a shade, and the page's own edge once the list has scrolled the map away.
@Composable
private fun HomeTop(list: androidx.compose.foundation.lazy.LazyListState) {
    val away by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    if (!LocalPeeked.current) {
        OnMapTop()
        DisposableEffect(away) { MapTop.scrolled = away; onDispose { MapTop.scrolled = false } }
    }
    val edge = androidx.compose.animation.core.animateFloatAsState(if (away) 1f else 0f, androidx.compose.animation.core.tween(200), label = "homeTop")
    MapShade()
    Column(Modifier.fillMaxWidth().graphicsLayer { alpha = edge.value }) {
        Spacer(Modifier.fillMaxWidth().height(statusBarHeight()).background(K.bg))
        ScrollEdge(scrolled = true, height = HOME_EDGE)
    }
}

// How far under the top what scrolls there fades out.
private val HOME_EDGE = 28.dp

// Home's map, tall from under the top, and where the places' tiles start over it.
private val MAP_HEIGHT = 300.dp
private val MAP_WINDOW = 196.dp

// The name a trip planned from the rider's own position is saved with (DirectionsOnline), in either language.
internal val SAVED_STARTS = setOf("Saved start", "נקודת ההתחלה השמורה")

// Where a recent trip is planned from again: its start, or where the rider is now for one planned from where they were,
// as its row says.
internal fun recentStart(trip: RecentTrip): Transit.Place? = trip.from?.takeUnless { it.name in SAVED_STARTS }

// A recent trip's row: its separator starts under the text, past the clock.
private val RECENT_INSET = K.gap4 + 24.dp + K.gap3

@Composable
internal fun RecentTripRow(trip: RecentTrip, onClick: (() -> Unit)?) {
    ListRow(
        trip.to.name,
        subtitle = trip.from?.name?.takeUnless { it in SAVED_STARTS }?.let { T("from $it", fromPlaceHe(it)) }
            ?: T("from Current location", "מהמיקום הנוכחי"),
        value = tripWhen(trip.at),
        leading = { Icon(Icons.Rounded.Schedule, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(24.dp)) },
        onClick = onClick,
        chevron = false,
        subtitleMaxLines = Int.MAX_VALUE, titleMaxLines = Int.MAX_VALUE,
    )
}

// A kept trip's row, a sibling of a recent trip's: where to, and under it in words the lines it takes, its start where
// that is not where the rider is (every such row would say it), and its reminder while one is on. No time: the trip is
// planned again for now when opened, and a bare time here would read as when it was kept. The place's name wraps in
// full, since two kept trips can differ only in how their names end. Each part keeps its words on one line, so a
// wrapped line breaks between parts.
@Composable
internal fun SavedTripRow(entry: SavedTrips.Entry, modifier: Modifier = Modifier, onClick: (() -> Unit)?, trailing: (@Composable () -> Unit)? = null) {
    val journey = entry.journey
    val (rule, active) = savedReminder(entry)
    ListRow(
        journey.toLabel, modifier,
        subtitle = savedTripLine(journey, rule?.takeIf { active }?.minutes),
        leading = { Icon(Icons.Rounded.Star, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(24.dp)) },
        trailing = trailing, onClick = onClick, chevron = false,
        subtitleMaxLines = Int.MAX_VALUE, titleMaxLines = Int.MAX_VALUE,
    )
}

// A kept trip's line under its name: its start where that is not where the rider is, its rides, and its reminder's minutes
// while one is on (reminder). Never empty: a trip with no ride is a walk, said with its minutes.
internal fun savedTripLine(journey: ActiveJourney, reminder: Int?): String {
    val start = journey.fromLabel.takeUnless { it in HERE || it in SAVED_STARTS }
    return listOfNotNull(
        start?.let { T("from $it", fromPlaceHe(it)) },
        ridesSaid(journey).ifBlank { null }
            ?: durMinutes(journey.trip.durationMin.coerceAtLeast(1)).let { T("Walk $it", "הליכה $it") }.replace(' ', '\u00A0'),
        reminder?.let { T("Reminder $it min before", "תזכורת ${T.heMin(it)} לפני").replace(' ', '\u00A0') },
    ).joinToString(" · ")
}

// A kept trip's rides in words, each as Kav names it, short enough for one line: a trip of one ride says every line that
// can take it ("Lines 62, 18 or 25", past three "Lines 74, 289 or 5 more"), a trip of several each ride's own line
// ("Line 55 · Line 186"). A train is "Train": its numbers are its trips', not a line riders know it by.
private fun ridesSaid(journey: ActiveJourney): String {
    val r = journey.resolved
    val rides = journey.trip.legs.filter { !it.pathway && it.kind in RIDDEN }
    return rides.joinToString(" · ") { ride ->
        if (ride.kind == Transit.LegKind.TAXI) return@joinToString T("Taxi", "מונית")
        if (ride.kind == Transit.LegKind.BIKE) return@joinToString T("Cycle", "רכיבה")
        if (ride.kind == Transit.LegKind.CAR) return@joinToString T("Car", "רכב")
        val type = rideType(ride, r)
        val all = rideNumbers(ride, r).map { T.iso(numberSaid(it)) }
        val numbers = when {
            modeOf(type) == Mode.TRAIN -> emptyList()
            rides.size > 1 -> all.take(1)
            all.size > 3 -> all.take(2) + T("${all.size - 2} more", "עוד ${all.size - 2}")
            else -> all
        }
        when {
            numbers.isEmpty() -> typeName(type)
            modeOf(type) != Mode.BUS || type == 711 -> lineDescription(type, orList(numbers))
            numbers.size == 1 -> T("Line ${numbers[0]}", "קו ${numbers[0]}")
            else -> T("Lines ${orList(numbers)}", "קווים ${orList(numbers)}")
        }.replace(' ', '\u00A0')
    }
}

private val RIDDEN = setOf(Transit.LegKind.RIDE, Transit.LegKind.TAXI, Transit.LegKind.BIKE, Transit.LegKind.CAR)

// A kept trip's reminder, and whether it is on: set, allowed and still to ring.
@Composable
private fun savedReminder(entry: SavedTrips.Entry): Pair<uk.noammm.kav.SavedTripReminders.Rule?, Boolean> {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val revision = uk.noammm.kav.SavedTripReminders.revision.intValue
    val rule = remember(entry.id, revision) { uk.noammm.kav.SavedTripReminders.rule(ctx, entry.id) }
    return rule to (rule != null && uk.noammm.kav.SavedTripReminders.allowed(ctx) &&
        uk.noammm.kav.data.SavedTripReminderTimes.on(rule.next, rule.repeat))
}

// A kept trip's bell: the bell alone, no circle around it, as the current trip's play mark, filled in the accent while
// its reminder is on. Still a full 48 to the touch, over the row's padding, so the row is as tall as a recent trip's and
// the bell ends where their times do.
@Composable
private fun SavedTripBell(entry: SavedTrips.Entry, onClick: () -> Unit) {
    val (rule, active) = savedReminder(entry)
    val label = if (rule == null) T("Set reminder for ${entry.journey.toLabel}", "הגדרת תזכורת ל${entry.journey.toLabel}")
        else T("Edit reminder for ${entry.journey.toLabel}", "עריכת תזכורת ל${entry.journey.toLabel}")
    // The minutes are the row's to say (savedTripLine), so TalkBack hears them once.
    Bell(active, label, onClick)
}

@Composable
internal fun Bell(on: Boolean, label: String, onClick: () -> Unit) {
    val mark = rememberMark(on)
    Box(
        Modifier.overlapsToMark(24.dp).size(48.dp).clip(CircleShape).semantics { contentDescription = label }
            .clickable(role = Role.Button, onClickLabel = label) { mark.tapped = true; onClick() },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(24.dp).graphicsLayer { scaleX = mark.size.value; scaleY = mark.size.value }) {
            bellGlyph(androidx.compose.ui.graphics.lerp(K.textTertiary, K.text, mark.fill.value), mark.fill.value)
        }
    }
}

// When a trip was searched, in Israel's time as every other time Kav shows, wherever the phone's clock is set to.
private fun tripWhen(at: Long): String {
    val now = java.util.Calendar.getInstance(ISRAEL)
    val then = java.util.Calendar.getInstance(ISRAEL).apply { timeInMillis = at }
    fun sameDay() = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) &&
        now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
    if (sameDay()) return clockFormat().format(Date(at))
    now.add(java.util.Calendar.DAY_OF_YEAR, -1)
    if (sameDay()) return T("Yesterday", "אתמול")
    return T.dates("d MMM").apply { timeZone = ISRAEL }.format(Date(at))
}

// The trip's live link while someone with it can see where the rider is: where to, when it's revoked, and the X that revokes
// it now. The X turns into a spinner until the server has said the link is gone, and only then does the card leave; where the
// server can't be reached the card stays and says so. The row opens the Share sheet, where the time is changed.
@Composable
private fun LiveLinkCard(modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // As it was last while the card leaves.
    var link by remember { mutableStateOf(LiveShare.link) }
    LiveShare.link?.let { link = it }
    val l = link ?: return
    val now = rememberNow(5_000) / 1000
    // Its time has come: gone here then too, without waiting for the trip's next tick.
    val over = !l.ending && l.endsAt in 1..now
    LaunchedEffect(over) { if (over) LiveShare.stop(ctx) }
    Column(modifier.padding(top = K.gap4).fillMaxWidth().panel(K.rCard)) {
        Text(T("Live location links", "קישורי מיקום חי"), style = K.type.caption, color = K.textSecondary,
            modifier = Modifier.padding(start = K.gap4, end = K.gap4, top = K.gap4, bottom = K.gap1))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .then(if (l.ending) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = T("Share trip", "שיתוף נסיעה"), onClick = onOpen))
                .padding(start = K.gap4, end = K.gap1, top = K.gap3, bottom = K.gap3),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
        ) {
            Icon(Icons.Rounded.ShareLocation, contentDescription = null, tint = K.accentInk, modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(l.to.ifEmpty { T("Current trip", "הנסיעה הנוכחית") }, style = K.type.body)
                val left = endsFirst(l.endsAt, l.arrive)
                val minutes = ((left - now + 59) / 60).toInt().coerceAtLeast(1)
                ChangingText(when {
                    l.stuck -> LiveShare.leftSaid()
                    left > 0 -> T("Ends in ${durMinutes(minutes)}", "נגמר בעוד ${heDur(minutes)}")
                    else -> T("Until you arrive", "עד שתגיעו")
                }) { Text(it, style = K.type.subhead, color = K.textSecondary) }
            }
            androidx.compose.animation.Crossfade(l.ending && !l.stuck, Modifier.overlapsHeight(), tween(200), label = "revoke") { busy ->
                Box(Modifier.size(48.dp).clip(CircleShape).then(if (busy) Modifier else Modifier.clickable(
                    role = Role.Button, onClickLabel = T("Stop sharing", "הפסקת השיתוף")) { LiveShare.stop(ctx) }), contentAlignment = Alignment.Center) {
                    if (busy) Spinner(20.dp)
                    else Icon(Icons.Rounded.Close, contentDescription = T("Stop sharing", "הפסקת השיתוף"), tint = K.textSecondary, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun JourneyCard(model: KavModel, journey: ActiveJourney, onResume: () -> Unit) {
    PlannedPlatforms(journey.trip, journey.resolved)
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(journey.trip) {
        while (true) {
            now = System.currentTimeMillis() / 1000
            kotlinx.coroutines.delay(15_000)
        }
    }
    val steps = remember(journey.trip, journey.fromLabel, journey.toLabel, journey.cut) {
        journey.steps()
    }
    val current = model.journeyStep.coerceIn(0, steps.lastIndex)
    // Once seen gone, the bus stays so (rideGone), as on the trip's own screen.
    var goneBefore by remember(journey.trip) { mutableLongStateOf(uk.noammm.kav.TripService.goneNow) }
    val gone = remember(journey, current, model.fix, now, goneBefore) {
        rideGone(goneBefore, steps, current, journey.resolved, journey.chosen, model.fix, now)
    }
    SideEffect { goneBefore = gone }
    val later = remember(journey, current, model.fix, now, gone) {
        laterUnderWay(journey.cutTrip(), steps, current, journey.resolved, journey.chosen,
            uk.noammm.kav.goesBy(steps, current, journey.resolved, journey.chosen, now, gone), model.fix, now, gone)
    }
    val pager = rememberPagerState(initialPage = current) { steps.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(current) { pager.animateScrollToPage(current) }
    Column(
        Modifier.fillMaxWidth().panel(K.rCard).padding(vertical = K.gap4),
        verticalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = K.gap4), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val follows = journey.trip.followsBus
                Text(if (follows) followTitle(journey.trip, journey.resolved) else T("Current trip", "הנסיעה הנוכחית"), style = K.type.caption)
                Text(if (follows) journey.resolved.stopName(journey.trip.rides.first().fromStop).orEmpty()
                    else T("To ${journey.endLabel()}", "אל ${journey.endLabel()}"), style = K.type.headline,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            // Just the play mark, no circle around it; still a full 48 to the touch.
            Box(
                Modifier.size(48.dp).clip(CircleShape).semantics { contentDescription = if (journey.trip.followsBus) followTitle(journey.trip, journey.resolved) else T("Resume trip", "המשך נסיעה") }
                    .clickable(role = Role.Button, onClick = onResume),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = K.accentInk, modifier = Modifier.size(32.dp)) }
        }
        val ceiling = with(LocalDensity.current) { 230.dp.roundToPx() }
        val pageHeights = remember(steps) { mutableStateMapOf<Int, Int>() }
        HorizontalPager(
            state = pager,
            modifier = Modifier.pageSized(pager, pageHeights, ceiling, bottom = false),
            pageSpacing = K.gap4,
            verticalAlignment = Alignment.Top,
            beyondViewportPageCount = 1,
        ) { page ->
            Column(Modifier.fillMaxWidth().padding(horizontal = K.gap4).onSizeChanged { pageHeights[page] = it.height }.animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = 500f))) {
                StepCard(steps[page], journey.resolved, active = page == current, now = now, chosen = uk.noammm.kav.goesBy(steps, current, journey.resolved, journey.chosen, now, gone), picks = journey.chosen,
                    fix = model.fix,
                    onChoose = { leg, option ->
                        uk.noammm.kav.lineTapped(steps, leg, option, journey.resolved, now, gone)
                        model.activeJourney?.takeIf { it.trip === journey.trip }
                            ?.let { model.activeJourney = it.copy(chosen = it.chosen + (leg to option)) }
                    },
                    report = { model.openReport(it) },
                    // Paying for the ride as the trip's own page has it, an extension's ride.pay part too.
                    pay = Shown.payments,
                    tripArgs = { JSONObject().put("trip", uk.noammm.kav.ext.Slots.trip(journey.cutTrip(), journey.resolved)) },
                    navParts = false,
                    gone = gone,
                    ready = if (page > current) changeReady(journey.cutTrip(), steps[page], later) else 0,
                    waitNote = missedKept(steps, current, journey.cutTrip(), journey.resolved, model.fix, now, gone)?.takeIf { it.step == page }?.line,
                    arrive = liveArrival(journey.cutTrip(), steps, current, journey.resolved, journey.chosen, model.fix, now, gone),
                    arriveLive = arrivalLive(journey.cutTrip(), steps, current, journey.resolved, uk.noammm.kav.goesBy(steps, current, journey.resolved, journey.chosen, now, gone), model.fix, now, gone),
                    arrived = journey.takeIf { it.arrived > 0 })
            }
        }
        // The dots in the middle; back to the step on now, from another, at the end of the same row, which is no taller for it.
        if (steps.size > 1) Box(Modifier.fillMaxWidth().heightIn(min = 16.dp).padding(horizontal = K.gap3), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (i in steps.indices) StepDot(looked = i == pager.currentPage, now = i == current)
            }
            androidx.compose.animation.AnimatedVisibility(
                pager.currentPage != current, Modifier.align(Alignment.CenterEnd).overlapsHeight(),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)),
            ) {
                KavIconButton(
                    Icons.Rounded.MyLocation, T("Back to the current step", "חזרה לשלב הנוכחי"),
                    { scope.launch { pager.animateScrollToPage(current) } }, tint = K.accentInk, size = 36.dp,
                )
            }
        }
    }
}

// How many times Kav has come to the front: counted by MainActivity, so the hint below plays once per opening and not
// on every return to the Home tab.
internal object Openings {
    var count by mutableIntStateOf(0)
    // The openings Kav's own popups may come in (StartPopups): its screen started anew, or Kav back after AWAY_MS out of
    // sight. A short visit to another app and back (paying in Rav-Pass, say) is not one, and neither is Kav's screen
    // brought back by Android as it was left (a turned phone, or Kav closed in the background meanwhile).
    var popups by mutableIntStateOf(0)
    const val AWAY_MS = 60 * 60_000L
    // When Kav last went out of sight, by the clock that doesn't jump with the time of day.
    var leftAt = 0L
    // False while the launch screen's arrow flies off: a popup's window would cut it short.
    var launched by mutableStateOf(true)
}

private object WhereToHint {
    var playedFor = -1
}

// "Where to?" types itself once each time Kav opens: it writes the words, erases them letter by letter, writes the
// two latest destinations the same way, then writes "Where to?" again and stays. Never while animations are off.
@Composable
private fun WhereTo(recent: List<String>, modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val whereTo = T("Where to?", "לאן?")
    val opening = Openings.count
    var shown by remember { mutableStateOf(if (WhereToHint.playedFor == opening) whereTo else "") }
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(opening) {
        if (WhereToHint.playedFor == opening) { shown = whereTo; return@LaunchedEffect }
        WhereToHint.playedFor = opening
        val still = android.provider.Settings.Global.getFloat(
            ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) == 0f
        if (still) { shown = whereTo; return@LaunchedEffect }
        suspend fun write(words: String) {
            for (n in 1..words.length) { shown = words.take(n); kotlinx.coroutines.delay(70) }
        }
        suspend fun erase() {
            while (shown.isNotEmpty()) { shown = shown.dropLast(1); kotlinx.coroutines.delay(35) }
        }
        typing = true
        try {
            shown = ""
            kotlinx.coroutines.delay(300)
            write(whereTo)
            kotlinx.coroutines.delay(900)
            for (name in recent) {
                erase(); kotlinx.coroutines.delay(250)
                write(name); kotlinx.coroutines.delay(1100)
            }
            if (recent.isNotEmpty()) { erase(); kotlinx.coroutines.delay(250); write(whereTo) }
        } finally {
            shown = whereTo
            typing = false
        }
    }
    Row(modifier.clearAndSetSemantics { contentDescription = whereTo }, verticalAlignment = Alignment.CenterVertically) {
        // At rest it's the words in Kav's language now, which can change while Home stays up.
        Text(
            if (typing || shown.isEmpty()) shown else whereTo,
            style = K.type.body, color = K.textTertiary, maxLines = 1, overflow = TextOverflow.Clip,
        )
        if (typing) TypingCaret()
    }
}

// A thin blinking caret after the words while they type.
@Composable
private fun TypingCaret() {
    val blink = androidx.compose.animation.core.rememberInfiniteTransition(label = "caret")
    val on by blink.animateFloat(
        1f, 0f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(500, easing = { if (it < .5f) 0f else 1f }),
            androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "caretBlink",
    )
    Box(Modifier.padding(start = 1.dp).size(1.5.dp, 20.dp).graphicsLayer { alpha = on }.background(K.accentInk))
}
