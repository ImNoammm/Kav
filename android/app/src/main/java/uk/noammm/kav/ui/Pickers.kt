package uk.noammm.kav.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import uk.noammm.kav.hasLocationPermission
import uk.noammm.kav.requestLocationOnce
import uk.noammm.kav.data.Transit
import uk.noammm.kav.data.Net
import uk.noammm.kav.data.nearestStops
import uk.noammm.kav.data.stopsMatching
import uk.noammm.kav.data.placesAround
import uk.noammm.kav.data.toward
import uk.noammm.kav.data.ways
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Map

@Composable
fun KavField(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    ime: ImeAction? = null,
    search: Boolean = false,
    floating: Boolean = false,
    // multiline: Enter makes a new line and the field grows as it fills, on a rounded card rather than a capsule.
    multiline: Boolean = false,
    // onIme: what the keyboard's action key does, in place of Compose's own (which can't leave this composition).
    onIme: (() -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            // Opened again on an earlier search: all of it is selected, so what's typed replaces it.
            field = TextFieldValue(value, TextRange(0, value.length))
            runCatching { focus.requestFocus() }
        }
    }
    // Changed from outside (the clear button, a pick): the cursor goes to the end.
    val shown = if (field.text == value) field else TextFieldValue(value, TextRange(value.length))
    val shape = when {
        multiline -> androidx.compose.foundation.shape.RoundedCornerShape(K.rTile)
        search -> androidx.compose.foundation.shape.RoundedCornerShape(K.rCard)
        else -> K.capsule
    }
    BasicTextField(
        value = shown,
        onValueChange = { field = it; if (it.text != value) onValue(it.text) },
        singleLine = !multiline,
        minLines = if (multiline) 3 else 1,
        textStyle = K.type.body,
        cursorBrush = SolidColor(K.text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardActions = if (onIme != null) androidx.compose.foundation.text.KeyboardActions(onAny = { onIme() }) else androidx.compose.foundation.text.KeyboardActions.Default,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard,
            imeAction = if (multiline) ImeAction.Default else ime ?: if (keyboard == KeyboardType.Text) ImeAction.Search else ImeAction.Done,
        ),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            // A capsule with a quiet fill, a search bar a card's rounded rectangle; glass where it floats over a list; a skin's
            // field where it has one.
            .then(K.skin?.get("field")?.let { Modifier.clip(shape).skin(it) }
                ?: if (floating) Modifier.glassSurface(if (search) K.rCard else K.pill(26.dp))
                else Modifier.clip(shape).background(K.fill))
            .focusRequester(focus)
            .semantics { contentDescription = placeholder },
        decorationBox = { innerTextField ->
            // The padding inside, so the field's own node (which the text field puts after this modifier) has the
            // whole of what it draws: Kav.capture gives it as one piece, its background with it.
            Row(
                Modifier.padding(horizontal = K.gap4, vertical = 14.dp),
                verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically,
            ) {
                if (search) {
                    Icon(Icons.Rounded.Search, null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(K.gap3))
                }
                Box(Modifier.weight(1f), contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = K.type.body, color = K.textTertiary)
                    innerTextField()
                }
                // The same pop as the favourites' remove badge.
                androidx.compose.animation.AnimatedVisibility(
                    visible = value.isNotEmpty() && !secret,
                    enter = scaleIn(spring(dampingRatio = .55f, stiffness = Spring.StiffnessMedium), initialScale = .5f) +
                        fadeIn(tween(120)),
                    exit = scaleOut(tween(140), targetScale = .5f) + fadeOut(tween(120)),
                ) {
                    Icon(
                        Icons.Rounded.Close, contentDescription = T("Clear", "ניקוי"), tint = K.dim,
                        modifier = Modifier.padding(start = K.gap2).size(20.dp).clip(CircleShape)
                            .clickable(role = Role.Button) { onValue("") },
                    )
                }
            }
        },
    )
}

// The line under a stop's name: its platform first, which tells a station's platforms apart, then its code, as on
// its sign, and its town.
internal fun stopDetail(net: Net, stop: Int, town: Boolean = true): String = listOfNotNull(
    net.platform.getOrElse(stop) { "" }.takeIf { it.isNotEmpty() }?.let { T.iso(T("Platform $it", "רציף $it").replace(' ', '\u00A0')) },
    // Not a weekend line's stop, whose number is Kav's own and on no sign.
    net.code.getOrElse(stop) { 0 }.takeIf { it in 1..999_999 }?.let { T.iso(T("Stop $it", "תחנה $it").replace(' ', '\u00A0')) },
    net.cityName(stop).takeIf { town && it.isNotBlank() }?.let { T.iso(it.replace(' ', '\u00A0')) },
).joinToString(" · ")

// A place as the place search's spots tell it (place.pick, search.result): its name, detail, where it is, its type and
// mode, as plan.stop's place.
internal fun placeJson(p: Transit.Place): org.json.JSONObject = org.json.JSONObject().put("name", p.name).put("detail", p.detail)
    .put("lat", p.lat).put("lon", p.lon).put("type", p.type).put("mode", p.mode)

// A place an extension gave back, or null when it isn't one.
internal fun placeOf(o: org.json.JSONObject): Transit.Place? {
    val lat = o.optDouble("lat"); val lon = o.optDouble("lon")
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return Transit.Place(nameOf(o.optString("name"), lat, lon), o.optString("detail"), lat, lon, o.optInt("type", 5), o.optInt("mode", -1))
}

// Stops as places, and which way each goes where another of them has its name.
private fun placesAndWays(net: Net, stops: List<Int>): Pair<List<Transit.Place>, Map<Transit.Place, String>> {
    val ways = net.ways(stops)
    val places = stops.map { placeOf(net, it) }
    return places to stops.indices.filter { stops[it] in ways }.associate { places[it] to ways.getValue(stops[it]) }
}

// A row of the place search's results (search.result): the place, its section ("saved", "frequent", "recent", "around",
// "places" or "stops") and its place in it.
private fun resultArgs(p: Transit.Place, section: String, index: Int) = org.json.JSONObject().put("place", placeJson(p))
    .put("section", section).put("index", index)

@Composable
fun PlacePicker(
    title: String,
    here: Pair<Double, Double>?,
    allowMyLocation: Boolean,
    onMyLocation: (Pair<Double, Double>) -> Unit,
    onPick: (Transit.Place) -> Unit,
    onDismiss: () -> Unit,
    initialSetting: Favourite? = null,
    favourites: List<Favourite>,
    onSaveFavourites: (List<Favourite>) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    onLocate: (Pair<Double, Double>) -> Unit = {},
    net: Net? = null,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val q = query
    var places by remember { mutableStateOf<List<Transit.Place>>(emptyList()) }
    var stations by remember { mutableStateOf<List<Transit.Place>>(emptyList()) }
    // Which way each of the stations goes, where another of them has its name (Net.ways): the list's alone, never part of
    // the place picked.
    var stationWays by remember { mutableStateOf<Map<Transit.Place, String>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    // The words the last search finished for: until then a new word shows it's searching, not that nothing was found.
    var doneFor by remember { mutableStateOf("") }
    var recents by remember { mutableStateOf(uk.noammm.kav.Prefs.recents(ctx)) }
    // Before anything is typed: the places the rider's trips often go to, then the town's own places (around).
    val trips = remember { uk.noammm.kav.Prefs.trips(ctx) }
    val frequent = remember(trips, favourites) { frequentPlaces(trips, exclude = favourites.mapNotNull { it.place }) }
    var around by remember { mutableStateOf<Pair<String, List<Transit.Place>>?>(null) }
    var setting by remember { mutableStateOf(initialSetting) }
    var editing by remember { mutableStateOf<Favourite?>(null) }
    var creating by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    var locateFailed by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(true) }
    var stopLocating by remember { mutableStateOf<(() -> Unit)?>(null) }
    DisposableEffect(Unit) { onDispose { shown = false; stopLocating?.invoke() } }
    fun cancelLocation() { stopLocating?.invoke(); stopLocating = null; locating = false }
    fun save(list: List<Favourite>) = onSaveFavourites(list)
    fun chosen(p: Transit.Place) {
        uk.noammm.kav.Prefs.remember(ctx, p)
        onPick(p)
    }
    // Kav's own use of a place chosen, for an extension's Kav.kavAction while the search is open: the place it gives.
    SideEffect { uk.noammm.kav.ext.Actions.own("place.pick") { _, a -> a.optJSONObject("place")?.let(::placeOf)?.let(::chosen) } }
    val pick: (Transit.Place) -> Unit = { p ->
        cancelLocation()
        val f = setting
        if (f != null) {
            save(favourites.map { if (it.id == f.id) it.copy(place = p) else it })
            onQuery("")
            // Opened only for this place, the page goes as it is instead of turning into the whole search on its way out.
            if (initialSetting != null) onDismiss() else setting = null
        } else if (!uk.noammm.kav.ext.Actions.take(ctx, "place.pick") { org.json.JSONObject().put("place", placeJson(p)).put("title", title) }) {
            chosen(p)
        }
    }
    // A picked Google place takes the point PlacePoint gives it, a town's hub or Google's own, and the trip, Recents and
    // saved trips all keep that one point.
    val scope = rememberCoroutineScope()
    var placing by remember { mutableStateOf(false) }
    fun pickPlace(p: Transit.Place) {
        if (placing) return
        if (p.googleId == null) return pick(p)
        placing = true
        scope.launch {
            val placed = uk.noammm.kav.data.PlacePoint.of(p, net = { net ?: uk.noammm.kav.loadNet(ctx) })
            placing = false
            pick(placed)
        }
    }

    LaunchedEffect(Unit) {
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val n = net ?: uk.noammm.kav.loadNet(ctx)
                n.stopWords; n.stopType
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    LaunchedEffect(here != null) {
        val at = here ?: (trips.firstOrNull()?.let { it.from ?: it.to } ?: recents.firstOrNull())?.let { it.lat to it.lon }
        around = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            try {
                val n = net ?: uk.noammm.kav.loadNet(ctx)
                val (town, stops) = n.placesAround(at)
                val name = stops.firstNotNullOfOrNull { n.cityName(it).ifBlank { null } }.orEmpty()
                val title = if (town >= 0 && name.isNotBlank()) T("Around $name", "באזור $name") else T("Main stations", "תחנות מרכזיות")
                title to stops.map { placeOf(n, it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    // Whether the last search got no answer from the places' provider, as with no connection; asked again with Try again.
    var unanswered by remember { mutableStateOf(false) }
    var asks by remember { mutableIntStateOf(0) }
    LaunchedEffect(q, asks) {
        if (q.isBlank()) {
            places = emptyList(); stations = emptyList(); busy = false; doneFor = q
            return@LaunchedEffect
        }
        // A point copied from a map is that very place.
        uk.noammm.kav.data.TripLink.coordinates(q)?.let { (lat, lon) ->
            places = listOf(Transit.Place(pointName(lat, lon, net ?: netToName(ctx)), T("Coordinates", "קואורדינטות"), lat, lon))
            stations = emptyList(); busy = false; doneFor = q
            return@LaunchedEffect
        }
        busy = true
        val at = here
        val near = async(kotlinx.coroutines.Dispatchers.Default) {
            try {
                val n = net ?: uk.noammm.kav.loadNet(ctx)
                placesAndWays(n, n.stopsMatching(q, at) { modeName(modeOf(it)) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList<Transit.Place>() to emptyMap<Transit.Place, String>()
            }
        }
        // Stops come from the phone, with each letter; what's asked of the network waits for a pause in the typing.
        val typing = async { kotlinx.coroutines.delay(280) }
        val address = async(kotlinx.coroutines.Dispatchers.IO) {
            typing.await()
            try {
                uk.noammm.kav.data.Addresses.find(q, at)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
        val google = async(kotlinx.coroutines.Dispatchers.IO) {
            typing.await()
            try {
                uk.noammm.kav.data.Search.provider.suggest(q, at)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        near.await().let { (found, ways) -> stations = found; stationWays = ways }
        busy = stations.isEmpty()
        typing.await()
        val typed = kotlinx.coroutines.withTimeoutOrNull(3000) { google.await() }
        // A typo gets no places from Google, only the text it would correct it to, so its places come from that text.
        val suggested = typed?.takeIf { it.places.isEmpty() }?.let { otherWords(q, it.queries) }?.let { fixed ->
            kotlinx.coroutines.withTimeoutOrNull(3000) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { uk.noammm.kav.data.Search.provider.suggest(fixed, at) }.getOrNull()
                }
            }?.let { again -> uk.noammm.kav.data.GoogleMaps.Suggestions(again.places, typed.queries, again.houses) }
        } ?: typed
        // A typo Google corrects ("תחנת רכת חדרה") still finds the station, under the first correction that names one.
        val fixes = suggested?.queries.orEmpty().take(3)
        if (stations.isEmpty() && fixes.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val n = net ?: uk.noammm.kav.loadNet(ctx)
                placesAndWays(n, fixes.asSequence().map { fixed -> n.stopsMatching(fixed, at) { modeName(modeOf(it)) } }
                    .firstOrNull { it.isNotEmpty() }.orEmpty())
            }.getOrNull()
        }?.let { (found, ways) -> stations = found; stationWays = ways }
        val exact = kotlinx.coroutines.withTimeoutOrNull(3000) { address.await() }.orEmpty()
        // The search's places. A suggested address only knows its street's position, so it gives way to the house itself, when
        // that was found ("rotshild 1" isn't); a place whose name has the number ("Bar 51") stays.
        val number = uk.noammm.kav.data.searchWords(q).firstOrNull { it.first().isDigit() }
        val fromGoogle = suggested?.places.orEmpty()
            .filter { p -> exact.isEmpty() || p !in suggested!!.houses || uk.noammm.kav.data.searchWords(p.name).none { it == number } }
        places = (exact + fromGoogle).distinctBy { it.name to it.detail }.take(5)
        unanswered = typed == null
        busy = false
        doneFor = q
    }

    var onMap by remember { mutableStateOf(false) }
    val under by underSearch(onMap)
    val leave: () -> Unit = {
        cancelLocation()
        if (setting != null && initialSetting == null) setting = null else onDismiss()
    }
    androidx.activity.compose.BackHandler(onBack = leave)
    fun startLocating() {
        stopLocating?.invoke()
        locating = true; locateFailed = false
        stopLocating = requestLocationOnce(ctx, requireFresh = true, onFail = {
            if (shown) { locating = false; locateFailed = true }
        }) {
            if (!shown) return@requestLocationOnce
            onLocate(it)
            locating = false
            onMyLocation(it)
        }
    }
    val askHere = rememberLocationTap({ if (shown) startLocating() else locating = false }, { locating = false })
    LaunchedEffect(here == null) {
        if (allowMyLocation && here == null && hasLocationPermission(ctx)) requestLocationOnce(ctx, onResult = onLocate)
    }
    // One row a place: a recent place that is a frequent one shows once, under Frequent, and the town's places skip both.
    fun near(a: Transit.Place, b: Transit.Place) = metres(a.lat, a.lon, b.lat, b.lon) < 150
    val saved = favourites.mapNotNull { it.place }
    val recentShown = recents.filter { r -> (frequent + saved).none { near(it, r) } }
    val aroundShown = around?.let { (title, list) -> title to list.filter { p -> (frequent + recents + saved).none { near(it, p) } } }
    // The rider's own places by the words typed, over the search's from the first letter: they need no answer. The search's
    // leave out what's already there.
    val own = remember(q, favourites, frequent, recents, setting) {
        ownPlaces(q, if (setting == null) favourites else emptyList(), frequent, recents)
    }
    fun listed(p: Transit.Place) = own.any { it.place.type == p.type && metres(it.place.lat, it.place.lon, p.lat, p.lon) < 30 }
    val foundPlaces = places.filterNot(::listed)
    val foundStops = stations.filterNot(::listed)
    val showRecents = q.isBlank() && recentShown.isNotEmpty()
    val found = q.isNotBlank() && (places.isNotEmpty() || stations.isNotEmpty())

    Box(Modifier.fillMaxSize().graphicsLayer { alpha = under }) {
    FloatingTop(top = {
        Row(
            Modifier.fillMaxWidth().padding(start = K.gap4, end = K.gap4, top = K.gap3).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
        ) {
            BackButton(leave)
            KavField(q, onQuery, setting?.let { T("Where is ${it.label}?", "היכן נמצא ${it.label}?") } ?: title, Modifier.weight(1f), autoFocus = true, floating = true, search = true)
        }
    }, estimate = K.gap3 + 52.dp) { topSpace, backdrop ->
    LazyColumn(
        // The page's ground is in what the glass copies too, or Home's map under this page showed in the field.
        Modifier.fillMaxSize().then(backdrop).background(K.bg),
        // Read as the list is laid out, not as it's made: the keyboard moves in every frame.
        contentPadding = screenEdges.union(WindowInsets.ime).only(WindowInsetsSides.Bottom).add(WindowInsets(top = topSpace)).asPaddingValues(),
    ) {
        if (q.isBlank() && setting == null) item(key = "favourites") {
            FavouriteStrip(
                favourites,
                onPick = { f -> f.place?.let { pick(f.named(it)) } ?: run { setting = f } },
                onAdd = { creating = true },
                onEdit = { editing = it },
            )
        }
        // Select on map and My location: two ways to place a point, on one card. Without the favorites over it (setting
        // a shortcut's place, or words typed) it keeps a gap under the field rather than touching it.
        item(key = "map") {
            Box(Modifier.padding(top = if (q.isBlank() && setting == null) 0.dp else K.gap3).padding(horizontal = K.gap4).groupItem(first = true, last = !allowMyLocation)) {
                SelectOnMapRow { cancelLocation(); onMap = true }
            }
        }
        if (allowMyLocation) item(key = "here") {
            val ready = here != null && !locating && !locateFailed
            Row(
                Modifier.fillMaxWidth().padding(horizontal = K.gap4).groupItem(first = false, last = true).heightIn(min = 48.dp)
                    .clickable(enabled = !locating, role = Role.Button) {
                        if (hasLocationPermission(ctx)) startLocating()
                        else askHere()
                    }
                    .padding(horizontal = K.gap4, vertical = K.gap3),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
            ) {
                // While you're being found, a ring turns where the mark is and the row keeps its words.
                androidx.compose.animation.Crossfade(locating, Modifier.size(20.dp), animationSpec = androidx.compose.animation.core.tween(150), label = "locating") { busy ->
                    if (busy) Spinner(20.dp)
                    else Icon(Icons.Rounded.MyLocation, contentDescription = null, tint = if (ready) K.textSecondary else K.textTertiary,
                        modifier = Modifier.size(20.dp))
                }
                // What the row says fades from one state of finding you to the next.
                androidx.compose.animation.Crossfade(
                    if (locateFailed) T("Couldn't get an accurate location. Tap to retry", "לא התקבל מיקום מדויק. הקישו כדי לנסות שוב")
                    else if (ready) T("My location", "המיקום שלי")
                    else T("Use my location", "שימוש במיקום שלי"),
                    Modifier.weight(1f, fill = false), animationSpec = androidx.compose.animation.core.tween(220), label = "here",
                ) { said -> Text(said, style = K.type.body, color = if (ready) K.text else K.textSecondary) }
                if (!ready && !locating && !locateFailed && !hasLocationPermission(ctx)) Text(
                    T("Location is off", "המיקום כבוי"),
                    style = K.type.caption, modifier = Modifier.padding(start = K.gap1),
                )
            }
        }
        // Every row of the search comes, goes and moves with a fade and a glide as the words are typed.
        if (own.isNotEmpty()) {
            item(key = "ownHead") { Box(listMotion(quick = true)) { SectionTitle(T("Your places", "המקומות שלכם")) } }
            val ownKeys = uniqueKeys(own.map { "own:${it.place.name}|${it.place.lat}|${it.place.lon}" })
            itemsIndexed(own, key = { i, _ -> ownKeys[i] }) { i, o -> Box(listMotion(quick = true)) { KavPart("search.result", o.place, { resultArgs(o.place, o.section, i) }) { PlaceRow(o.place, here, i == 0, i == own.lastIndex, o.icon) { pick(o.place) } } } }
        }
        when {
            q.isBlank() -> Unit
            (busy || doneFor != q) && places.isEmpty() && stations.isEmpty() -> item(key = "searching") {
                Box(listMotion(quick = true).fillMaxWidth().padding(vertical = K.gap8), contentAlignment = Alignment.Center) {
                    LoadingPulse(T("Searching", "מחפשים"))
                }
            }
            places.isEmpty() && stations.isEmpty() && unanswered -> item(key = "unanswered") {
                Column(listMotion(quick = true).padding(horizontal = K.gap4, vertical = K.gap4), verticalArrangement = Arrangement.spacedBy(K.gap2)) {
                    NoteCard(T("The search didn't load. Check your connection and try again.", "החיפוש לא נטען. בדקו את החיבור לאינטרנט ונסו שוב."))
                    KavButton(T("Try again", "נסו שוב"), { doneFor = ""; asks++ }, style = ButtonStyle.Secondary)
                }
            }
            places.isEmpty() && stations.isEmpty() && own.isEmpty() -> item(key = "nothing") {
                NoteCard(T("Nothing found.", "לא נמצאו תוצאות."), listMotion(quick = true).padding(horizontal = K.gap4, vertical = K.gap4))
            }
        }
        if (q.isBlank() && frequent.isNotEmpty()) {
            item(key = "frequentHead") { Box(listMotion(quick = true)) { SectionTitle(T("Frequent", "קבועים")) } }
            val frequentKeys = uniqueKeys(frequent.map { "frequent:${it.name}|${it.lat}|${it.lon}" })
            itemsIndexed(frequent, key = { i, _ -> frequentKeys[i] }) { i, p -> Box(listMotion(quick = true)) { KavPart("search.result", p, { resultArgs(p, "frequent", i) }) { PlaceRow(p, here, i == 0, i == frequent.lastIndex) { pick(p) } } } }
        }
        if (showRecents) {
            item(key = "recentHead") {
                SectionHeader(T("Recent", "אחרונים"), listMotion(quick = true).padding(horizontal = K.gap4), action = T("Clear", "ניקוי"),
                    onAction = { uk.noammm.kav.Prefs.clearRecents(ctx); uk.noammm.kav.data.SearchLog.clear(ctx); recents = emptyList() })
            }
            val recentKeys = uniqueKeys(recentShown.map { "recent:${it.name}|${it.lat}|${it.lon}" })
            itemsIndexed(recentShown, key = { i, _ -> recentKeys[i] }) { i, p -> Box(listMotion(quick = true)) { KavPart("search.result", p, { resultArgs(p, "recent", i) }) { PlaceRow(p, here, i == 0, i == recentShown.lastIndex) { pick(p) } } } }
        }
        if (q.isBlank()) aroundShown?.takeIf { it.second.isNotEmpty() }?.let { (title, list) ->
            item(key = "aroundHead") { Box(listMotion(quick = true)) { SectionTitle(title) } }
            val aroundKeys = uniqueKeys(list.map { "around:${it.name}|${it.lat}|${it.lon}" })
            itemsIndexed(list, key = { i, _ -> aroundKeys[i] }) { i, p -> Box(listMotion(quick = true)) { KavPart("search.result", p, { resultArgs(p, "around", i) }) { PlaceRow(p, here, i == 0, i == list.lastIndex) { pick(p) } } } }
        }
        if (found) {
            if (foundPlaces.isNotEmpty()) item(key = "placesTitle") { Box(listMotion(quick = true)) { SectionTitle(T("Places", "מקומות")) } }
            val placeKeys = uniqueKeys(foundPlaces.map { "place:${it.name}|${it.lat}|${it.lon}" })
            itemsIndexed(foundPlaces, key = { i, _ -> placeKeys[i] }) { i, p -> Box(listMotion(quick = true)) { KavPart("search.result", p, { resultArgs(p, "places", i) }) { PlaceRow(p, here, i == 0, i == foundPlaces.lastIndex) { pickPlace(p) } } } }
            if (foundStops.isNotEmpty()) item(key = "stopsTitle") { Box(listMotion(quick = true)) { SectionTitle(T("Stops", "תחנות")) } }
            val stopKeys = uniqueKeys(foundStops.map { "stop:${it.name}|${it.lat}|${it.lon}" })
            itemsIndexed(foundStops, key = { i, _ -> stopKeys[i] }) { i, p -> Box(listMotion(quick = true)) { KavPart("search.result", p, { resultArgs(p, "stops", i) }) { PlaceRow(p, here, i == 0, i == foundStops.lastIndex, way = stationWays[p]) { pick(p) } } } }
        }
    }
    }
    }

    if (creating) FavouriteEditor(
        existing = null,
        onSave = { name, icon ->
            val fresh = Favourite("f${System.currentTimeMillis()}", name, icon, null)
            save(favourites + fresh)
            creating = false
            setting = fresh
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
            onChangePlace = { editing = null; setting = f; onQuery("") },
        )
    }
    StopMapPicker(
        onMap, net, here, onPick = { p -> onMap = false; pick(p) }, onDismiss = { onMap = false },
        onLocate = onLocate, allowPin = true,
    )
}

// Under a search field, an action rather than a second field: a row of the card it is in, lined up with the field's
// magnifier and words.
@Composable
internal fun SelectOnMapRow(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = K.gap4, vertical = K.gap2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        Icon(Icons.Rounded.Map, contentDescription = null, tint = K.textSecondary, modifier = Modifier.size(20.dp))
        Text(T("Select on map", "בחירה על המפה"), style = K.type.body, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = K.textTertiary, modifier = Modifier.size(20.dp))
    }
}

// Fades in over the page it opens from, and out the same way: drawn after that page, which stays (under it, faded as
// under search: underSearch). It doesn't rise as search does: the map's own surface came in at its place while the
// header slid up to it, so the top looked late. The keyboard of the search it came from goes down as it opens. The whole
// page goes on up behind the status bar with its map: a fade cuts what stands out of the page that fades.
@Composable
fun StopMapPicker(
    visible: Boolean,
    net: Net?,
    here: Pair<Double, Double>?,
    onPick: (Transit.Place) -> Unit,
    onDismiss: () -> Unit,
    onLocate: (Pair<Double, Double>) -> Unit = {},
    allowPin: Boolean = false,
    onStop: ((Int) -> Unit)? = null,
) {
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(visible) { if (visible) { focusManager.clearFocus(); keyboard?.hide() } }
    androidx.compose.animation.AnimatedVisibility(visible, Modifier.behindStatusBar(), enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
        VeilMaps()
        MapPickerScreen(net, here, onPick, onDismiss, onLocate, allowPin, onStop)
    }
}

@Composable
private fun MapPickerScreen(
    net: Net?,
    here: Pair<Double, Double>?,
    onPick: (Transit.Place) -> Unit,
    onDismiss: () -> Unit,
    onLocate: (Pair<Double, Double>) -> Unit,
    allowPin: Boolean,
    onStop: ((Int) -> Unit)?,
) {
    androidx.activity.compose.BackHandler { onDismiss() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(here == null) {
        if (here == null && hasLocationPermission(ctx)) requestLocationOnce(ctx, onResult = onLocate)
    }
    var loaded by remember { mutableStateOf(net) }
    var loadError by remember { mutableStateOf(false) }
    // A week still on its way shows arriving until it's read.
    val week = uk.noammm.kav.data.Timetable.state
    var arrived by remember { mutableStateOf(false) }
    SideEffect { if (week != uk.noammm.kav.data.Timetable.State.Ready) arrived = true }
    LaunchedEffect(net, week == uk.noammm.kav.data.Timetable.State.Ready) {
        if (net != null) { loaded = net; return@LaunchedEffect }
        if (loaded != null || week != uk.noammm.kav.data.Timetable.State.Ready) return@LaunchedEffect
        try {
            loaded = uk.noammm.kav.loadNet(ctx)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = uk.noammm.kav.data.Timetable.state == uk.noammm.kav.data.Timetable.State.Ready
        }
    }
    val open = loaded
    if (open == null) {
        Column(Modifier.fillMaxSize().background(K.bg).padding(top = statusBarHeight())) {
            StopMapHeader(allowPin, onDismiss)
            if (week != uk.noammm.kav.data.Timetable.State.Ready || arrived && !loadError)
                WeekArriving()
            else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!loadError) LoadingPulse(T("Opening the map", "פותחים את המפה"))
                else Note(
                    T("The stop list could not be opened.", "לא ניתן היה לפתוח את רשימת התחנות."),
                    Modifier.padding(K.gap4), K.problem,
                )
            }
        }
        return
    }
    StopMapBody(open, here, onPick, onDismiss, allowPin, onStop)
}

@Composable
private fun StopMapHeader(pin: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, onLocate: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(start = K.gap4, end = K.gap4, top = K.gap3).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(K.gap3),
    ) {
        BackButton(onDismiss)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { Box(
            Modifier.heightIn(min = 48.dp).glassSurface(K.pill(24.dp)).padding(horizontal = K.gap4),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (pin) T("Tap a stop, or anywhere", "הקישו על תחנה, או על כל מקום") else T("Tap a stop", "הקישו על תחנה"),
                style = K.type.headline, modifier = Modifier.padding(vertical = K.gap1),
            )
        } }
        // Back to where the rider is, in the same row and size as Back: on the map it popped in alone under the header.
        if (onLocate != null) {
            KavIconButton(Icons.Rounded.MyLocation, T("My location", "המיקום שלי"), onLocate, floating = true, tint = K.text)
        }
    }
}

private sealed class MapPick {
    class Stop(val index: Int) : MapPick()
    class Point(val lat: Double, val lon: Double) : MapPick()
}

private fun nearestLabel(net: Net, lat: Double, lon: Double): String =
    net.nearestStops(lat, lon, k = 1, radius = 400.0).firstOrNull()?.let { (i, d) ->
        T("near ${net.stopName(i)}", "ליד ${net.stopName(i)}") + " · " + distanceLabel(d)
    } ?: ""

// A point with no name of its own, by the stop nearest to it: never its coordinates, which tell a rider nothing.
internal fun pointName(lat: Double, lon: Double, net: Net? = uk.noammm.kav.Loaded.net): String =
    net?.nearestStops(lat, lon, k = 1, radius = 400.0)?.firstOrNull()?.let { (i, _) ->
        T("Point near ${net.stopName(i)}", "נקודה ליד ${net.stopName(i)}")
    } ?: T("Pinned location", "מיקום מסומן")

// A place's name as it came (a link, an extension, a trip kept by an older Kav), or its point's when it has none or
// it's only coordinates.
internal fun nameOf(name: String?, lat: Double, lon: Double): String = if (noName(name)) pointName(lat, lon) else name.orEmpty()

internal fun noName(name: String?) = name.isNullOrBlank() || uk.noammm.kav.data.TripLink.coordinates(name) != null

// The timetable a point is named by, read first when Kav has only just opened; null with none on the phone yet.
internal suspend fun netToName(ctx: android.content.Context): Net? =
    try { uk.noammm.kav.loadNet(ctx) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }

// Full-screen stop picker thresholds: larger than Live Map's half-screen box so panning at the
// opening zoom or tapping My location (zoom 16) never hides stops, with a wider off-screen buffer.
private const val PICKER_REACH_KM = 4.5
private const val PICKER_BACK_KM = 3.9
private const val PICKER_MIN_KM = 0.6
private const val PICKER_MARGIN_M = 300.0
private const val PICKER_MOVE_M = 150.0
private const val PICKER_ZOOM_SHARE = 0.25
internal const val PICKER_STOPS_MAX = 5000
internal const val PICKER_LOOK_DELAY_MS = 150L
private const val PICKER_MAX_BADGES = 8

internal fun pickerStopsOff(reach: Double?, wasOff: Boolean): Boolean =
    reach != null && reach > if (wasOff) PICKER_BACK_KM else PICKER_REACH_KM

internal fun pickerStopsRadiusM(reachKm: Double): Double =
    reachKm.coerceIn(PICKER_MIN_KM, PICKER_REACH_KM) * 1000.0 + PICKER_MARGIN_M

internal fun pickerLookChanged(
    was: Pair<Pair<Double, Double>, Double>?,
    centre: Pair<Double, Double>,
    reachKm: Double,
    wasOff: Boolean = false,
): Boolean = wasOff || was == null ||
    metres(was.first.first, was.first.second, centre.first, centre.second) > PICKER_MOVE_M ||
    kotlin.math.abs(reachKm - was.second) > was.second * PICKER_ZOOM_SHARE

// Distinct numbered routes leaving a stop, sorted numerically, so LineBadge can draw each with its mode/operator colour.
internal fun Net.routesAt(stop: Int): List<Int> {
    if (stop !in 0 until nStops) return emptyList()
    val byKey = LinkedHashMap<Pair<Int, String>, Int>()
    for (i in dStart[stop] until dStart[stop + 1]) {
        val r = tripRoute[tripOf(dConn[i])]
        val num = rShort.getOrElse(r) { "" }
        if (num.isNotBlank()) byKey.putIfAbsent(rType[r] to num, r)
    }
    return byKey.values.sortedWith(
        compareBy<Int> { rShort[it].takeWhile(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE }
            .thenBy { rShort[it] },
    )
}

// Top train termini leaving a station (most trips first), for rail stations whose GTFS routes carry no short number.
internal fun Net.trainDestinationsAt(stop: Int, limit: Int = 3): List<Int> {
    if (stop !in 0 until nStops) return emptyList()
    val counts = HashMap<String, Int>()
    val first = HashMap<String, Int>()
    for (i in dStart[stop] until dStart[stop + 1]) {
        val trip = tripOf(dConn[i])
        val end = tripLast(trip)
        val endName = name.getOrElse(end) { "" }
        if (endName.isBlank() || endName == name[stop]) continue
        counts[endName] = (counts[endName] ?: 0) + 1
        first.putIfAbsent(endName, end)
    }
    return counts.entries.sortedByDescending { it.value }.take(limit).map { first.getValue(it.key) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StopMapBody(
    net: Net,
    here: Pair<Double, Double>?,
    onPick: (Transit.Place) -> Unit,
    onDismiss: () -> Unit,
    allowPin: Boolean,
    onStop: ((Int) -> Unit)?,
) {
    val centre = here ?: (32.0759 to 34.7745)
    var look by remember { mutableStateOf<Pair<Pair<Double, Double>, Double>?>(null) }
    var zoomedOut by remember { mutableStateOf(false) }
    // Active trip tracking updates `here` every second; only refresh initialStops past 300 m
    // and only before the user has panned away.
    var stopsAt by remember { mutableStateOf(centre) }
    LaunchedEffect(centre, look == null) {
        if (look == null && metres(centre.first, centre.second, stopsAt.first, stopsAt.second) > 300) {
            stopsAt = centre
        }
    }
    val initialStops = remember(net, stopsAt) {
        net.nearestStops(stopsAt.first, stopsAt.second, k = 500, radius = 6000.0).map { it.first }
    }
    var pannedStops by remember(net) { mutableStateOf<List<Int>?>(null) }
    // LaunchedEffect cancels any in-flight query when look changes, so a slower older search cannot overwrite newer stops.
    LaunchedEffect(net, look, zoomedOut) {
        val current = look
        if (current == null) { pannedStops = null; return@LaunchedEffect }
        if (zoomedOut) return@LaunchedEffect
        pannedStops = withContext(Dispatchers.Default) {
            net.nearestStops(
                current.first.first, current.first.second,
                k = PICKER_STOPS_MAX, radius = pickerStopsRadiusM(current.second),
            ).map { it.first }
        }
    }
    val stops = if (look == null) initialStops else pannedStops ?: initialStops
    val stopsShown = animateFloatAsState(if (zoomedOut) 0f else 1f, tween(220), label = "pickerStops")
    var chosen by remember { mutableStateOf<MapPick?>(null) }
    androidx.activity.compose.BackHandler(chosen != null) { chosen = null }
    val density = LocalDensity.current
    val reach = with(density) { 26.dp.toPx() }
    val points = remember(initialStops, stopsAt) { listOf(stopsAt) + initialStops.take(12).map { net.lat[it] to net.lon[it] } }
    // The pick's ring comes and goes as the map's focus (TileMap's focus, FOCUS_IN): by its layer's opacity, frame by
    // frame. Its own dots, over the stop's unchanged ones, kept while it fades out; the five hundred stops around
    // aren't sent again for it.
    val ring = remember { androidx.compose.animation.core.Animatable(0f) }
    var ringAt by remember { mutableStateOf<MapPick?>(null) }
    // Where the ring is in the dots the map has (TileMap's onDotsSent): its fade comes in once they're there, not
    // while the five hundred stops with it are still being made into the map's features.
    var ringOnMap by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    LaunchedEffect(chosen) {
        val pick = chosen
        if (pick != null) {
            if (ringAt !== pick) { ringAt = pick; ring.snapTo(0f) }
            val at = when (pick) { is MapPick.Stop -> net.lat[pick.index] to net.lon[pick.index]; is MapPick.Point -> pick.lat to pick.lon }
            // At most a second: a map that never says still shows the ring.
            kotlinx.coroutines.withTimeoutOrNull(1000) { snapshotFlow { ringOnMap }.first { it == at } }
            ring.animateTo(1f, tween(200))
        } else {
            ring.animateTo(0f, tween(220))
            ringAt = null
            ringOnMap = null
        }
    }
    // The stops' own marks, made again only when the stops change: there can be well over a thousand, and the rider's
    // place and the pick change under them.
    val stopMarks = remember(net, stops, density.density, MapInk.bg, MapInk.muted, MapInk.icons) { stopMarks(net, stops, density.density) }
    val geometry = remember(stopMarks, ringAt, MapInk.bg, MapInk.accent) {
        val pick = ringAt
        val dots = ArrayList<MapDot>(2)
        when (pick) {
            is MapPick.Stop -> {
                val at = net.lat[pick.index] to net.lon[pick.index]
                if (stationLook(net, pick.index) != null) {
                    // DOT_IN renders directly under kav-mark, so a wider ring frames the station's mark.
                    dots += MapDot(at.first, at.second, MapInk.bg, 16f, id = "pick-fill", fade = FOCUS_IN)
                    dots += MapDot(at.first, at.second, androidx.compose.ui.graphics.Color.Transparent, 14f, MapInk.accent, 2.4f, id = "pick-ring", fade = FOCUS_IN)
                } else {
                    // As on Live (pickedStopMark).
                    dots += MapDot(at.first, at.second, MapInk.bg, 10.5f, id = "pick-fill", fade = FOCUS_IN)
                    dots += MapDot(at.first, at.second, MapInk.accent, 8.5f, id = "pick-ring", fade = FOCUS_IN)
                    dots += MapDot(at.first, at.second, MapInk.bg, 5.5f, id = "pick-core", fade = FOCUS_IN)
                }
            }
            is MapPick.Point -> {
                dots += MapDot(pick.lat, pick.lon, MapInk.bg, 9f, id = "pick-fill", fade = FOCUS_IN)
                dots += MapDot(pick.lat, pick.lon, MapInk.accent, 6f, id = "pick-ring", fade = FOCUS_IN)
            }
            null -> Unit
        }
        stopMarks.copy(dots = stopMarks.dots + dots)
    }
    // The rider's arrow, as on every map, turned by the compass while this one shows.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hereNow by rememberUpdatedState(here)
    var heading by remember { mutableStateOf<Float?>(null) }
    if (here != null) LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val stop = uk.noammm.kav.trackHeading(ctx, { hereNow }) { heading = it }
            try { kotlinx.coroutines.awaitCancellation() } finally { stop() }
        }
    }
    val rider = remember(here, heading != null, density, MapInk.text, MapInk.icons) { riderArrowGeometry(here, heading?.let { 0f }, density) }
    val live = remember(rider) { rider.copy(markers = emptyList(), together = true) }
    // A new one each tap of My location, so the same spot can be gone back to again.
    var locateTo by remember { mutableStateOf<MapZoomTo?>(null) }
    var headerHeight by remember { mutableIntStateOf(0) }
    val up = statusBarHeight()
    val liquid = rememberLiquidBackdrop()
    CompositionLocalProvider(LocalLiquidBackdrop provides liquid, LocalMapGlass provides remember { MapGlassArea() }) {
        Box(Modifier.fillMaxSize().background(K.bg)) {
            TileMap(
                points,
                Modifier.fillMaxSize().glassBackdrop(liquid),
                contentPadding = PaddingValues(top = up + with(density) { headerHeight.toDp() }.coerceAtLeast(K.gap3 + 48.dp), bottom = LocalBottomBarInset.current),
                recenterOn = here,
                recenterControl = false,
                zoomTo = locateTo,
                geometry = geometry,
                live = live,
                rider = rider.markers.firstOrNull(),
                riderHeading = heading,
                focus = { ring.value },
                outStops = { stopsShown.value },
                onDotsSent = if (ringAt != null) {
                    { sent -> ringOnMap = sent.firstOrNull { it.id == "pick-ring" }?.let { it.lat to it.lon } }
                } else null,
                onLook = { at, reachKm ->
                    val wasOut = zoomedOut
                    zoomedOut = pickerStopsOff(at?.let { reachKm }, zoomedOut)
                    val was = look
                    when {
                        at == null -> look = null
                        zoomedOut -> Unit
                        pickerLookChanged(was, at, reachKm, wasOut) -> look = at to reachKm
                    }
                },
                lookDelayMs = PICKER_LOOK_DELAY_MS,
                status = {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = zoomedOut,
                        enter = fadeIn(tween(200, delayMillis = 60)),
                        exit = fadeOut(tween(120)),
                    ) {
                        Text(
                            T("Zoom in to load stops here", "התקרבו כדי לטעון כאן תחנות"),
                            style = K.type.caption,
                            modifier = Modifier.glassSurface(K.pill(14.dp)).padding(horizontal = K.gap3, vertical = 6.dp),
                        )
                    }
                },
                onTap = { at, proj ->
                    val stop = (if (zoomedOut) emptyList() else stops)
                        .map { it to (proj.point(net.lat[it], net.lon[it]) - at).getDistance() }
                        .filter { it.second <= reach }.minByOrNull { it.second }?.first
                    chosen = when {
                        stop != null -> MapPick.Stop(stop)
                        allowPin -> proj.latLon(at).let { MapPick.Point(it.first, it.second) }
                        else -> null
                    }
                },
            )
            OnMapTop()
            MapShade()
            StopMapHeader(allowPin, onDismiss, Modifier.padding(top = up).onSizeChanged { headerHeight = it.height }, here?.let { (lat, lon) -> { locateTo = MapZoomTo(lat, lon, 16f) } })
            var last by remember { mutableStateOf<MapPick?>(null) }
            if (chosen != null) last = chosen
            androidx.compose.animation.AnimatedVisibility(
                visible = chosen != null,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(spring(dampingRatio = .9f, stiffness = Spring.StiffnessMediumLow)) { it } +
                    fadeIn(tween(140)),
                // Out as it came in, the way it came: sliding down, and fading only on its way, so it's seen going.
                exit = slideOutVertically(spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)) { it } +
                    fadeOut(tween(160, delayMillis = 90)),
            ) {
                Box(
                    Modifier.fillMaxWidth()
                        .padding(bottom = maxOf(bottomCover(), LocalBottomBarInset.current))
                        .padding(K.gap3)
                        .glassSurface(K.rCard)
                        // Consume taps and drags on the card surface so they never pass through to the map underneath.
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                ) {
                    AnimatedContent(
                        targetState = last,
                        contentKey = { p ->
                            when (p) {
                                is MapPick.Stop -> "stop:${p.index}"
                                is MapPick.Point -> "pin:${p.lat}:${p.lon}"
                                null -> "none"
                            }
                        },
                        transitionSpec = {
                            (fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(120)))
                                .using(SizeTransform(clip = false) { _, _ -> spring(dampingRatio = 1f, stiffness = 500f) })
                        },
                        label = "stopPickCard",
                    ) { pick ->
                        if (pick == null) return@AnimatedContent
                        val stopAt = (pick as? MapPick.Stop)?.index
                        val detail = if (stopAt != null) {
                            listOfNotNull(
                                stopDetail(net, stopAt).takeIf { it.isNotBlank() },
                                here?.let { T.iso(distanceLabel(metres(it.first, it.second, net.lat[stopAt], net.lon[stopAt]))) },
                            ).joinToString(" · ")
                        } else {
                            (pick as MapPick.Point).let { pt ->
                                nearestLabel(net, pt.lat, pt.lon).ifBlank {
                                    here?.let { distanceLabel(metres(it.first, it.second, pt.lat, pt.lon)) }.orEmpty()
                                }
                            }
                        }
                        val routes = remember(net, stopAt) { stopAt?.let { net.routesAt(it) }.orEmpty() }
                        val trainEnds = remember(net, stopAt, routes.isEmpty()) {
                            if (stopAt != null && routes.isEmpty() && stopMode(net, stopAt) == Mode.TRAIN) {
                                net.trainDestinationsAt(stopAt)
                            } else emptyList()
                        }
                        Column(
                            Modifier.fillMaxWidth().padding(K.gap4),
                            verticalArrangement = Arrangement.spacedBy(K.gap3),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(K.gap3),
                            ) {
                                if (stopAt != null) {
                                    StopGlyphOrPhoto(net, stopAt, null, thumb = 44.dp, kind = stopMode(net, stopAt))
                                } else {
                                    Box(
                                        Modifier.size(44.dp).clip(RoundedCornerShape(K.rTile)).background(K.fill),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Rounded.LocationOn, contentDescription = null, tint = K.accentInk, modifier = Modifier.size(20.dp))
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(K.gap1)) {
                                    Text(
                                        if (stopAt != null) (if (stopAt in net.name.indices) net.stopName(stopAt) else T("Stop", "תחנה"))
                                        else T("Pinned location", "מיקום מסומן"),
                                        style = K.type.headline,
                                    )
                                    if (detail.isNotBlank()) {
                                        Text(detail, style = K.type.subhead.tabular, color = K.textSecondary)
                                    }
                                }
                                KavIconButton(Icons.Rounded.Close, T("Close", "סגירה"), { chosen = null }, size = 36.dp)
                            }
                            if (routes.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(K.gap1),
                                    verticalArrangement = Arrangement.spacedBy(K.gap1),
                                ) {
                                    routes.take(PICKER_MAX_BADGES).forEach { r ->
                                        LineBadge(net, r, dense = true)
                                    }
                                    val extra = routes.size - PICKER_MAX_BADGES
                                    if (extra > 0) {
                                        Box(
                                            Modifier.fillMaxRowHeight().heightIn(min = 24.dp).clip(RoundedCornerShape(K.rBadge))
                                                .background(K.fill).padding(horizontal = K.gap2),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text("+$extra", style = K.type.subhead.tabular, color = K.textSecondary)
                                        }
                                    }
                                }
                            } else if (trainEnds.isNotEmpty()) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(K.gap2),
                                ) {
                                    LinePlateBadge(null, Mode.TRAIN, plateFor(2), dense = true)
                                    Text(
                                        trainEnds.joinToString(" · ") { T.iso(net.stopName(it)) },
                                        style = K.type.subhead, color = K.textSecondary,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            KavButton(
                                when {
                                    stopAt == null -> T("Use this spot", "בחירת המקום")
                                    onStop != null -> T("View departures", "לוח יציאות")
                                    else -> T("Choose stop", "בחירת התחנה")
                                },
                                onClick = {
                                    when (pick) {
                                        is MapPick.Stop ->
                                            if (onStop != null) onStop(pick.index) else onPick(placeOf(net, pick.index))
                                        is MapPick.Point ->
                                            onPick(Transit.Place(
                                                pointName(pick.lat, pick.lon, net),
                                                nearestLabel(net, pick.lat, pick.lon), pick.lat, pick.lon,
                                            ))
                                    }
                                },
                                wide = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

// The places the rider's trips went to more than once, the most often first and, as often, the latest first. Trips that
// end within 150 m of the latest trip went to one place. Saved shortcuts already have their own tiles.
internal fun frequentPlaces(trips: List<uk.noammm.kav.RecentTrip>, most: Int = 3, exclude: List<Transit.Place> = emptyList()): List<Transit.Place> {
    val groups = ArrayList<MutableList<uk.noammm.kav.RecentTrip>>()
    for (trip in trips.sortedByDescending { it.at }) {
        val same = groups.firstOrNull { group ->
            val p = group.first().to
            metres(p.lat, p.lon, trip.to.lat, trip.to.lon) < 150
        }
        if (same != null) same += trip else groups += mutableListOf(trip)
    }
    return groups
        .map { same -> same.sumOf { it.times } to same.maxBy { it.at } }
        .filter { it.first >= 2 }
        .sortedWith(compareByDescending<Pair<Int, uk.noammm.kav.RecentTrip>> { it.first }.thenByDescending { it.second.at })
        .filter { (_, trip) -> exclude.none { metres(it.lat, it.lon, trip.to.lat, trip.to.lon) < 150 } }
        .take(most).map { it.second.to }
}

// One of the rider's own places in the search: which of its sections it's from, and a saved one's icon.
internal class OwnPlace(val place: Transit.Place, val section: String, val icon: String? = null)

private const val OWN_PLACES = 5

// The first of the searches Google offers that isn't the one typed: for "Azrieli Center" it has no place, only searches, and
// the first of them is "azrieli center".
internal fun otherWords(q: String, offered: List<String>): String? = offered.firstOrNull { !it.trim().equals(q.trim(), ignoreCase = true) }

// The rider's own places that fit the words typed, each word starting one of the place's: the saved ones, then the ones
// they often go to, then the recent, each place once. A word of its name is needed: an address has its town's name too,
// which every place there would answer to.
internal fun ownPlaces(q: String, favourites: List<Favourite>, frequent: List<Transit.Place>, recents: List<Transit.Place>): List<OwnPlace> {
    val need = uk.noammm.kav.data.searchWords(q).map { " $it" }
    if (need.isEmpty()) return emptyList()
    fun fits(p: Transit.Place, vararg names: String): Boolean {
        val name = uk.noammm.kav.data.spacedWords(uk.noammm.kav.data.quoteless(names.joinToString(" ") + " " + p.name))
        val all = name + uk.noammm.kav.data.spacedWords(uk.noammm.kav.data.quoteless(p.detail))
        return need.any { it in name } && need.all { it in all }
    }
    val out = ArrayList<OwnPlace>()
    for (f in favourites) f.place?.let { p -> if (fits(p, f.label, f.name)) out += OwnPlace(f.named(p), "saved", f.icon) }
    val saved = favourites.mapNotNull { it.place }
    fun add(places: List<Transit.Place>, section: String) {
        for (p in places) if (fits(p) && (saved + out.map { it.place }).none { metres(it.lat, it.lon, p.lat, p.lon) < 150 }) out += OwnPlace(p, section)
    }
    add(frequent, "frequent")
    add(recents, "recent")
    return out.take(OWN_PLACES)
}

@Composable
private fun SectionTitle(text: String) = SectionHeader(text, Modifier.padding(horizontal = K.gap4))

@Composable
private fun PlaceRow(p: Transit.Place, here: Pair<Double, Double>?, first: Boolean, last: Boolean, icon: String? = null, way: String? = null, onClick: () -> Unit) {
    // Measured on the phone, from where you are.
    val away = here?.let { metres(it.first, it.second, p.lat, p.lon) }?.takeIf { !it.isNaN() }
    ListRow(
        p.name,
        Modifier.padding(horizontal = K.gap4).groupItem(first, last, inset = K.gap4 + 24.dp + K.gap3),
        subtitle = listOfNotNull(way?.let(::toward), p.detail).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { null },
        value = away?.let { distanceLabel(it) },
        leading = { Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(favouriteIcon(icon), contentDescription = null, tint = K.muted, modifier = Modifier.size(20.dp))
            else PlaceGlyph(p.type, p.mode)
        } },
        onClick = onClick,
        chevron = false,
        // A place's name and address are the search's, shown whole.
        subtitleMaxLines = Int.MAX_VALUE,
        titleMaxLines = Int.MAX_VALUE,
    )
}

@Composable
private fun PlaceGlyph(type: Int, mode: Int) {
    when (type) {
        1 -> ModeGlyph(if (mode >= 0) modeOf(mode) else Mode.BUS, K.muted, 17.dp)
        2 -> androidx.compose.foundation.Canvas(Modifier.size(17.dp)) {
            val w = size.width; val h = size.height; val sw = w * .10f
            drawLine(K.muted, androidx.compose.ui.geometry.Offset(w * .30f, h * .12f),
                androidx.compose.ui.geometry.Offset(w * .18f, h * .88f), sw,
                androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(K.muted, androidx.compose.ui.geometry.Offset(w * .70f, h * .12f),
                androidx.compose.ui.geometry.Offset(w * .82f, h * .88f), sw,
                androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(K.muted, androidx.compose.ui.geometry.Offset(w * .50f, h * .28f),
                androidx.compose.ui.geometry.Offset(w * .50f, h * .48f), sw,
                androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(K.muted, androidx.compose.ui.geometry.Offset(w * .50f, h * .62f),
                androidx.compose.ui.geometry.Offset(w * .50f, h * .82f), sw,
                androidx.compose.ui.graphics.StrokeCap.Round)
        }
        else -> androidx.compose.foundation.Canvas(Modifier.size(17.dp)) {
            val w = size.width; val h = size.height
            drawCircle(K.muted, w * .22f, androidx.compose.ui.geometry.Offset(w * .5f, h * .38f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(w * .11f))
            drawLine(K.muted, androidx.compose.ui.geometry.Offset(w * .5f, h * .58f),
                androidx.compose.ui.geometry.Offset(w * .5f, h * .90f), w * .11f,
                androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}
