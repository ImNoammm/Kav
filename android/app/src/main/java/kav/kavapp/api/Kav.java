package kav.kavapp.api;

import android.content.Context;

/**
 * What Kav gives a native extension. Plain types only: text, numbers, Android's own Context and View. Anything else
 * (location, notifications, the camera, files, the network) the extension does with Android itself: it runs inside
 * Kav, with Kav's permissions.
 */
public interface Kav {
    /** This API's version. A newer Kav keeps every method of an older one. 2: map, provide, home, onSettings, pickPlace, settingsScreen.
     *  3: KavUi's multi-line textField, iconButton and pages. 4: action, kavAction, part, addTicket, hook, hooked, deoptimize, kavClassLoader. 5: prefs, trips, onTrip, widget, refreshWidget, stops, vehicles, departures, addRides, capture, captureBehind, pieces,
     *  plan, switchTrip, alarm, onAlarm, pickFile; newer than Kav 5.5, KavUi's typeface and closeSheet, KavMap's marker beside its
     *  place, allows, onStop, setSettings, plan's stops, switchTrip's off, and a trip event's stops, step.reachAt,
     *  step.boardAt and "reach", drives, openIntent, KavMap's lines and areas under Kav's stops,
     *  nav.banner's eta. */
    int API = 5;

    int apiVersion();

    /** The application's Context. */
    Context context();

    /** This extension's identity ("publisher/name") and Kav's language ("en" or "he"). */
    String id();

    String locale();

    /** API 5. The language the rider reads Kav in: an added language's code, as its maker gives it ("fr", "pt-BR"), else
     *  locale(). For an extension with words of its own in that language; one without them uses locale(), which stays
     *  "en" or "he", the one the rider picked for what isn't in their language. */
    default String language() { return locale(); }

    /** API 5. Rider display settings as JSON: stopNames ("en" or "he"), clock (12 or 24), and locale. */
    default String prefs() { return "{}"; }

    /** API 5. The rider's recent trips, newest first, as Kav's Recent trips list has them: a JSON array of {"from", "to",
     *  "stopovers", "at", "planner"}. Each place is {"name", "detail", "lat", "lon"}; from is null for a trip from where
     *  the rider was; at is when it was searched, in seconds since 1970; planner is the extension that planned it
     *  ("ext:<publisher>/<dataset>"), "" for Kav's. null until the rider allows it on the extension's page. Needs a
     *  contribution with capability "trips.history"; without it, it throws. */
    default String trips() { return null; }

    /** API 5. Told about the trip the rider follows (Start on a trip's page), as JSON text: {"event", "trip", "from",
     *  "to", "step", "eta", "reason"}. event: "start", "step" (the rider moved on to another step), "replan" (a new
     *  route on the way), "eta" (Kav's estimate of when the trip gets there moved to another minute, also with Kav in
     *  the background), "alight" (its estimate of step.alightAt moved to another minute, also in the background; when
     *  both did, right after "eta") or "end" (reason "arrived", or "ended" when the rider ended it before). eta: when
     *  the trip gets there as Kav estimates it now, in seconds since 1970, the trip notification's "Arrive".
     *  step.alightAt: for a ride or a wait, when its ride gets to the stop the rider gets off at, as Kav estimates it
     *  now (as its warning that a change won't work does), in seconds since 1970; null for other steps. step.reachAt: on
     *  a walk, when the rider gets to its end at the plan's pace from where they are; step.boardAt: on a walk to a ride
     *  or a wait, when that bus leaves the stop (its live time when Kav has one), null when canceled; "reach" when
     *  either moved to another minute, right after "eta" and "alight". A trip already under way is told at once, as
     *  "start". Only while the rider allows it on the extension's page; on a thread of Kav's, never the main one. null
     *  stops it. Needs a contribution with capability "trips.follow"; without it, it throws. Each event also has stops:
     *  the trip's stops on the way, as the rider set them, each {"name", "lat", "lon", "stay", "legIndex"}, legIndex the
     *  leg that leaves it. */
    default void onTrip(TripListener listener) {}

    /** API 5. Whether the rider has one of the extension's switches on now, on its page in Settings › Extensions: capability
     *  is "trips.history", "trips.follow", "slot.home", "slot.results", "slot.trip" or "slot.stop". Another one, or one the
     *  manifest has no contribution with, throws. Only its own switches, never another extension's. From any thread. To
     *  take the rider to that page: kavAction("settings.page.open", activity, {"page": "extensions", "extension": id()});
     *  another extension's id opens the list of extensions. Kav 5.5 and older don't have allows (it throws
     *  NoSuchMethodError or AbstractMethodError there), and open the list of extensions for that page. */
    default boolean allows(String capability) { return false; }

    /** API 5. A home screen widget's content, for a widget the manifest declares in "widgets" (with a contribution with
     *  capability "widget.provide"; without it, it throws). Kav owns the widgets on the home screen; the rider places one
     *  and chooses this one for it. Kav asks for its content when it shows, refreshes or the rider opens Kav, on a thread
     *  of Kav's, never the main one, and draws it in its own look. null stops it. */
    default void widget(String id, Widget widget) {}

    /** API 5. Asks Kav to ask a widget of this extension for its content again now (its data changed). From any thread. */
    default void refreshWidget(String id) {}

    /** API 5. Stops from Kav's timetable on the phone. query, as JSON text: {"near": [lat, lon], "name", "mode", "code",
     *  "limit"}, each optional; the stops that match all given, nearest first with near, else by name, at most limit (20
     *  by default, 200 at most; with a mode other than bus, no cap). mode is the GTFS route type of a stop's lines (a
     *  train station 2). Answers a JSON array of {"stop", "code", "name", "nameHe", "nameEn", "city", "lat",
     *  "lon", "mode", "platform"}, name as Kav shows it, nameHe and nameEn the timetable's own in each language (nameEn ""
     *  where it has none; Kav 5.5 and older don't give it), with "metres" when near is given; null until the timetable has
     *  loaded. From any thread. */
    default String stops(String query) { return null; }

    /** API 5. The live vehicles Kav has, as its Live tab and a line's page show them. query: {"line": "<number>"}, every
     *  vehicle on the routes with that number, or {"near": [lat, lon], "km"}, those around a place; both, the line's
     *  nearest the place first. Answers a JSON array of {"key", "plate", "route", "line", "to", "agency", "mode", "lat",
     *  "lon", "bearing", "speed", "at"}, with "metres" when near is given; null when
     *  Kav's live source can't be reached. It asks the network: never on the main thread, where it throws. */
    default String vehicles(String query) { return null; }

    /** API 5. A stop's next departures, as its board in Kav shows them now. query: {"stop": "il.mot/gtfs/stop/<code>",
     *  "limit"} (20 by default, 100 at most). Answers a JSON array of {"line", "to", "mode", "platform", "at", "live",
     *  "cancelled", "vehicle"}, times in seconds since 1970, live null for one with no live time; vehicle the live
     *  vehicle Kav's board shows for it, {"key", "lat", "lon", "bearing", "speed", "at"} (key as vehicles gives it, the
     *  rest only when it said where it was), or null with none; null when Kav doesn't know the
     *  stop or its timetable hasn't loaded. It asks the network: never on the main thread, where it throws. */
    default String departures(String query) { return null; }

    /** API 5. Rides already over, into Kav's ride history (Settings › Paying › Ride history, Home's "This month"): a JSON
     *  array of {"key", "kind", "line", "from", "to", "at", "riders", "band", "price"}, kind "BUS", "TRAIN" or
     *  "LIGHT_RAIL", at in milliseconds, band the fare's reach in km, price in agorot. The same key again updates that ride;
     *  {"key", "removed": true} takes that ride of this extension out (one its pay service cancelled). Kav keeps the key as
     *  "ext:<id()>:<key>", as with addTicket. A key also covers the rides and tickets an extension of the same name left
     *  under that key from another source (a new id() with each bundle file, or a bundle file and then its GitHub source). A ride that isn't
     *  right throws. From any thread. */
    default void addRides(String rides) {}

    /** API 5. A picture of Kav's screen as it shows now, and where its pieces are on it, for an extension that draws over
     *  the screen (the part "screen.overlay"). Needs a contribution with capability "screen.capture"; without it, it
     *  throws. Told on the main thread: the picture, the size of the screen.overlay part's views, with Kav's maps and
     *  what those views draw in it; and pieces, a JSON array of {"x", "y", "w", "h", "kind"}, the box of each piece in
     *  the picture's pixels, kind "button", "field", "card" (a surface with its own background, whole with what it holds),
     *  "text" or "image"; and "cut", the sides ("top", "bottom", "left", "right") where the box is cut off by what holds
     *  the piece (a list's edge it slides past) or by the screen's edge, so its edge there is no edge on the screen; a
     *  whole box has none. Kav 5.2.5 and older don't give "cut". Never a piece's text, and never what is typed:
     *  each field's inside is painted over in the picture. null and "[]" when Kav isn't in front or the picture couldn't be taken. The picture is yours: recycle it
     *  when you're done. From any thread. */
    default void capture(Captured captured) {}

    /** API 5. As capture, and with it behind: the same screen without its pieces, made off the screen, so nothing on it
     *  changes. Where a piece is, what Kav draws behind it there: its background, a theme's background picture, a skin's
     *  top bar or card, its maps; or, where that isn't what shows around the piece (a page of one color), the color seen
     *  most around it. Elsewhere it is the picture as it is. The same size as the picture, and also yours to recycle. The
     *  picture then has only the pieces, each with only what is its own: what of its box is what is behind it (the map,
     *  the background around a button) is clear, as is all that is in no piece. Kav's background, a theme's background
     *  picture and its maps are never in it, also inside a piece's outline (a see-through tile); what is a piece's own is
     *  as Kav draws it, as clear as it is. Drawn over behind, it is the screen. Each piece's box is tight to what is its
     *  own, and a piece with nothing of its own (a box only over the map) isn't given. null, null and "[]" as with
     *  capture. From any thread. */
    default void captureBehind(CapturedBehind captured) {}

    /** API 5. Where the pieces of Kav's screen are now, as capture gives them, without a picture: so cheap that a view
     *  that rides on them can ask on each frame it draws while the screen moves. Asked from a screen.overlay view's
     *  onDraw, they are where Kav draws them in that same frame. Needs a contribution with capability "screen.capture";
     *  without it, it throws. On the main thread only, elsewhere it throws. "[]" when Kav isn't in front. Kav 5.2.5
     *  and older don't have it (it throws NoSuchMethodError or AbstractMethodError there): use capture on those. */
    default String pieces() { return "[]"; }

    /** API 5. Kav's own trip planner, as Kav's search asks it. query, as JSON text: {"from": [lat, lon], "to": [lat, lon],
     *  "at", "way", "settings", "modes", "stops"}: at in seconds since 1970 (0 or none for now), way "d" to leave at it,
     *  "a" to get there by it or "l" for the last way there that night (newer than Kav 5.5), settings the planner settings' four letters (pace s/n/f, walking l/n/m, changes n/f, time at
     *  the stop t/n/r; the rider's own by default), modes the route types (all by default), stops the stops on the way, at
     *  most 3, each {"name", "lat", "lon", "stay"}, stay the minutes there (0 to 60, 0 to pass by; none by default; Kav
     *  5.5 and older ignore stops). Answers {"routes": [...]}, each route as route rules get it with a "ref" Kav keeps
     *  it by for 15 minutes (for "results.add" and switchTrip); no routes when it found none; null when the planner can't
     *  be reached. It asks the network: never on the main thread,
     *  where it throws. A query that isn't right throws. Newer than Kav 5.5, "starts" in place of "from" plans from
     *  several places at once: 1 to 8, each {"from": [lat, lon], "at"} (the soonest the rider can set out from it), way
     *  "d", "a" or "l" (the last way there that night), stops as with from; the answer has each place's best route, with "start"
     *  its index in starts. */
    default String plan(String query) { return null; }

    /** API 5, newer than Kav 5.5. How long drives take, from the server that plans Kav's trips: its roads as for a taxi,
     *  on empty roads (no traffic). query, as JSON text: {"drives": [{"from": [lat, lon], "to": [lat, lon]}, ...],
     *  "road"}: 1 to 50 drives, 1,000 km in all in straight lines; road true for each one's road too. Answers {"drives": [...]}, one for each drive asked, in
     *  order: {"seconds", "metres", "road"} (road an encoded polyline, five decimals, only when asked), or null where the
     *  planner found no way; null as a whole when the server can't be reached or doesn't give drives. It asks the
     *  network: never on the main thread, where it throws. A query that isn't right throws. Kav 5.5 and older don't
     *  have it (NoSuchMethodError or AbstractMethodError). */
    default String drives(String query) { return null; }

    /** API 5. The trip under way goes on with a route plan() gave, from where one of its rides ends, as Kav's own New
     *  route from here does: change, as JSON text, {"ref", "after", "dep", "arr", "start", "walks", "off"}, after the
     *  ride's index in the trip's legs, dep and arr the trip's own as onTrip gives them, start and walks (optional) the
     *  route laid out as for "results.add", off (optional) an earlier stop of that ride to get off at instead (a stop of
     *  its stopList, a minute or more ahead of the bus; Kav 5.5 and older ignore it, so give it only when the trip event
     *  has stops). True when it was switched; false for a ref it doesn't know, another trip, a ride the rider is past, a
     *  route that doesn't start where the rider gets off and end where the trip does (within 500 metres), one whose first
     *  ride leaves before they can be there, one plan() planned through other stops on the way than the ones still ahead,
     *  or Kav's screen not running. Only while the rider allows following trips; needs a contribution with capability
     *  "trips.follow", without it, it throws. From any thread. Newer than Kav 5.5, from a car ride the rider is in: after
     *  the car leg's index and "car" the car going on, as results.add's, from where the rider is to where the route
     *  starts; the car ride keeps its own start and time. */
    default boolean switchTrip(String change) { return false; }

    /** API 5. Wakes Kav at atMillis (milliseconds since 1970), with Kav closed too, and tells onAlarm's listener id once
     *  this extension has started. The same id again moves it; atMillis of 0 or less takes it out. Android may hold it a
     *  few minutes while the phone is idle, and a restart of the phone drops them. At most 20 at a time; more throws. From
     *  any thread. */
    default void alarm(String id, long atMillis) {}

    /** API 5. Told each of its alarms by id, on a thread of Kav's, never the main one. null stops it. */
    default void onAlarm(Alarm listener) {}

    /** API 5. Told once when Kav stops calling this extension's code, with why: "off" (the rider switched it off, or Kav
     *  did), "removed" (it or its source was removed), "blocked" (the security block list) or "update" (a new release of
     *  it replaces this one, and starts at once). What its code started on its own (a notification, a thread, a timer)
     *  keeps going until Kav closes, so stop it here; on "update" the new release can take over what this one showed. On
     *  a thread of Kav's, never the main one: keep it quick, as Kav goes on without waiting for it. Set after Kav stopped
     *  it (from a start() still running), it's told at once. null stops it. Kav 5.5 and older have neither it nor
     *  Stopped: a call to it throws NoClassDefFoundError there, so catch LinkageError. */
    default void onStop(Stopped listener) {}

    /** API 5. Android's picker over Kav's screen: its photo picker when types are all images ("image/*"), else its file
     *  picker for those MIME types (all files when types is null or empty). Told the file chosen as a content:// address
     *  this extension can read with the Context's ContentResolver while Kav runs, or null when the rider closed it. Called
     *  from any thread; told on the main thread. */
    default void pickFile(String[] types, Picked picked) {}

    /** API 5, newer than Kav 5.5. One round button on a search's results, under the button that swaps the start and the
     *  destination (manifest: a contribution with capability "results.button"; without it, it throws). Of the extensions
     *  that set one, the one the rider switched on last has the button. look and tapped are told the search on screen, as
     *  JSON text: {"from", "to", "stops", "at", "way"}, each place {"name", "lat", "lon"} (from with no place of its own is
     *  where the rider is, and null until Kav knows where that is; to null until the rider picks one), stops the places on
     *  the way, at in seconds since 1970 (0 for now), way "depart", "arrive" or "last". Called again when the look should
     *  change (a tap set something up); null takes the button away. Kav 5.5 and older don't have it, nor ResultsButton: a
     *  call throws NoClassDefFoundError there, so catch LinkageError. */
    default void resultsButton(ResultsButton button) {}

    /**
     * A card on one of Kav's screens: "home", "results" (a line under each route of a search's results), "trip" or
     * "stop" (the manifest declares it as a contribution "slot.home", "slot.results", "slot.trip" or "slot.stop"). Kav
     * asks the card for a view each time the screen shows it.
     */
    void card(String on, Card card);

    /** A screen of its own, for a page the manifest declares (opened from its page in Settings › Extensions). */
    void screen(String page, Screen screen);

    /** Its Home body, for a manifest that declares "home.body" and the page "home": shown when the rider chooses it as
     *  their Home. A tab is a screen whose page the manifest marks "tab": true. */
    void home(Screen screen);

    /** Kav's maps: its markers, lines and areas, and its look for Kav's stops. */
    KavMap map();

    /**
     * A hook Kav calls, for a contribution the manifest declares. Input and answer are JSON text:
     *   route rules ("walk.time", "transfer.policy", "results.filter", "results.rank", "results.annotate"): the search,
     *     {"query", "routes", "walks", "transfers"}; the answer is an array, one item for each walk, transfer or route.
     *   "plan.provide": {"from": [lat, lon], "to", "at", "way", "modes", "settings"}; the answer is a plan (Plan v2), or
     *     null for no routes.
     *   "board.stops": {} answered with {"stops", "lines"}; "board.departures": {"stop", "from", "limit"} answered with
     *     an array of departures.
     *   API 5, "results.add": once Kav's own planner's routes are on screen, or it found none, {"query", "routes", "trip"} (query has
     *     "reason": "search", or "replan" for New route from here with the trip under way, and "stops", the stops on the
     *     way still ahead: asked with any only for a contribution that says "stops": true); answered with
     *     [{"ref", "start", "walks", "car"}]: routes from plan() put first, their walks before the first ride from start (in
     *     seconds since 1970) taking the seconds walks gives each; car (optional) a ride in a car before the route,
     *     {"shape", "dep", "arr", "name"}, from where the search starts to where the route does. Within 20 seconds.
     * A route's legs have, from API 5, "liveDep" and "liveArr" (a ride's live times at the stops it's boarded and left
     * at, null without them), "turns" (a walk's turns: {"way", "street", "metres", "lat", "lon"}) and "car" (a ride in a
     * car's {"by", "name"}, kind "car"; null for every other leg).
     * Called on a thread of Kav's, never the main one, within the hook's deadline.
     */
    void provide(String name, Hook hook);

    /** Its settings as the rider set them, as JSON text ({} when it declares none). */
    String settings();

    /** Told each time the rider changes one of its settings, or it changes some itself (setSettings), with all of them
     *  as settings() gives them, on a thread of Kav's, never the main one. null stops it. */
    void onSettings(SettingsChanged changed);

    /** API 5. Changes some of its own settings, as JSON text ({"key": value, ...}, keys its manifest declares), as if
     *  the rider set them on its page: each value as that setting takes it, or none is changed. True when they were
     *  saved; false when a key isn't declared, a value isn't one its setting takes, it changed them 30 times in the last
     *  minute, or Kav stopped it (onStop). Its page shows the new values, its log says what changed, and onSettings'
     *  listener is told as when the rider changes one, but not of a change made while it is being told of one. From any
     *  thread. Kav 5.5 and older don't have it (it throws NoSuchMethodError or AbstractMethodError there). */
    default boolean setSettings(String values) { return false; }

    /** Kav's own place search over the screen, the one the rider plans trips with (suggestions, their saved places, a pick on
     *  the map): told the place chosen, as JSON text ({"name", "lat", "lon"}), or null when the rider closed it. Called
     *  from any thread; told on the main thread. */
    void pickPlace(Picked picked);

    /** Its own settings view, for pickers and looks Kav doesn't have: shown on its page in Settings › Extensions, under
     *  the settings its manifest declares (or alone, with none declared), each time the page shows. args: {}. */
    void settingsScreen(Screen screen);

    /** A line in its log (Settings › Extensions, its page). */
    void log(String text);

    /** Kav's own look: Kav's components as views, and its theme as values. */
    KavUi ui();

    // API 4. Each of these needs "api": 4 in the manifest, and the contribution it names; without them it throws.

    /** Take over an action (manifest: a contribution with capability "action.<name>"): Kav calls it instead of its own, on
     *  the main thread with the screen's Activity. args: JSON text. Return true when you handled it, false to let the next
     *  extension, then Kav, do its own. null removes it. With several on one action, the last switched on goes first. */
    void action(String name, Action action);

    /** Run Kav's own handling of an action yourself, from inside your own handler too: no extension is asked. On the main
     *  thread. */
    void kavAction(String name, Context activity, String args);

    /** API 5, newer than Kav 5.5. A tap for a notification of the extension's own that opens Kav and runs one of its
     *  actions there, as a tap in Kav does: the extensions that hold it first, then Kav's own. name: "pay",
     *  "ticket.open", "stop.open", "line.open" or "settings.page.open", with its args as JSON text as the action is
     *  told them; another name throws. Kav opens even when it was closed, and waits for its extensions to start (6
     *  seconds at most) before it runs the action. Set it as the notification's content intent or as one of its buttons'.
     *  Unlike a tap through a service or a receiver, it opens Kav on Android 12 and newer. For pay and ticket.open
     *  it is kept by Android with the notification; for the others, Kav keeps the action while it runs, and a tap after
     *  Kav was closed opens Kav only. From any thread. Kav 5.5 and older don't have it (it throws NoSuchMethodError or
     *  AbstractMethodError there). */
    default android.app.PendingIntent openIntent(String name, String args) { return null; }

    /** Add a view before or after one of Kav's screen parts, or replace it (manifest: capability "part.<name>"). where:
     *  "before", "after" or "replace". The view is asked for each time the part shows, on the main thread; about: JSON
     *  text of what the part shows. Returning null from a replace shows Kav's own. null removes it. */
    void part(String name, String where, Card card);

    /** A ticket into Kav's own tickets and ride history, as JSON text (docs/native.md has its fields). From any thread. The
     *  same key again updates it. It stays when the extension is switched off or removed, until it ends. */
    void addTicket(String ticket);

    /** Hook one of Kav's (or Android's) methods (manifest: capability "hooks"). before runs first and may set a result to
     *  skip the original; after runs after it and may change the result. Either may be null. Returns an Unhook, or throws
     *  when the method can't be hooked. Every hook is removed when the extension is switched off or blocked. */
    Unhook hook(java.lang.reflect.Member method, MethodHook before, MethodHook after);

    /** The same, by the function's name, as the manifest's "hooks" lists it: className, method ("<init>" for a
     *  constructor) and its parameter types ("int", "java.lang.String", "int[]"). When this Kav has no such function,
     *  or can't hook it, nothing is hooked and nothing is thrown: Kav writes it in the extension's log and says on its
     *  row that it needs an update for this Kav. hooked tells whether it took. */
    Unhook hook(String className, String method, String[] params, MethodHook before, MethodHook after);

    /** Whether this extension has a hook on that function now. */
    boolean hooked(String className, String method, String... params);

    /** A method that may have inlined a small one you hooked (R8 inlines small methods in Kav's release builds), run as
     *  written again so your hook is reached. True when it was done. */
    boolean deoptimize(java.lang.reflect.Member method);

    /** Kav's own ClassLoader, to find its classes by name. */
    ClassLoader kavClassLoader();

    /** A card's view, made each time its screen shows it. about: what the screen shows, as JSON text: the trip, or the
     *  result's route ({"trip": the route as route rules get it}), or the stop ({"stop": "<ref>", "name": "..."}); {} on
     *  Home. A results card that has nothing to say for a route makes no view (null). */
    interface Card {
        android.view.View create(Context context, String about);
    }

    /** A screen's view. args: the page's arguments, as JSON text. */
    interface Screen {
        android.view.View create(Context context, String args);
    }

    /** API 5. A trip event (onTrip), as JSON text. */
    interface TripListener {
        void trip(String event);
    }

    /** API 5. A home screen widget. content: its content as JSON text (docs/native.md has its fields), asked with args,
     *  {"widget", "rows", "width", "height"}: rows is how many fit, width and height its size in dp. Answer within 3
     *  seconds; Kav shows the last content it showed until then, and when it fails. tapped: a tap on a part whose action
     *  is {"call": "<name>"}, told {"widget", "call", "row"}; Kav asks for the content again after it. */
    interface Widget {
        String content(String args) throws Exception;

        default void tapped(String tap) throws Exception {}
    }

    /** API 5. Kav's screen as capture took it: its picture, or null, and its pieces as JSON text. */
    interface Captured {
        void captured(android.graphics.Bitmap picture, String pieces);
    }

    /** API 5. Kav's screen as captureBehind took it: its picture and the same screen without its pieces, or null and null,
     *  and its pieces as JSON text. */
    interface CapturedBehind {
        void captured(android.graphics.Bitmap picture, android.graphics.Bitmap behind, String pieces);
    }

    /** API 5. One of its alarms (alarm), by its id. */
    interface Alarm {
        void ring(String id);
    }

    /** API 5. Kav stopped calling this extension's code (onStop), and why. */
    interface Stopped {
        void stopped(String reason);
    }

    /** Its settings, all of them, as JSON text, after the rider changed one. */
    interface SettingsChanged {
        void changed(String settings);
    }

    /** The place the rider chose, as JSON text, or null. */
    interface Picked {
        void picked(String place);
    }

    /** A hook's answer to its input, both JSON text. */
    interface Hook {
        String call(String input) throws Exception;
    }

    /** API 5. The results' round button (resultsButton). look: how it looks for this search, as JSON text, {"icon": one of
     *  Kav's icon names, "label": its words for screen readers, "on": true for its icon in the accent color}, or null for no button
     *  on this search; asked on the main thread each time the search changes or resultsButton is called again, so keep it
     *  quick. tapped: a tap on it, on the main thread with the screen's Activity. */
    interface ResultsButton {
        String look(String search) throws Exception;

        void tapped(Context activity, String search) throws Exception;
    }

    /** An action taken over: true when it was handled. activity: the screen's. */
    interface Action {
        boolean run(Context activity, String args);
    }

    /** Told each call of a hooked method, before or after the original runs. */
    interface MethodHook {
        void call(Call call) throws Throwable;
    }

    /** One call of a hooked method. Setting a result or an error in before skips the original. */
    interface Call {
        /** The object the method was called on; null for a static method. */
        Object thisObject();

        /** Its arguments, which before may change. */
        Object[] args();

        Object result();

        void setResult(Object result);

        Throwable error();

        void setError(Throwable error);

        /** The original method, with these arguments, without the hooks. */
        Object callOriginal(Object... args) throws Throwable;
    }

    interface Unhook {
        void unhook();
    }
}
