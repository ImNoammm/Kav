"""The buses' lines on OpenStreetMap's roads, which the app draws them over. The ministry's own lines lie a few metres
beside those roads: enough to run between two carriageways or across a roundabout. pfaedle matches them, given places
along each line as if they were its stops, and where the match goes another way the ministry's line stays.

What was matched is kept in <store>, a row a line: the ministry's exact line (its md5), the day it was matched, and the
line on the roads as an encoded polyline, empty where the ministry's stays. prepare.py puts them in the timetable.
A day still to come holds a line as it is until then: those checked against where the buses really drove.
bus-lines.sh runs the three steps, for the lines the store hasn't and a fourteenth of the others again:

    python3 bus_shapes.py pick <zip,zip...> <store> <dir> [most]       -> <dir>/feed.zip and picked.json
    python3 bus_shapes.py thin <dir>                                    the same two, once <dir>/roads.osm has the map's roads
    python3 bus_shapes.py keep <store> <dir>                           <dir>/gtfs-out and roads.osm, pfaedle's -> <store>

The zips are the ministry's and then the weekend lines'. The light rail and the Carmelit need no match, as the map names the
tracks of each of their lines, each way's own:

    python3 bus_shapes.py rails <ministry's zip> <store> <map.osm.pbf>  the map's tracks -> <store>

thin, keep and rails need numpy, rails osmium too; the rest only the standard library.
"""
import collections
import csv
import datetime
import hashlib
import io
import itertools
import json
import math
import os
import sys
import xml.etree.ElementTree
import zipfile

try:
    import numpy as np
except ImportError:
    np = None  # prepare.py and pick do without it

BUSES = ("3", "715", "8")
RAILS = ("0", "5")  # the light rail's route type and the Carmelit's
TRACKS = ("light_rail", "funicular")  # the map's words for them
RAIL = "rail "  # before such a line's key in the store
ASIDE = 60  # metres the ministry's line of one and its stops may be from its track: the Carmelit's is 41 m off its tunnel
MOST = 1000  # lines matched in one go: under 5 minutes
AGAIN = 14  # nights in which every line is matched once more, as the map changes
FORGET = 90  # days a line no timetable has any more stays in the store
EVERY = 100  # metres between the places along a line pfaedle is given, and the most between two points of a line
FAR = 25  # metres the match may be from the ministry's line: further off, real buses fit the ministry's better
FARTHER = 120  # but this far where the ministry's line is on no road, as where one was rebuilt: there they fit the match
OFF = 8  # metres from the middle of any road that is on none
STOP = 40  # metres a stop may be from the match there: a line that leaves one behind isn't the bus's
ROADS = frozenset("motorway trunk primary secondary tertiary unclassified residential living_street service busway road".split())
JOIN = 10  # metres apart at most where one line takes over from the other
EASE = 25  # metres of the ministry's line a join is spread over
STUB = 40  # metres into a side street and straight back that are left out: no bus turns there, whichever line says so
ROUND = 200  # metres at most of a second time round the same circle, left out as well
SHORTEST = 150  # a matched stretch shorter than this, metres, between two of the ministry's isn't worth its two joins
KX, KY = 111320 * math.cos(math.radians(31.9)), 110574  # metres a degree: one flat plane for the country


def encode(points):
    """live.py's encode()."""
    out, last_lat, last_lon = [], 0, 0
    for lat, lon in points:
        lat, lon = round(lat * 1e5), round(lon * 1e5)
        for step in (lat - last_lat, lon - last_lon):
            v = ~(step << 1) if step < 0 else step << 1
            while v >= 0x20:
                out.append(chr((0x20 | (v & 0x1f)) + 63))
                v >>= 5
            out.append(chr(v + 63))
        last_lat, last_lon = lat, lon
    return "".join(out)


def decode(text):
    """live.py's decode()."""
    points, numbers, which, v, shift = [], [0, 0], 0, 0, 0
    for c in text:
        b = ord(c) - 63
        v |= (b & 0x1f) << shift
        shift += 5
        if b < 0x20:
            numbers[which] += ~(v >> 1) if v & 1 else v >> 1
            v = shift = 0
            which = 1 - which
            if not which:
                points.append((numbers[0] / 1e5, numbers[1] / 1e5))
    return points


def read(f):
    """A table's rows, and where each of its columns is."""
    rows = csv.reader(io.TextIOWrapper(f, encoding="utf-8-sig", newline=""))
    return rows, {k: i for i, k in enumerate(next(rows))}


def lines_of(rows, at):
    """(shape id, its rows, its key in the store) for each line of shapes.txt, whose points come one after another."""
    lat, lon, order = at["shape_pt_lat"], at["shape_pt_lon"], at["shape_pt_sequence"]
    for shape, points in itertools.groupby(rows, key=lambda r: r[at["shape_id"]]):
        points = sorted(points, key=lambda r: int(r[order]))
        yield shape, points, hashlib.md5(";".join(r[lat] + "," + r[lon] for r in points).encode()).hexdigest()


def load(store):
    """{key: (day matched, line)}; none without a store."""
    try:
        with open(store, encoding="utf-8") as f:
            rows = (r.rstrip("\n").split("\t") for r in f)
            return {r[0]: (r[1], r[2]) for r in rows if len(r) == 3}
    except FileNotFoundError:
        return {}


def save(store, kept):
    """What load() reads, without the lines FORGET says to."""
    oldest = (datetime.date.today() - datetime.timedelta(days=FORGET)).isoformat()
    with open(store + ".part", "w", encoding="utf-8") as f:
        f.writelines("%s\t%s\t%s\n" % (key, day, line) for key, (day, line) in kept.items() if day >= oldest)
    os.replace(store + ".part", store)


def lines_ridden(trips, at, routes, kind, types=BUSES):
    """{shape id: {route: its trips}} for the lines only buses ride, or only routes of other types."""
    buses = {r[kind["route_id"]] for r in routes if r[kind["route_type"]] in types}
    seen, others = collections.defaultdict(collections.Counter), set()
    for r in trips:
        shape = r[at["shape_id"]]
        if r[at["route_id"]] in buses:
            seen[shape][r[at["route_id"]]] += 1
        else:
            others.add(shape)
    return {s: c for s, c in seen.items() if s and s not in others}


NEVER = 99  # next_runs() for a service that doesn't run anymore


def next_runs(calendar, changes, today):
    """{service id: in how many days it next runs, 0 for today} from calendar.txt's and calendar_dates.txt's tables, as live.py's
    next_runs()."""
    days = [today + datetime.timedelta(n) for n in range(NEVER)]
    days = [(n, d.strftime("%Y%m%d"), d.strftime("%A").lower()) for n, d in enumerate(days)]
    table = lambda rows: [dict(zip(rows[0], r)) for r in rows[1:]]
    changed = {(r["service_id"], r["date"]): r["exception_type"] == "1" for r in table(changes)}
    rows = {r["service_id"]: r for r in table(calendar)}
    found = {}
    for service in {*rows, *(s for s, _ in changed)}:
        r = rows.get(service)
        found[service] = next((n for n, date, weekday in days if changed.get(
            (service, date), r is not None and r[weekday] == "1" and r["start_date"] <= date <= r["end_date"])), NEVER)
    return found


def put(src, out, store, trips, routes, runs, weekend=()):
    """The planner's shapes.txt from the ministry's (binary files, src to out) with the lines the store has on the roads;
    trips and routes are prepare.py's tables, their heads first, runs next_runs(), weekend the weekend lines' own points
    as {column: value}, a line's together. Returns
    {"roads": [line, ...], "routes": {route id: its line's index}} for kav-live: each route's line as live.py's
    shapes_from() picks it, the one most of its trips take today or on its next day, where it's one of those."""
    columns = lambda head: {name: i for i, name in enumerate(head)}
    kept, found = load(store), {}
    tables = trips[1:], columns(trips[0]), routes[1:], columns(routes[0])
    rails = lines_ridden(*tables, RAILS)
    ridden = {**rails, **lines_ridden(*tables)}
    rows, column = read(src)
    text = io.StringIO()
    w = csv.writer(text)
    w.writerow(column)
    rows = itertools.chain(rows, ([r.get(name, "") for name in column] for r in weekend))
    for shape, points, key in lines_of(rows, column):
        line = kept.get(RAIL + key if shape in rails else key, ("", ""))[1] if shape in ridden else ""
        if line:
            found[shape] = line
            points = []
            for i, (lat, lon) in enumerate(decode(line), 1):
                its = {"shape_id": shape, "shape_pt_lat": "%.5f" % lat, "shape_pt_lon": "%.5f" % lon, "shape_pt_sequence": i}
                points.append([its.get(name, "") for name in column])
        w.writerows(points)
        out.write(text.getvalue().encode())
        text.seek(0)
        text.truncate()
    at, seen = columns(trips[0]), collections.defaultdict(collections.Counter)
    for r in trips[1:]:
        if r[at["shape_id"]] in ridden:
            seen[r[at["route_id"]]][runs.get(r[at["service_id"]], NEVER), r[at["shape_id"]]] += 1
    most = {route: min(roads, key=lambda road: (road[0], -roads[road]))[1] for route, roads in seen.items()}
    lines = sorted({found[s] for s in most.values() if s in found})
    index = {line: i for i, line in enumerate(lines)}
    return {"roads": lines, "routes": {r: index[found[s]] for r, s in most.items() if s in found}}


def spaced(path):
    """The places along a line pfaedle is given, about EVERY apart: (a point's index, how far on to the next one, 0 to 1)."""
    got, run = [(0, 0.0)], 0.0
    for i, (a, b) in enumerate(zip(path, path[1:]), 1):
        far = math.hypot((b[1] - a[1]) * KX, (b[0] - a[0]) * KY)
        if far > 1.5 * EVERY:
            if run > EVERY / 2 and got[-1] != (i - 1, 0.0):
                got.append((i - 1, 0.0))
            n = round(far / EVERY)
            got += [(i - 1, j / n) for j in range(1, n)] + [(i, 0.0)]
            run = 0.0
            continue
        run += far
        if run >= EVERY:
            got.append((i, 0.0))
            run = 0.0
    last = (len(path) - 1, 0.0)
    if got[-1] != last:
        if run < EVERY / 2 and len(got) > 1:
            got.pop()
        got.append(last)
    return got


def lines_in(path, weekend=False, types=BUSES):
    """A timetable's buses' lines, or another type's, each once: {key: its points}, and {key: a trip that takes it}."""
    with zipfile.ZipFile(path) as src:
        trips, at = read(src.open("trips.txt"))
        trips = list(trips)
        buses = lines_ridden(trips, at, *read(src.open("routes.txt")), types)
        rows, column = read(src.open("shapes.txt"))
        if weekend:  # Sababus's points come with other lines' between them
            rows = sorted(rows, key=lambda r: r[column["shape_id"]])
        lat, lon = column["shape_pt_lat"], column["shape_pt_lon"]
        paths, one = {}, {}
        for shape, points, key in lines_of(rows, column):
            if shape in buses and len(points) > 1 and key not in paths:
                paths[key] = [(float(r[lat]), float(r[lon])) for r in points]
                one[shape] = key
    trip_of = {}
    for r in trips:
        if r[at["shape_id"]] in one:
            trip_of.setdefault(one[r[at["shape_id"]]], r[at["trip_id"]])
    return paths, trip_of


def stops_on(path, trip_of):
    """{key: where each of its trip's stops is}."""
    with zipfile.ZipFile(path) as src:
        rows, at = read(src.open("stops.txt"))
        place = {r[at["stop_id"]]: (float(r[at["stop_lat"]]), float(r[at["stop_lon"]])) for r in rows if len(r) == len(at)}
        rows, at = read(src.open("stop_times.txt"))
        trip, stop, order, calls = at["trip_id"], at["stop_id"], at["stop_sequence"], {t: [] for t in trip_of.values()}
        for r in rows:
            if r[trip] in calls:
                calls[r[trip]].append((int(r[order]), r[stop]))
    return {key: [place[s] for _, s in sorted(calls[t]) if s in place] for key, t in trip_of.items()}


def pick(feeds, store, where, most=MOST):
    """The lines to match tonight: <where>/feed.zip, a trip each whose stops are the places along it, and
    <where>/picked.json, {key: [its points, its places, its real stops]}."""
    kept, paths, found = load(store), {}, []
    for n, path in enumerate(feeds.split(",")):
        try:
            own, trip_of = lines_in(path, weekend=n > 0)
        except (OSError, KeyError, IndexError, ValueError, zipfile.BadZipFile) as e:
            if not n:
                raise
            print("bus lines: %s left out: %r" % (path, e), flush=True)
            continue
        found.append((path, {k: t for k, t in trip_of.items() if k not in paths}))
        paths = {**own, **paths}
    again = sorted((k for k in paths if k in kept), key=lambda k: (kept[k][0], k))
    new = [k for k in paths if k not in kept]
    due = set((new + again[:math.ceil(len(paths) / AGAIN)])[:most])
    # Each one's stops, from any trip that takes it: the line gets a point at each (pinned()).
    stops = {}
    for path, trip_of in found:
        stops.update(stops_on(path, {k: t for k, t in trip_of.items() if k in due}))
    picked = {key: (paths[key], spaced(paths[key]), stops[key]) for key in sorted(due)}
    os.makedirs(where, exist_ok=True)
    feed(where, picked)
    return {"lines": len(paths), "new": len(new), "matched now": len(due), "new left": max(0, len(new) - most)}


def feed(where, picked):
    """feed.zip and picked.json, as pick() says."""
    ids, times = {}, []
    for key, (path, places, _) in picked.items():
        at, before = 0.0, None
        for n, (i, on) in enumerate(places):
            p = tuple(path[i]) if not on else tuple(round(a + (b - a) * on, 6) for a, b in zip(path[i], path[i + 1]))
            if before:
                at += max(5, math.hypot((p[1] - before[1]) * KX, (p[0] - before[0]) * KY) / 8)  # some speed or other
            clock = "%02d:%02d:%02d" % (at // 3600, at // 60 % 60, at % 60)
            times.append((key, clock, clock, ids.setdefault(p, len(ids)), n))
            before = p
    with zipfile.ZipFile(os.path.join(where, "feed.zip"), "w", zipfile.ZIP_DEFLATED, compresslevel=1) as dst:
        for name, head, rows in (
                ("agency", "agency_id,agency_name,agency_url,agency_timezone", [(1, "a", "http://a.a", "Asia/Jerusalem")]),
                ("calendar", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date",
                 [(1,) * 8 + (20260101, 20991231)]),
                ("routes", "route_id,agency_id,route_short_name,route_long_name,route_type", [(1, 1, "", "r", 3)]),
                ("trips", "route_id,service_id,trip_id", [(1, 1, key) for key in picked]),
                ("stop_times", "trip_id,arrival_time,departure_time,stop_id,stop_sequence", times),
                ("stops", "stop_id,stop_name,stop_lat,stop_lon", [(i, "s", lat, lon) for (lat, lon), i in ids.items()])):
            text = io.StringIO()
            csv.writer(text).writerows([head.split(",")] + rows)
            dst.writestr(name + ".txt", text.getvalue())
    with open(os.path.join(where, "picked.json"), "w") as f:
        json.dump(picked, f)


def flat(points):
    p = np.asarray(points, float).reshape(-1, 2)
    return np.column_stack((p[:, 1] * KX, p[:, 0] * KY))


def steps(q):
    return np.hypot(*np.diff(q, axis=0).T)


def length(q):
    return float(steps(q).sum())


def places_at(q, along):
    s = np.r_[0, np.cumsum(steps(q))]
    return np.column_stack((np.interp(along, s, q[:, 0]), np.interp(along, s, q[:, 1])))


def dense(q, step):
    whole = length(q)
    return places_at(q, np.linspace(0, whole, max(2, int(whole / step) + 1)))


def furthest(a, b):
    """The furthest any of the places a is from the nearest of b."""
    return np.hypot(a[:, None, 0] - b[None, :, 0], a[:, None, 1] - b[None, :, 1]).min(1).max()


def back(q):
    """Whether a piece turns back on itself (over 150 degrees at one place)."""
    d = np.diff(q, axis=0)
    n = np.hypot(*d.T)
    d, n = d[n > 0.5], n[n > 0.5]
    return len(d) > 1 and bool(((d[1:] * d[:-1]).sum(1) / (n[1:] * n[:-1]) < -0.87).any())


def spurs(q, least=8.0, reach=4.0):
    """The places where a line goes out and comes back along itself, over least metres: (place, metres out)."""
    z, out, last = dense(q, 2.0), [], -99
    n, step = len(z), length(q) / (len(z) - 1)
    if n < 9:
        return out
    a, b = z[2:-2] - z[:-4], z[4:] - z[2:-2]
    for i in np.nonzero((a * b).sum(1) / np.maximum(1e-9, np.hypot(*a.T) * np.hypot(*b.T)) < -0.5)[0] + 2:
        if i - last < 8:
            continue
        k = 2
        while i - k >= 0 and i + k < n and k * step < 400 and np.hypot(*(z[i - k] - z[i + k])) < reach + 0.15 * k * step:
            k += 1
        if k * step >= least:
            out.append((z[i], k * step))
            last = i + k
    return out


def settle(theirs, ours, ok):
    """ok with no join where the two lines are over JOIN apart, and no short matched stretch between two of the ministry's."""
    ok, n = ok.copy(), len(ok)
    apart = [np.hypot(*(q[-1] - m[-1])) > JOIN for m, q in zip(theirs, ours)]
    for i in range(n - 1):
        if not ok[i] and ok[i + 1] and apart[i]:
            ok[i + 1] = False
    for i in range(n - 2, -1, -1):
        if ok[i] and not ok[i + 1] and apart[i]:
            ok[i] = False
    for i, j in runs(ok):
        if ok[i] and j - i < n and sum(length(q) for q in ours[i:j]) < SHORTEST:
            ok[i:j] = False
    return ok


def runs(ok):
    """(first, past the last) of each run of the same in ok."""
    cuts = [0, *(np.nonzero(np.diff(ok.astype(int)))[0] + 1).tolist(), len(ok)]
    return list(zip(cuts, cuts[1:]))


def gaps(theirs, ours):
    """How far each piece of the match is from the ministry's, metres; endless where it isn't about as long or turns back
    where the ministry's doesn't."""
    n = len(theirs)
    far, m, q = np.full(n, np.inf), [dense(x, 4) for x in theirs], [dense(x, 4) for x in ours]
    for i in range(n):
        a, b = length(theirs[i]), length(ours[i])
        if b > 1.3 * a + 20 or b < 0.7 * a - 20 or back(ours[i]) and not back(theirs[i]):
            continue
        beside = slice(max(0, i - 1), i + 2)
        far[i] = max(furthest(q[i], np.vstack(m[beside])), furthest(m[i], np.vstack(q[beside])))
    return far


def doubted(far):
    """(first, past the last) of each run of pieces only the distance speaks against (gaps())."""
    some = (far > FAR) & (far <= FARTHER)
    return [(i, j) for i, j in runs(some) if some[i]]


def fits(theirs, ours, far, bare):
    """Which pieces of the match can be trusted: near the ministry's, about as long, and turning back only where it does.
    bare: the runs of doubted() where the ministry's line is on no road."""
    n, ok = len(theirs), far <= FAR
    for i, j in bare:
        ok[i:j] = True
    for i in range(n - 1):
        if ok[i] and ok[i + 1] and back(np.vstack((ours[i][-3:], ours[i + 1][1:3]))) and \
                not back(np.vstack((dense(theirs[i], 4)[-4:], dense(theirs[i + 1], 4)[1:4]))):
            ok[i] = ok[i + 1] = False
    return settle(theirs, ours, ok)


def leaves(stops, theirs, ours):
    """Whether a run of the match goes by a stop the ministry's line has beside it."""
    m, q = dense(np.vstack(theirs), 4), dense(np.vstack(ours), 4)
    return any(furthest(p[None], m) <= STOP < furthest(p[None], q) for p in flat(stops))


def off_road(spots, osm):
    """Which of the spots (metres flat) are over OFF from every road of the map (an .osm file)."""
    cell = lambda p: (p[:, 0] // OFF).astype(np.int64) * 10 ** 7 + (p[:, 1] // OFF).astype(np.int64)
    around = [x * 10 ** 7 + y for x in (-1, 0, 1) for y in (-1, 0, 1)]
    mine = cell(spots)
    wanted, near, batch, nodes, root = np.unique(np.concatenate([mine + a for a in around])), [], [], {}, None

    def sift():
        if batch:
            p = np.vstack(batch)
            near.append(p[np.isin(cell(p), wanted)])
            batch.clear()

    for event, x in xml.etree.ElementTree.iterparse(osm, ("start", "end")):
        if root is None:
            root = x
        if event == "start" or x.tag not in ("node", "way"):
            continue
        if x.tag == "node":
            nodes[x.get("id")] = float(x.get("lat")), float(x.get("lon"))
        elif next((t.get("v") for t in x.iter("tag") if t.get("k") == "highway"), "").removesuffix("_link") in ROADS:
            q = [nodes[n.get("ref")] for n in x.iter("nd") if n.get("ref") in nodes]
            if len(q) > 1:
                batch.append(dense(flat(q), 2))
                if len(batch) >= 5000:
                    sift()
        root.clear()
    sift()
    road = np.vstack(near + [np.zeros((0, 2))])
    at = cell(road)
    order = np.argsort(at, kind="stable")
    road, at = road[order], at[order]
    least = np.full(len(spots), np.inf)
    for a in around:
        i, j = np.searchsorted(at, mine + a), np.searchsorted(at, mine + a, "right")
        for k in range((j - i).max(initial=0)):
            on = np.nonzero(i + k < j)[0]
            least[on] = np.minimum(least[on], np.hypot(*(road[i[on] + k] - spots[on]).T))
    return least > OFF


def thin(where):
    """Leaves out the places where the ministry's line is on no road: pfaedle took each to the nearest road, any one, and
    went round the block between them. It finds the way between the others by itself."""
    with open(os.path.join(where, "picked.json")) as f:
        picked = json.load(f)
    spots = {key: flat([[a + (b - a) * on for a, b in zip(path[i], path[min(i + 1, len(path) - 1)])] for i, on in places])
             for key, (path, places, _) in picked.items()}
    off, at, out = off_road(np.vstack(list(spots.values())), os.path.join(where, "roads.osm")), 0, 0
    for key, (path, places, stops) in picked.items():
        none = off[at:at + len(places)]
        at += len(places)
        none[[0, -1]] = False
        out += int(none.sum())
        picked[key] = path, [p for p, x in zip(places, none) if not x], stops
    feed(where, picked)
    return {"places": at, "on no road": out}


def simple(q, off=0.7):
    """A line without the points it does without, within off metres."""
    keep, todo = np.zeros(len(q), bool), [(0, len(q) - 1)]
    keep[[0, -1]] = True
    while todo:
        a, b = todo.pop()
        if b - a < 2:
            continue
        d, v = q[b] - q[a], q[a + 1:b] - q[a]
        t = np.clip(v @ d / max(d @ d, 1e-9), 0, 1)
        e = np.hypot(*(v - t[:, None] * d).T)
        k = a + 1 + int(e.argmax())
        if e.max() > off:
            keep[k] = True
            todo += [(a, k), (k, b)]
    return q[keep]


def joined(theirs, ours, ok):
    """One line of both. At a join the ministry's points within EASE of it are left out, so it runs over, not sideways."""
    out = []
    for i, j in runs(ok):
        pieces = ours[i:j] if ok[i] else theirs[i:j]
        p = np.vstack([pieces[0]] + [x[1:] for x in pieces[1:]])
        if not ok[i]:
            whole = np.r_[0, np.cumsum(steps(p))]
            ease = min(EASE, whole[-1] / 3)
            a, b = ease if i else 0.0, whole[-1] - (ease if j < len(ok) else 0.0)
            p = places_at(p, np.r_[a, whole[(whole > a) & (whole < b)], b])
        out.append(p)
    q = np.vstack(out)
    return simple(q[np.r_[True, steps(q) > 0.05]])


def mended(theirs, ours, far, bare):
    """The match where it can be trusted and the ministry's line elsewhere, with every place it turns back and the
    ministry's doesn't given back to the ministry's. None where none of it is the match."""
    ok, turns = fits(theirs, ours, far, bare), [p for p, _ in spurs(np.vstack(theirs))]
    for _ in range(4):
        if not ok.any():
            return None
        line = joined(theirs, ours, ok)
        bad = [p for p, out in spurs(line) if not any(np.hypot(*(p - t)) < 40 for t in turns)]
        if not bad:
            return line
        for p in bad:
            for i in np.nonzero(ok)[0]:
                if min(furthest(p[None], dense(x, 4)) for x in (theirs[i], ours[i])) < 30:
                    ok[i] = False
        ok = settle(theirs, ours, ok)
    return None


def rounds(q):
    """(from, to), metres along, of each time round that brings a line back to where it was, going the same way."""
    z = dense(q, 2.0)
    d, step = np.diff(z, axis=0), length(q) / (len(z) - 1)
    way, n = np.unwrap(np.arctan2(d[:, 1], d[:, 0])), len(d)
    turned, most = np.r_[0, np.cumsum(np.abs(np.diff(way)))], int(ROUND / step)
    for i in np.nonzero(turned[np.minimum(np.arange(n) + most, n - 1)] - turned > 5.9)[0]:
        j = np.arange(i + int(30 / step), min(i + most, n))
        j = j[np.abs(np.abs(way[j] - way[i]) - 2 * np.pi) < 0.35]
        apart = np.hypot(*(z[j] - z[i]).T)
        if apart.min(initial=9) < 1.5:
            yield i * step, j[apart.argmin()] * step


def stubs(q):
    """(from, to), metres along, of each place where a line goes under STUB metres out and comes back along itself."""
    z, whole = dense(q, 2.0), length(q)
    for p, out in spurs(q):
        at, on = np.hypot(*(z - p).T).argmin() * whole / (len(z) - 1), np.arange(4.0, out + 1)
        on = on[(on < min(at, whole - at)) & (out < STUB)]
        on = on[np.hypot(*(places_at(q, at - on) - places_at(q, at + on)).T) < 3]
        if len(on):
            yield at - on[-1], at + on[-1]


def cured(q, stops):
    """A line without its rounds() and stubs(), but for those that take it to a stop. Both the ministry's lines and the match have them."""
    def beside(q):
        z = dense(q, 2)
        return np.array([furthest(p[None], z) for p in stops])

    was, stay = beside(q), set()
    was[was > STOP] = np.inf
    while True:
        a, b = next((c for c in itertools.chain(rounds(q), stubs(q)) if tuple(places_at(q, c[:1])[0].round()) not in stay), (0, 0))
        if not b:
            return q
        s = np.r_[0, np.cumsum(steps(q))]
        less = np.vstack((places_at(q, np.r_[s[s < a], a]), places_at(q, np.r_[b, s[s > b]])))
        if (beside(less) > was + 5).any():
            stay.add(tuple(places_at(q, [a])[0].round()))
        else:
            q = less


def pinned(q, stops):
    """The line with a point at each stop, and none over EVERY apart: live.py's stretch() cuts it at its nearest point."""
    s, d, since, more = np.r_[0, np.cumsum(steps(q))], np.diff(q, axis=0), 0.0, []
    n = np.maximum((d * d).sum(1), 1e-9)
    for p in stops:
        t = np.clip(((p - q[:-1]) * d).sum(1) / n, 0, 1)
        off, along = np.hypot(*(p - q[:-1] - t[:, None] * d).T), s[:-1] + t * np.sqrt(n)
        off[along < since - 1] = 1e9
        since = along[np.argmax(off <= off.min() + 5)]
        more.append(since)
    at = np.union1d(s, more)
    at = np.r_[np.concatenate([np.linspace(a, b, max(1, math.ceil((b - a) / EVERY)), endpoint=False)
                               for a, b in zip(at, at[1:])]), at[-1]]
    # Two points closer than that would be a step to the side, once they're rounded to a metre.
    return places_at(q, at[np.r_[True, np.diff(at) > 2]])


def pieces(path, places, shape, cuts):
    """The ministry's line and the match from each place to the next, metres flat. shape: pfaedle's, (metres flat, how far
    along it says each is); cuts: how far along it has each of the places."""
    old, (road, along) = flat(path), shape
    ends = [old[i] + (old[i + 1] - old[i]) * on if on else old[i] for i, on in places]
    theirs, ours = [], []
    for (i, _), (j, on), a, b in zip(places, places[1:], ends, ends[1:]):
        theirs.append(np.vstack((a, old[i + 1:j + bool(on)], b)))
    for a, b in zip(cuts, cuts[1:]):
        ends = np.column_stack([np.interp((a, b), along, road[:, k]) for k in (0, 1)])
        ours.append(np.vstack((ends[0], road[(along > a + 1e-6) & (along < b - 1e-6)], ends[1])))
    return theirs, ours


def matched(theirs, ours, far, stops, bare=()):
    """A line on the roads as [(lat, lon)], or None where the ministry's stays. bare: as fits() has it."""
    line = mended(theirs, ours, far, bare)
    return None if line is None else [(y / KY, x / KX) for x, y in pinned(cured(line, flat(stops)), flat(stops))]


def keep(store, where):
    """pfaedle's lines (<where>/gtfs-out) into the store, the ministry's where one didn't work out. roads.osm beside them has
    the map's roads."""
    with open(os.path.join(where, "picked.json")) as f:
        picked = json.load(f)

    def table(name):
        with open(os.path.join(where, "gtfs-out", name), encoding="utf-8-sig", newline="") as f:
            yield from csv.DictReader(f)

    shapes, cuts = collections.defaultdict(list), collections.defaultdict(list)
    for r in table("shapes.txt"):
        shapes[r["shape_id"]].append((int(r["shape_pt_sequence"]), float(r["shape_pt_lat"]), float(r["shape_pt_lon"]),
                                      float(r["shape_dist_traveled"])))
    for r in table("stop_times.txt"):
        cuts[r["trip_id"]].append((int(r["stop_sequence"]), float(r["shape_dist_traveled"] or -1)))
    kept, today, done, failed = load(store), datetime.date.today().isoformat(), 0, 0
    trips = {r["trip_id"]: r["shape_id"] for r in table("trips.txt")}
    lines, asked = {}, []
    for key, (path, places, stops) in picked.items():
        try:
            shape = np.array([r[1:] for r in sorted(shapes[trips[key]])])
            theirs, ours = pieces(path, places, (flat(shape[:, :2]), shape[:, 2]), [d for _, d in sorted(cuts[key])])
            far = gaps(theirs, ours)
        except (KeyError, IndexError, ValueError) as e:
            failed += 1
            print("not matched:", key, repr(e), flush=True)
            kept.setdefault(key, (today, ""))
            continue
        lines[key] = theirs, ours, far, stops
        asked += [(key, (i, j), dense(np.vstack(theirs[i:j]), 4)) for i, j in doubted(far) if not leaves(stops, theirs[i:j], ours[i:j])]
    bare = collections.defaultdict(list)
    if asked:
        off = np.split(off_road(np.vstack([p for _, _, p in asked]), os.path.join(where, "roads.osm")), np.cumsum([len(p) for _, _, p in asked])[:-1])
        for (key, run, _), none in zip(asked, off):
            if none.mean() > 0.5:
                bare[key].append(run)
    for key, line in lines.items():
        line = matched(*line, bare.get(key, ()))
        done += line is not None
        kept[key] = today, encode(line) if line else ""
    if done < len(picked) / 2:
        raise SystemExit("only %d of %d lines matched: none kept" % (done, len(picked)))
    save(store, kept)
    return {"matched": done, "the ministry's kept": len(picked) - done, "failed": failed, "on a road the ministry's line isn't": len(bare),
            "lines in the store": len(kept)}


def tracks(pbf):
    """The tracks of each light rail and funicular line of the map, one way each: {its id there: its ways' [(lat, lon)]}."""
    import osmium
    of = {}
    for r in osmium.FileProcessor(pbf, osmium.osm.RELATION):
        if r.tags.get("route") in TRACKS:
            of[r.id] = [m.ref for m in r.members if m.type == "w" and not m.role.startswith("platform")]
    wanted, ways = set(itertools.chain(*of.values())), {}
    for w in osmium.FileProcessor(pbf).with_locations().with_filter(osmium.filter.KeyFilter("railway")):
        if w.is_way() and w.id in wanted:
            ways[w.id] = [(n.lat, n.lon) for n in w.nodes]
    return {line: [ways[w] for w in its] for line, its in of.items() if its and all(w in ways for w in its)}


def chained(ways):
    """One line of ways that go on from one another, each either way round; None where they don't."""
    line = []
    for w in ways:
        if not line:
            line = list(w if len(ways) < 2 or w[-1] in (ways[1][0], ways[1][-1]) else w[::-1])
        elif line[-1] in (w[0], w[-1]):
            line += w[1:] if w[0] == line[-1] else w[-2::-1]
        else:
            return None
    return line


def on_track(track, theirs, stops):
    """(how far the ministry's line is from a track, metres, the track from its start to its end); None where the track goes the
    other way or elsewhere, or leaves out a stop."""
    z = dense(track, 2)
    a, b = (int(np.hypot(*(z - p).T).argmin()) for p in (theirs[0], theirs[-1]))
    if b <= a:
        return None
    m, q = dense(theirs, 10), z[a:b + 1:5]
    aside = max(furthest(m, q), furthest(q, m))
    if max(aside, furthest(stops, q)) > ASIDE:
        return None
    s = np.r_[0, np.cumsum(steps(track))]
    along = np.array([a, b]) * s[-1] / (len(z) - 1)
    line, whole = places_at(track, np.r_[along[0], s[(s > along[0]) & (s < along[1])], along[1]]), length(theirs)
    # Where the track begins or ends a good way short of the station, the ministry's line goes the rest.
    m = dense(theirs, 2)
    a, b = (int(np.hypot(*(m - p).T).argmin()) * 2 for p in (line[0], line[-1]))
    return aside, simple(np.vstack((places_at(theirs, np.arange(0, a - EASE, 2)), line, places_at(theirs, np.arange(b + EASE, whole, 2)))))


def rails(ministry, store, pbf):
    """The light rail's and the Carmelit's lines into the store, each on its own way's tracks. One the map has none for stays as
    it was."""
    (paths, trip_of), kept, today, done = lines_in(ministry, types=RAILS), load(store), datetime.date.today().isoformat(), 0
    stops, found = stops_on(ministry, trip_of), [flat(line) for line in map(chained, tracks(pbf).values()) if line]
    for key, path in paths.items():
        its = flat(stops[key])
        near = [on for on in (on_track(track, flat(path), its) for track in found) if on]
        if near and kept.get(RAIL + key, ("",))[0] <= today:
            done += 1
            kept[RAIL + key] = today, encode([(y / KY, x / KX) for x, y in pinned(min(near, key=lambda on: on[0])[1], its)])
    if done:
        save(store, kept)
    return {"light rail lines": len(paths), "on their tracks": done}


if __name__ == "__main__":
    if sys.argv[1] == "pick":
        print("bus lines:", pick(*sys.argv[2:5], *map(int, sys.argv[5:])), flush=True)
    else:
        print("bus lines:", {"thin": thin, "keep": keep, "rails": rails}[sys.argv[1]](*sys.argv[2:]), flush=True)
