# Kav's server API

Everything the app asks a Kav server, version 1. Kav's own server is `server/live.py`, and a copy of it runs as
described in [server/selfhost](selfhost/README.md). A server written another way works with the app as long as it
answers these. A change that breaks them goes to `/live/v2/`.

The parts you can swap without writing a whole server have guides of their own:
[a planner](PLANNER.md), [a predictor](PREDICTOR.md) and [a live source](LIVE.md).

Tel Aviv-Yafo Municipality publishes the Na'im weekend lines, and Ramat Gan Municipality and HopOn publish Sababus's timetable and live reports. Na'im routes start at 9,000,000. Sababus routes start at 10,000,000, with operator 9500.

## Who may use a server

`GET /live/v1/status` answers anyone on a copy, and says how to sign in, as `"access"`:

- **`key`** (Kav's own server): requests are signed with the app key or an individually issued client key.
- **`accounts`** (a copy's default): a person signs each phone in once, and the phone signs every request with a token
  of its own.
- **`open`**: no signing at all. Each address may make 120 requests a minute, and gets 429 past that. The address is
  the one the connection comes from, or, when that's a private-network address (a proxy on the server's own network,
  such as the self-hosted `https` service), the last address in its `X-Forwarded-For` header.

### Signing

A signed request has the header

```
X-Kav: <slot>.<mac>
```

- `slot` is the current ten-minute window, `floor(unix seconds / 600)`.
- `mac` is the first 32 hex characters of `HMAC-SHA256(key, "<slot>:<path>")`, where `<path>` is the URL-decoded path
  without the query, starting with `/`.
- `live.py` takes a slot up to three hours off, for phones whose clocks are wrong.

On Kav's server, Android fork builds can set an issued client key as `kav.liveKey` in `android/local.properties`.
Other clients, including iOS, sign requests to `https://api.kavapp.link` with that same format. Use the entire key as
UTF-8 bytes, including its prefix, and omit `X-Kav-Device`. A refused request gets 404.

Named keys cover the transit endpoints below and trip sharing. They have their own request limits, which reset at
the next UTC minute and day or when the server restarts. Keep them out of source control. They are separate from keys
for `dev.kavapp.link`, which serves live vehicles and arrivals.

On a server running in `key` mode, set `APP_KEYS` to a private JSON file path. With Docker Compose the default is
`/private/app-keys.json`, backed by `./private/app-keys.json` on the host. The file is loaded when it changes.
Manage it from the host with `python3 server/appkeys.py <file> add <name> <note> [per_minute per_day]` (defaults
120 and 20,000), `list`, `limit <name> <per_minute> <per_day>` and `revoke <name>`.
The `add` command prints the credential once. Capture it in a file readable only by the intended operator.

### Signing a phone in

```
POST /live/v1/auth/login
{"username": "...", "password": "...", "device": "<phone model>"}
or {"invite": "<code from an invite QR>", "device": "<phone model>"}

→ 200 {"device": "<id>", "token": "<secret>", "user": "<username>", "admin": false}
→ 401 {"error": "<why, in words for the person>"}
→ 429 {"error": "..."} while the username is paused (five wrong passwords in a row pause it for 15 minutes)
```

From then on, the phone signs each request with its **token** as the key, and says which phone it is:

```
X-Kav-Device: <id>
```

The token never travels again. `POST /live/v1/auth/logout`, signed, revokes it. When a signed request is refused, the
phone has been signed out (by the person, or by an admin on the setup page), and the app asks to sign in again.

An invite works once, for 7 days. The setup page shows it as a QR code:

```
kav://server?address=<host>&invite=<code>
```

On an open server the QR carries only the address.

## Addresses

All under `/live/v1/`, all `GET` unless said, all JSON.

| Path | What it answers |
|---|---|
| `status` | What the server is set up for and whether each part works |
| `bus/<plate>` | What kind of bus that is, by the plate at the end of its vehicle id |
| `area/<south>,<west>,<north>,<east>` | Every vehicle in that box, for the Live map |
| `stops/<code>,<code>,...` | Arrivals at those stops, for stop boards |
| `follow/<route>,<route>,...` | The vehicles on those routes, for a trip under way |
| `line/<number>` | The vehicles on every route with that line number |
| `shape/<route>` | A route's road |
| `late/<route>,<route>,...` | How late those routes usually run against the timetable, up to 16 at once |
| `plan/...` | Trip routes: see [Plan](#plan) |
| `drive/...` | How long drives take, up to 50 at once: see [drive](#drive) |
| `busy/<route>,<route>,...` | How busy those routes usually are at each hour of the week, from Rav-Kav taps, up to 16 at once |
| `from/...` | The best route on from each of several places: see [From several places](#from-several-places) |
| `bundle/manifest.json`, `bundle/manifest.json.sig`, `bundle/il.kav.gz`, `bundle/names...` | The week's timetable the app downloads, and names in Arabic and Russian: see [bundle](#bundle) |
| `alerts/he`, `alerts/en` | Israel's line alerts with every notice, in Hebrew or English: see [alerts](#alerts) |
| `translate` (`POST`) | Notices the phone got from Google, in English: see [translate](#translate) |
| `auth/login`, `auth/logout` (`POST`) | Signing a phone in and out, on a server with accounts |

Route ids and stop codes are the Ministry of Transport's own: GTFS `route_id` and `stop_code`, both numbers.

A request whose headers and body have not all arrived within 30 seconds of its first byte is cut off.

### status

```json
{"ok": true, "at": 1793900000, "vehicles": 4543, "source": "main",
 "planner": true, "predictions": true, "timetable": "2026-11-07", "bundleKey": "<base64>",
 "api": 1, "capabilities": {"live": true, "planner": "otp", "predictions": true, "links": true},
 "access": "accounts", "alerts": "gtfsrt"}
```

- `ok`: the live snapshot is fresh. `at`: when it was taken. `vehicles`: how many it has. `source`: `main` or `backup`.
- `planner`: whether the planner answers with a timetable that hasn't run out. Left out when the server has none.
- `predictions`: whether Kav's own arrival times (or yours) are fresh and say nothing is wrong.
- `timetable`: the first day of the week's timetable it hands out.
- `bundleKey`: the public half of the key that timetable is signed with, on a copy, for the app to pin.
- `alerts`: where its [line alerts](#alerts) come from, `gtfsrt`, once it has a list. Left out when it has none.
- `capabilities`: what the server is set up for, whether or not it works right now. `planner` is `"otp"`, `"own"` (a
  planner at `PLAN_URL`) or `null`. The app hides what a server isn't set up for.

### area, follow, line

```json
{"at": 1793900000, "next": 1793900015, "v": [[...], ...], "lines": {"10966": [...]}}
```

- `next`: when to ask again, unix seconds.
- Each vehicle in `v`: `[journey, lat, lon, reported, bearing, speed]`. `journey` is
  `<route>_<first departure>_<vehicle>` as the ministry names them, `reported` is unix seconds, `bearing` is degrees
  (or null), `speed` is km/h (or null). The route is the journey's first part.
- `lines`: the routes in it, as in [Plan](#plan).

`area` answers 400 for a box more than 0.4 degrees a side (a city or so). `area` and `line` answer 503 while there's no
fresh snapshot.

### stops

```json
{"at": 1793900000, "next": 1793900015, "waiting": 60, "a": [[...], ...], "past": [[...], ...], "lines": {...}}
```

Each arrival in `a` starts with these, in this order:

```
[stop, route, journey, line number, first departure, timetable time, expected time,
 lat, lon, reported, bearing, speed, place on the trip, platform]
```

Times are unix seconds, 0 when unknown. The position is null when the vehicle isn't reporting one. The platform is a
train's, once the operator has given it. More fields can follow these; a client reads the ones it knows.

A bus on its way that Kav times itself is given half a minute sooner than Kav expects it, so that a rider who goes by the
time shown misses fewer buses.

`waiting`: a bus that hasn't set out yet (no position, and a timetable time) has as its expected time when its line has
usually got to the stop, given this many seconds sooner for the same reason. Kav's stop pages show that time only from a
server that sends this field, and the timetable's from any other. A server from before Kav 6.0 doesn't send it.
A bus that has just set out keeps that time until Kav has one of its own for it, at most a minute and a half after its
first departure. A bus that went quiet or is far off its road comes at the timetable's time, not sooner.

`past`: the buses that have gone by one of the stops up to ten minutes before their timetabled time there, or whose time
there was in the last ten: `[stop, route, first departure, timetabled time there]`. The ministry's list drops a bus once
it has left, so a client that has the timetable too would show its trip as still to come. Buses only, and only once the
bus was seen past the stop. A server from before December 2026 doesn't send it.

### bus

`{"made": "2026-11-14", "bus": {"size": "articulated", "seats": 49, "year": 2020, "power": "diesel"}}`

From the Ministry of Transport's daily file of the operators' buses (data.gov.il, dataset `bus_fleet`), checked each
morning. `size`: `bus`, `articulated`, `midibus` or `minibus`; `power`: `diesel`, `electric` or `gas`; a field the file
doesn't give isn't there. The plate is the last part of a vehicle id, digits only; it isn't said back. 404 when the bus
isn't in the file (`{"error": "not in the fleet file"}`), 503 before the first file and when it was last checked more
than 14 days ago (`{"error": "fleet out of date", "made": ...}`). The file says nothing of a bus's accessibility.

### late

```json
{"made": "2026-11-13", "from": "2026-10-23", "to": "2026-11-11", "days": 20, "early": 60, "late": 300,
 "routes": {"7020": {"morning": {"late": 465, "on": 329, "runs": 90, "days": 15}, "all": {...}}}}
```

Figured each morning from the server's own recorded passings against the ministry's timetable of each day. `made`: the
day they were figured; `from` and `to`: the first and last day they come from, `days` how many of those (a day is
judged once its passings and the next day's are complete, so `to` is two days back). By band of the week, by when a trip
sets out: Sunday to Thursday `morning` (6 to 9), `midday` (9 to 14), `evening` (14 to 19), `night` (19 to 6); `friday`;
`saturday`; and `all` of them. In each: `late`, the median lateness at its stops in seconds (early below 0); `on`, per
thousand passings from `early` seconds early to `late` seconds late; `runs` and `days` behind it. A band is there only
with 60 runs on 3 days or more; a route without any isn't there. 503 before the first figures, and when the last were
made more than 3 days ago (`{"error": "lateness out of date", "made": ...}`).

### busy

```json
{"made": "2026-11-14", "from": "2026-10-01", "to": "2026-10-31",
 "routes": {"2532": {"weekday": "000003222222122222221111", "friday": "100003222222221200000000", "saturday": "000000000000000000221111"}}}
```

From the Ministry of Transport's count of Rav-Kav taps by line, direction and hour of each day of a month (data.gov.il,
dataset `tikufim-2021`), asked each morning and fetched when the file changes. `from` and `to`: the month counted;
`made`: the day the levels were last told from it. By kind of day (`weekday` Sunday to Thursday, `friday`, `saturday`), an
hour a character from 00 to 23, by the taps per trip on the road in that hour against that kind of day's three highest: `3`
one of its busiest hours (8 in 10 of them or more, and among that day's 4 highest hours, never more than a third of the
hours told), `1` one of its quieter (under half), `2` about average, `q` a day whose three highest are under 15 taps a trip,
`0` too little to say (under 20 taps a day or a trip on the road, or a kind of day with under 4 such hours). Fridays and
Saturdays count only the days on the clock (summer or winter time) of the server's saved timetables of that kind of day,
Shabbat coming an hour earlier on winter time; with under 3 such days in the month, that kind of day isn't there. Taps are
boardings, not riders on board: never how full a bus is. All ways of a line and direction share its levels; trains and the
light rail have none. A route without levels isn't there. 503 before the first levels, and when the month ended more than
75 days ago (`{"error": "crowding figures out of date", "to": ...}`).

### shape

`{"route": 10966, "shape": "<polyline>", "profile": {"cell": 100, "steps": "<base64>", "share": "<base64>"}}`. 404 when
the route has no shape, 503 before the timetable is loaded. With `"soon": true` the profile is still being worked out and isn't
in this answer: ask again a few seconds later.

On Kav's server the lines of buses and trains, here and in trips, are matched to the roads and tracks of
[OpenStreetMap](https://www.openstreetmap.org/copyright): © OpenStreetMap contributors,
[ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Where a bus line has no match, it is the ministry's.

`profile` is there once the server has seen enough of the route's vehicles ([each route's pace](LIVE.md#each-routes-pace)):
how long they usually take over each `cell` metres of the road, for the app's estimated live location. `steps` is a byte
a cell, in quarter seconds (0 when not known): Sunday to Thursday, then Friday, then Saturday, each by the hour bands
from 0, 6, 10, 15 and 19 o'clock of a trip's first departure (Israel time), and in each band cell by cell from the road's
start. Without it the app places the vehicle by the timetable and its last reports.

`share` comes with it once the vehicles' speeds were reported: how much of that usual time a vehicle covered by its
first report 45 s or more later against what the app's estimate assumed, by how it was going at its last report:
standing (speed 0), standing 80 s or more at one spot, under 20 km/h, faster. A byte each, 64 being the usual pace (0
when not known): first the four over the whole road, then each of them cell by cell. Without it the app keeps to the
usual pace.

### bundle

The app's timetable for the seven days from today, which phones take in place of the week they shipped with.
`manifest.json` is `{"format": "KAV6", "from": "<first day>", "days": 7, "sha256": "<of il.kav.gz>", "size": <bytes>}`.
`manifest.json.sig` is its ECDSA P-256 SHA-256 signature, base64, made with the server's own key (its public half is
`bundleKey` in `status`). `il.kav.gz` has the manifest's sha256 as its ETag, and answers 304 to a phone that has it.

Beside it are the names of stops, stations, towns and lines' ends in Arabic (the ministry's) and Russian (train stations
and towns only), which only a phone set to one of them fetches: `names-ar.gz` and `names-ru.gz`, one name a line, the
Hebrew, a tab and the other. `names.json` is `{"format": "KAVNAMES1", "names": {"ar": {"sha256": "...", "size": <bytes>}}}`,
and `names.json.sig` its signature, made as the manifest's is. A server built before them answers 404.

### alerts

Israel's whole list of line alerts, with every notice in it, for the phone to find its own lines in: the server never
learns which lines anyone rides (`server/alerts.py`, from a GTFS-Realtime feed, [self-hosting](selfhost/README.md#line-alerts)).
Gzipped for a client that takes it (Android's does), about 70 KB.

```json
{"at": 1794226400, "lang": "en", "source": "gtfsrt",
 "lines": [{"name": "קניון עופר/הורדה-פתח תקווה<->ת. מרכזית פתח תקווה-פתח תקווה-1#", "category": 4, "label": "Delays",
            "ids": ["3162118693", "3162118694"], "skips": {"3162118693": [33001]}}],
 "notices": {"3162118693": {"category": 3, "label": "Detour", "title": "...", "body": "...", "html": false,
                            "from": 1608841800, "to": 1608850800, "url": "https://www.afikim-t.co.il",
                            "detour": {"skipped": [33001], "added": [33002, 33003]}}}}
```

- `lines`: each way of a line with an alert, by the ministry's own name for it (GTFS `route_long_name`, the way the app
  names it too), the worse `category` of its alerts (4 a disruption, 3 a change of service) with its `label`, and the
  ids of every alert on it. `skips`: by alert, the stop codes this way surely passes by whenever the alert is in force.
  Left out when the alert may mean only some hours, days or lines, so the app says "doesn't stop here" by this alone.
- `notices`: each alert once. `html`: the body is HTML (the English list has plain text).
  `from` and `to` are unix seconds, 0 when open; `periods`, when there are several (each night of a week's works), has
  each one's. `detour`, when the source says: the stop codes not served, on any line at any of its hours, and the ones
  added. `label` is the kind in Kav's own words, or the source's.
- In English, a notice not translated yet comes in Hebrew; the server translates it within a minute or two.

404 when the server has no alerts source, 503 before its first list is in. The app asks at most every ten minutes, and
only while a screen with rides is open.

### translate

`POST /live/v1/translate`, signed, with `{"texts": ["...", ...]}` (up to 20 texts of up to 4000 characters each) answers
`{"texts": [...]}` in English, in the same order. The app sends it the notices it fetched itself, from Google,
when Kav is in English; they're public alerts, and nothing of the trip comes with them. It uses the same translator and
store as the English alert list. Texts it has already translated answer at once. 400 for texts out of bounds; 503
`{"error": "busy"}` when a text needs the translator and it stays busy with other texts for more than 5 seconds, or the
English isn't all in within 12 seconds of the request, the translator's name lookup and connection included (what was
done is kept, so asking again is quicker); 502 when the translator doesn't answer; 404 on a server without a translator.
What phones ask for is kept for later requests: at most 5,000 texts and 16 million characters of their English, the
oldest going first, and a text longer than that is answered but not kept. The alerts' own translations are kept.

### drive

```
GET /live/v1/drive/<from lat>,<from lon>,<to lat>,<to lon>[;<from lat>,<from lon>,<to lat>,<to lon>...][/road]
```

How long each drive takes on the planner's roads, as for a taxi to the station, with no traffic: up to 50 drives,
`;` between them, and `/road` for each one's road too. `{"drives": [{"seconds": 342, "metres": 5708, "road":
"<polyline>"}, null]}`, one for each drive asked, in order, `null` where the planner found no way; `road` only with
`/road`. For extensions that plan with a car (Kav.drives). Asked in their own turn, two requests at once, apart from
the trips': a request waits up to 4 seconds for its turn, then is answered 503 `busy`. 400 for a place outside the
timetable's area or drives over 1,000 km in all (in straight lines), 404 on a server with no planner of its own, 502 when the planner didn't answer.

## Plan

```
GET /live/v1/plan/<from lat>,<from lon>,<to lat>,<to lon>/<unix seconds><way>[/<modes>][/via/<lat>,<lon>[,<minutes>][;<lat>,<lon>[,<minutes>]...]][/as/<settings>]
```

- `<way>`: `d` leave at the time, `a` arrive by it, `n` leave now, `l` the last way there that night.
- `<modes>`: the GTFS route types allowed, comma-separated (`0` light rail, `2` train, `3` bus, ...). All when left out.
- `via`: up to three places to pass on the way. `<minutes>` (optional, up to 999): how long to stay at the place; the
  route on leaves it that much after getting there, at the soonest. Left out, the place is only passed.
- `as`: the rider's planner settings, one letter each, in this order (up to 8 letters, letters or digits):
  1. walking pace: `s` slow (1 m/s), `f` fast (1.6 m/s);
  2. walking: `l` less (a minute on foot counts twice), `m` "I don't mind walking" (counts half);
  3. changes: `f` fewer (each change counts twice);
  4. time at the stop: `t` tight (no spare time before the bus, half a minute at a change), `r` relaxed (a minute and a
     half before the bus, three at a change);
  5. vehicles: `a` only those the ministry's timetable marks wheelchair accessible. Trains have no mark and stay. No routes
     with a bike, and walks go round stairs where there's a way. The answer then has `"marked": true`: one without it is
     from a server that doesn't know the letter, and its routes aren't chosen for it (see `access`).

  Pace and time at the stop go to the planner. Walking and changes are weighed in Kav's list only (the planner is asked
  as for the usual): the usual's list in the rider's order, and at most one more route, the one the rider's weights find
  cheapest in the same answers. The first route is the usual's first route unless another walks at most 15 minutes more
  in all (with `l`, at most a minute more) and either gets there no later, or at most 8 minutes later saving a change
  (`f`, `m`) or over a minute on foot (`l`). Arriving by a time, later is setting out earlier.

  `n`, any other letter, or a letter left out is the usual for that setting, and `/as/nnnn` or no `as` at all plans as
  before. With `t`, a route the server's chance tables give less than an even chance of making every bus is tagged
  `likely_missed`. A server from before settings answers 404 to a path with them: ask again without.

The answer, which a [planner of your own](PLANNER.md) gives in the same shape:

```json
{
  "it": [
    {
      "dep": 1793900000, "arr": 1793902100,
      "tags": ["least_walking"],
      "legs": [
        {"k": "w", "dep": 1793900000, "arr": 1793900300, "m": 350, "shape": "<polyline>",
         "turns": [["DEPART", "Herzl", 120, 32.07, 34.78], ["RIGHT", "Kaplan", 230, 32.071, 34.781]]},
        {"k": "r", "line": "10966", "trip": "30027349", "dep": 1793900400, "arr": 1793901900,
         "sdep": 1793900400, "first": 1793899800, "live": true, "head": "Tel Aviv University",
         "stops": ["21345", "21360", "21402"], "shape": "<polyline>",
         "next": [[1793900900, "30027350"], [1793901500, "30027351", 1]],
         "alts": [{"line": "10970", "trip": "...", "dep": 1793900700, "arr": 1793902000, "...": "..."}]}
      ]
    }
  ],
  "stops": {"21345": ["21345", "Dizengoff Center", 32.0754, 34.7749, ""]},
  "lines": {"10966": ["8", "Tel Aviv University", "Tel Aviv", "Dizengoff Center", "Tel Aviv", 5, 3, "long name"]},
  "agencies": {"5": "Dan"},
  "errors": []
}
```

- **`it`**: the routes, in the order to show them. Next to a route that starts or ends with a walk of 1.2 km or more there may
  be the same route with a bus for most of that walk.
  - `dep` and `arr`: unix seconds.
  - `tags`: why a route stands out (`least_walking`, `low_transfer`, `after_shabbat`, `likely_missed`, and the like). May be
    empty.
  - `sec` (optional): the section a route belongs to, by the app's ids: 3 the timetable card, 521 walking or cycling all
    the way, 522 transit with a bike, 1461 East Jerusalem's operators, 1561 the taxi card, 1581 a taxi to transit. Left
    out for the main list.
  - `access`: whether every line of the route, the other lines offered included, is marked wheelchair accessible in the
    ministry's timetable. `false` for a route with a train, which has no mark. It says nothing of stops and walks.
  - `fare` (optional): the route's regular fare in agorot paying in an app, the ministry's fares added up as the price
    control order has it (changes within 90 minutes on the fare up to 15 km included, and a day pass where that is
    less). Left out where any of it is unsure. `singles` beside it: the single fares added up, where a day pass made
    `fare` less.
- **A leg's `k`**:
  - `w` walk: `m` is metres. `im` and `is` (optional), for a walk through a train or light rail station: its metres on
    the station's paths, and the station's own seconds there (from its entrance to its platforms), which the walk's
    time holds besides its metres on the street. `turns` (optional) are `[direction, street, metres, lat, lon]`, from
    OpenTripPlanner's walking steps.
  - `b` cycle, `t` taxi (with `m`, and `from` and `to` as `[lat, lon]`), `x` waiting for the taxi to come.
  - `via` (optional, on any leg): the first leg on from a place on the way, with which place it is, counted from 1.
    The rider is at the place from the end of the leg before to this leg's `dep`. `stay` beside it: the seconds they
    asked to stay there.
  - `r` ride: `line` is a key in `lines`. `stops` are keys in `stops`, from where it's boarded to where it's left.
    `sdep` is the timetable's departure, `first` is when the trip left its first stop (how the app finds the vehicle),
    `live` means the times are live, `head` is the destination shown on the vehicle.
  - A ride's optional extras: `next`, the line's next departures from the same stop, each `[unix seconds, trip]` with a
    `1` after them when it's live. `before`, its earlier ones since the time asked about, in the same form. `alts`, the
    other lines from the same stop to the same stop, each a ride with its own `next` (and `before`), `arr` null where
    the planner didn't say.
- **`shape`**: a Google-encoded polyline, precision 5.
- **`stops`**: `[code, name, lat, lon, platform]`.
- **`lines`**: `[number, destination, destination's city, origin, origin's city, agency id, GTFS route type, long name]`.
- **`agencies`**: the operators' names, by agency id.
- **`errors`**: OpenTripPlanner's routing error codes (`NO_TRANSIT_CONNECTION`, `OUTSIDE_SERVICE_PERIOD`, ...). Empty when
  there are none.

## From several places

```
GET /live/v1/from/<lat>,<lon>,<unix seconds>[;<lat>,<lon>,<unix seconds>...]/<to lat>,<to lon>/<unix seconds><way>[/<modes>][/via/<lat>,<lon>[,<minutes>][;...]][/as/<settings>]
```

For an extension that plans with a car (a ride from a friend, park and ride; Kav.plan's `starts`): up to 8 places,
each with the soonest the rider can set out from it, and one destination. `<way>`: `d` leave from each place at its
own time (the path's time isn't used), `a` arrive by the time, `l` the last way there that night. `<modes>` and `as`
and `via` (up to 3 places on the way, each with the minutes to stay there) as for [Plan](#plan). Planned in one trip's
turn, a planner question for each place, at most four at once; with places on the way, only the way to the first of
them is asked for each place, and the rest of the way once for all of them; leaving at a time (`d`), the places' times
are then at most 4 hours apart.

`{"from": [<answer>, null, ...]}`, one for each place in order: a [Plan](#plan) answer with that place's best route,
the cheapest as Kav's list weighs routes (a sixth of the wait for its first line's next bus added), leaving the place no
sooner than its time, or `null` where there is none or the planner didn't answer for it in time. Only routes that ride.
400 for a place outside the timetable's area or times too far apart, 404 on a server with no planner of its own, 503 `busy` as for a trip, or
when the planner answered for no place.

## Trip links

Not under `/live/v1/`: these are the addresses links are made on.

| Path | What it answers |
|---|---|
| `POST /api/share` (signed as above) | `{"trip": {...}, "days": 3 \| 7 \| 30, "card": "<base64 JPEG>"}` → 201 `{"url": "https://<server>/<code>", "expiresAt": <unix seconds>}` |
| `GET /api/share/<code>` (anyone) | The trip as it was shared, or 410 once it has expired |
| `GET /<code>` (anyone) | The trip's page, which opens it in Kav or the rider's own transit app |
| `GET /t/<code>.jpg` (anyone) | The card a chat shows with the link |

The trip's `data` is the app's own, `from` and `to` are `"<lat>,<lon>"`. A code is 7 letters and digits. The app opens a
copy's links as `kav://trip?host=<server>&id=<code>`.

Each share makes a link of its own, the same trip shared again too, and never changes another link. A card is a JPEG of
up to 200 KiB; a bigger one is refused with 400 (the app then shares the trip without it). New links can be refused
while links already made keep opening: 503 `{"error": "too many new trip links just now; try again in a few minutes"}`
when the allowance for all riders together is spent (60 links and 8 MB an hour, up to 20 links or 4 MB at once, refilled
as the hour goes; a restart of the server fills it again), and 507 `{"error": "no room for new trip links"}` when the
server keeps 50,000 links, or its file would pass 6 GiB, or its disk is down to its last 5%.

## Live trips

A trip under way shared with Share live: whoever has its link follows it until the rider arrives. The phone locks the
trip and each update (AES-256-GCM, a 12-byte IV before the ciphertext, base64url) with a key it puts only in the link,
after its `#`, which browsers never send. The server keeps and hands out only what it can't read.

| Path | What it answers |
|---|---|
| `POST /api/live` (signed as above) | `{"plan": "<locked trip>", "until": <unix seconds>}` → 201 `{"id": "<16 letters and digits>", "token": "...", "until": <unix seconds>, "url": "https://<server>/f/<id>"}` |
| `POST /api/live/<id>` (`X-Kav-Live: <token>`) | `{"status": "<locked update>", "plan": "<locked trip>", "until": <unix seconds>}`, `plan` and `until` when they change → 200, 404 once it's gone, 429 within 3 seconds of the update before, or 20 of the last `plan` |
| `POST /api/live/<id>/end` (`X-Kav-Live: <token>`) | Ends it at once → 200, or 404 |
| `GET /api/live/<id>` (anyone) | `{"plan", "mark", "status", "at", "until", "now"}`: `status` is the newest update (null before the first, and after a restart until the next), `at` when it came, `mark` changes when `plan` does; 410 once it's gone |
| `GET /api/live/<id>/now` (anyone) | The same without `plan`, for asking again |
| `GET /api/live/<id>/line/<route>` (anyone, while the trip is on) | The route's buses in the server's last snapshot, in the form [follow](#area-follow-line) answers; the page picks its rider's bus from them. 429 past 240 a minute for one trip |
| `GET /f/<id>` (anyone) | The trip's page; it reads the key after the `#` |

The trip is what `POST /api/share` takes as `trip`, locked with the additional data `kav-live-plan`. An update, locked with
`kav-live-status`, is `{"v": 1, "at", "kind", "step", "leg", "eta", "place", "line", "mode", "me": [lat, lon], "bus": {"lat",
"lon", "at", "route", "journey"}, "off", "end"}`, each where it applies: `kind` is the step's (`start`, `walk`, `wait`,
`ride`, `taxi`, `cycle` or `arrive`), `leg` is the index of its leg in the trip (-1 with none), `me` is left out on board, where `bus` says where the rider is, `off` says the rider
left the bus, and `end` is `"arrived"` in the last one.

A live trip goes at its `until` (the phone's, never more than 12 hours after it was made, and at least a minute ahead),
3 hours after its last update, or when its phone ends it. New ones can be refused while those already made go on: 503
when the allowance for all riders together is spent (120 an hour, up to 30 at once), and 507 when the server keeps 5,000,
or their file would pass 256 MB, or its disk is down to its last 5%. The locked trips are in `live-trips.sqlite3`, beside
the trip links; the updates are in memory alone.
