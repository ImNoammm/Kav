"""Where to get off a tremp (a hitched ride): the rider is driven from one place towards where the driver is going, and has to
get somewhere else. For live.py's /live/v1/tremp (API.md).

The places looked at are the timetable's stops along the driver's road, and the rider's own destination. Each stop gets a
guess of how long it is from there to where the rider is going, by the lines that call at it (Network.to_go()); the
planner's streets say how far off the driver's road the likeliest are and when the car is there (measured()); and the few
best are asked about as any trip is, from that place at that time (live.py's plan question), so the walks, the changes, the
time at the stop and the order are Kav's own, for the rider's settings.

A place off the driver's road costs the driver a detour: what driving there and back to the road adds, by the planner's
streets. One on the road, where the stop is a walk away, only counts where the planner can walk along that very road
(lets_off()): nobody is let off on a motorway, as the map has no walking on one. Python's own library only."""

import base64
import collections
import math
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor

PATH = re.compile(r"^/live/v1/tremp/(\d\d\.\d{1,6}),(\d\d\.\d{1,6}),(\d\d\.\d{1,6}),(\d\d\.\d{1,6}),(\d\d\.\d{1,6}),(\d\d\.\d{1,6})"
                  r"/(\d{10})([adnl])(?:/([0-7](?:,[0-7]){0,7}))?"
                  r"(?:/via/(\d\d\.\d{1,6},\d\d\.\d{1,6}(?:,\d{1,3})?(?:;\d\d\.\d{1,6},\d\d\.\d{1,6}(?:,\d{1,3})?){0,2}))?"
                  r"(?:/detour/(\d{1,2}))?(?:/road/(\d{1,5}),([A-Za-z0-9_-]{4,12000}))?(?:/as/([0-9A-Za-z]{1,8}))?$")

NETWORK_EVERY = 6 * 3600
DETOUR_MOST = 30  # minutes
# What a driver who makes no detour still does: pulls over and goes on.
ON_THE_WAY = 45
# A better way with a small detour is offered beside the routes without one when the detour is under BETTER_DETOUR
# and the rider gets there BETTER_BY sooner (leaves that much later, arriving by a time).
BETTER_DETOUR, BETTER_BY = 300, 600
WALK_FROM_ROAD = 900  # metres from where the car stops on its road to a stop
NEAR_HOME = 2500  # metres from the road to the destination that may be walked
LIKELY, LIKELY_BETTER = 28, 12
MEASURED, ASKED, ASKED_BETTER, SHOWN = 48, 8, 3, 3
APART = 450  # metres between two places asked about, at the least
LEAD = 2500  # metres of the driver's road before and after a place that its detour is measured over
PARTS = 4  # questions to the planner's streets at once
# Spare time for the car being late, beside Kav's own at the stop: a share of the drive, within bounds. Less when the road
# came with its time in today's traffic. Without it, the drive is timed as Kav times a taxi's.
SPARE_LIVE, SPARE_PLAIN = (0.05, 60, 300), (0.10, 120, 600)
NO_USE = 900  # seconds later than with no tremp at all
HARDLY = 300  # seconds of driving that are hardly a tremp, when the rider gets there no sooner for it
TIME_LEFT = 12.5  # seconds from the request to answer by: the app waits fifteen


def metres(a, b):
    return math.hypot((a[0] - b[0]) * 111_320, (a[1] - b[1]) * 111_320 * math.cos(math.radians(a[0])))


# The timetable as a network, for guessing.

class Network:
    """The planner's stops and the stops each of its trip patterns calls at, for guessing how long it is from any stop to
    a place: no times and no days in it, so a guess only says which places are worth asking the planner about."""
    CELL = 0.01  # degrees, about a kilometre
    # Seconds to board (a wait and its risk), by GTFS route type; the rest as a bus.
    BOARD = {0: 300, 1: 300, 2: 900, 5: 300}

    def __init__(self, stops, patterns):
        self.ids = [s["gtfsId"] for s in stops]
        self.at = [(s["lat"], s["lon"]) for s in stops]
        self.said = [[s.get("code") or "", s.get("name") or "", s["lat"], s["lon"], s.get("platformCode") or ""] for s in stops]
        index = {sid: i for i, sid in enumerate(self.ids)}
        self.patterns, self.calls = [], collections.defaultdict(list)
        for p in patterns:
            row = [index[s["gtfsId"]] for s in p.get("stops") or [] if s["gtfsId"] in index]
            if len(row) < 2:
                continue
            kind = (p.get("route") or {}).get("type")
            took = [0] + [self.ride(kind, metres(self.at[a], self.at[b])) for a, b in zip(row, row[1:])]
            for i in set(row):
                self.calls[i].append(len(self.patterns))
            self.patterns.append((kind, row, took))
        self.cells = collections.defaultdict(list)
        for i, p in enumerate(self.at):
            if i in self.calls:
                self.cells[self.cell(p)].append(i)

    @classmethod
    def cell(cls, p):
        return int(p[0] / cls.CELL), int(p[1] / cls.CELL)

    @staticmethod
    def ride(kind, far):
        """Seconds between two stops that far apart in a straight line."""
        if kind == 2:
            return 60 + far * 1.1 / 25
        if kind in (0, 1):
            return 35 + far * 1.1 / 10
        return 25 + far * 1.3 / (7 if far < 1000 else 12 if far < 4000 else 20)

    def near(self, p, within):
        """The stops within that many metres of a place: (metres, stop)."""
        reach = int(within / 900) + 1
        y, x = self.cell(p)
        return [(d, i) for dy in range(-reach, reach + 1) for dx in range(-reach, reach + 1)
                for i in self.cells.get((y + dy, x + dx), ()) if (d := metres(p, self.at[i])) <= within]

    def to_go(self, to, modes=(), rides=3, walk=1500):
        """A guess of the seconds from each stop to a place, with up to that many rides: {stop: seconds}. Back from the
        place, a ride at a time."""
        walked = lambda d: d  # a third further than straight, at 1.3 m/s
        best = {i: walked(d) for d, i in self.near(to, walk)}
        fresh = set(best)
        for _ in range(rides):
            sooner = {}
            for k in {k for i in fresh for k in self.calls.get(i, ())}:
                kind, row, took = self.patterns[k]
                if modes and kind not in modes:
                    continue
                board, left = self.BOARD.get(kind, 600), math.inf
                for n in range(len(row) - 1, -1, -1):
                    i = row[n]
                    if left + board < min(best.get(i, math.inf), sooner.get(i, math.inf)):
                        sooner[i] = left + board
                    left = min(left, best.get(i, math.inf)) + took[n]
            # And from the stops a short walk from those.
            changed = dict(sooner)
            for i, t in sooner.items():
                for d, j in self.near(self.at[i], 250):
                    if t + 60 + walked(d) < min(best.get(j, math.inf), changed.get(j, math.inf)):
                        changed[j] = t + 60 + walked(d)
            fresh = {i for i, t in changed.items() if t < best.get(i, math.inf)}
            best.update({i: changed[i] for i in fresh})
            if not fresh:
                break
        return best


held = {"network": None}
lock = threading.Lock()


def load(kav):
    """The planner's network, read and held."""
    found = kav.ask_graphql("{ stops { gtfsId code name lat lon platformCode } patterns { route { type } stops { gtfsId } } }")
    if not found.get("stops") or not found.get("patterns"):
        raise ValueError("no stops from the planner")
    held["network"] = Network(found["stops"], found["patterns"])
    return held["network"]


def network(kav):
    with lock:
        return held["network"] or load(kav)


def keep_network(kav):
    """Reads the planner's network from the start, and again every NETWORK_EVERY: its timetable is rebuilt every night."""
    while True:
        try:
            load(kav)
            time.sleep(NETWORK_EVERY)
        except Exception as e:
            kav.log("tremp network failing:", repr(e))
            time.sleep(300)


# The driver's road.

DRIVE = """d%d: plan(from: {lat: %.6f, lon: %.6f}, to: {lat: %.6f, lon: %.6f}, transportModes: [{mode: CAR}])
  { itineraries { legs { duration distance%s } } }"""


def in_parts(kav, parts):
    """Questions to the planner asked PARTS at a time, their answers together."""
    groups = [parts[i::PARTS] for i in range(min(PARTS, len(parts)))]
    found = {}
    with ThreadPoolExecutor(len(groups)) as pool:
        for got in pool.map(lambda g: kav.ask_graphql("{" + " ".join(g) + "}"), groups):
            found.update(got or {})
    return found


def drives(kav, asked, shape=False):
    """The planner's drive for each (from, to): (seconds, metres, road) or None, the road only when shape says so."""
    parts = [DRIVE % ((i,) + tuple(a) + tuple(b) + (" legGeometry { points }" if shape else "",)) for i, (a, b) in enumerate(asked)]
    if not parts:
        return []
    found = in_parts(kav, parts)
    out = []
    for i in range(len(asked)):
        its = (found.get("d%d" % i) or {}).get("itineraries") or []
        legs = its[0]["legs"] if its else []
        road = [p for l in legs for p in kav.decode((l.get("legGeometry") or {}).get("points") or "")] if shape else []
        out.append((sum(l["duration"] for l in legs), sum(l["distance"] for l in legs), road) if legs else None)
    return out


class Road:
    """The driver's way: its points, how far along it each is, and when the car is there, in seconds from setting out."""

    def __init__(self, points, total, marks):
        """marks: [(metres along, seconds)] the car's time at a few places of it, scaled so the whole takes total."""
        self.points = points
        self.along = [0.0]
        for a, b in zip(points, points[1:]):
            self.along.append(self.along[-1] + metres(a, b))
        self.length = self.along[-1]
        self.total = total
        whole = marks[-1][1] or 1
        self.marks = [(m, s * total / whole) for m, s in marks]
        self.scale = total / whole

    def time(self, far):
        far = min(max(far, 0.0), self.length)
        for (a, s), (b, t) in zip(self.marks, self.marks[1:]):
            if far <= b:
                return s + (t - s) * (far - a) / max(b - a, 1e-6)
        return self.marks[-1][1]

    def point(self, far):
        """The place that far along, between its points."""
        far = min(max(far, 0.0), self.length)
        lo, hi = 0, len(self.along) - 1
        while hi - lo > 1:
            mid = (lo + hi) // 2
            lo, hi = (mid, hi) if self.along[mid] <= far else (lo, mid)
        part = (far - self.along[lo]) / max(self.along[hi] - self.along[lo], 1e-6)
        a, b = self.points[lo], self.points[hi]
        return a[0] + (b[0] - a[0]) * part, a[1] + (b[1] - a[1]) * part

    def upto(self, far):
        """The road to a place that far along."""
        return [p for p, m in zip(self.points, self.along) if m < far] + [self.point(far)]

    def nearest(self, p, between=None):
        """Where the road comes nearest a place: (metres off it, metres along it)."""
        k = math.cos(math.radians(p[0]))
        best = (math.inf, 0.0)
        for n in (between if between is not None else range(len(self.points) - 1)):
            a, b = self.points[n], self.points[n + 1]
            ax, ay = (a[1] - p[1]) * 111_320 * k, (a[0] - p[0]) * 111_320
            dx, dy = (b[1] - a[1]) * 111_320 * k, (b[0] - a[0]) * 111_320
            long = dx * dx + dy * dy
            t = 0.0 if not long else min(1.0, max(0.0, -(ax * dx + ay * dy) / long))
            d = math.hypot(ax + t * dx, ay + t * dy)
            if d < best[0]:
                best = (d, self.along[n] + t * (self.along[n + 1] - self.along[n]))
        return best

    def stops_by(self, net, within):
        """The network's stops within that many metres of the road: [(metres off, metres along, stop)]."""
        cells, size, span = collections.defaultdict(set), net.CELL, int(within / 900) + 1
        for n, (a, b) in enumerate(zip(self.points, self.points[1:])):
            steps = int(max(abs(a[0] - b[0]), abs(a[1] - b[1])) / size) + 1
            for s in range(steps + 1):
                cells[net.cell((a[0] + (b[0] - a[0]) * s / steps, a[1] + (b[1] - a[1]) * s / steps))].add(n)
        wide = collections.defaultdict(set)
        for (y, x), pieces in cells.items():
            for dy in range(-span, span + 1):
                for dx in range(-span, span + 1):
                    if (y + dy, x + dx) in net.cells:
                        wide[(y + dy, x + dx)] |= pieces
        out = []
        for cell, pieces in wide.items():
            pieces = sorted(pieces)
            for i in net.cells[cell]:
                off, far = self.nearest(net.at[i], pieces)
                if off <= within:
                    out.append((off, far, i))
        return out


def driven(kav, frm, to, given=None):
    """The driver's Road from one place to another: given as (seconds, points) by the app, which had it with today's
    traffic, or the planner's own. None when there is no way to drive."""
    if given:
        total, points = given
        live = True
    else:
        way = drives(kav, [(frm, to)], shape=True)[0]
        if way is None or len(way[2]) < 2:
            return None, False
        # The planner drives on empty roads: timed as a taxi's drive is.
        total, points, live = round(kav.TAXI_SLOWER * way[0] + kav.TAXI_EXTRA), way[2], False
    plain = Road(points, total, [(0.0, 0.0), (sum(metres(a, b) for a, b in zip(points, points[1:])) or 1.0, 1.0)])
    # How its time is shared out along it: the planner's drive over each part, so a motorway isn't timed as a street is.
    pieces = min(16, int(plain.length / 4000) + 1)
    at = [plain.length * i / pieces for i in range(pieces + 1)]
    took = drives(kav, [(plain.point(a), plain.point(b)) for a, b in zip(at, at[1:])], shape=bool(given)) \
        if pieces > 1 or given else [None]
    usual = plain.length / max(total, 1)
    drawn, marks, along, sofar = [], [(0.0, 0.0)], 0.0, 0.0
    for a, b, way in zip(at, at[1:], took):
        # A part the planner drives another way round (its ends on the other side of the road) goes at the whole's pace.
        fits = way is not None and 0.8 * (b - a) <= way[1] <= 1.25 * (b - a) + 200
        part = [p for p, m in zip(plain.points, plain.along) if a < m < b]
        part = [plain.point(a)] + part + [plain.point(b)]
        if given and fits and way[2] and all(plain.nearest(p)[0] < 60 for p in way[2][::max(1, len(way[2]) // 12)]):
            # The app's road is drawn coarsely, to fit in the request: the planner's own line over the same part.
            part = way[2]
        along += sum(metres(p, q) for p, q in zip((drawn[-1:] or part[:1]) + part, part))
        drawn += part
        sofar += way[0] if fits else (b - a) / usual
        marks.append((along, sofar))
    return Road(drawn if given else points, total, marks), live


# The places.

class Place:
    """Somewhere to get off: where it is, when the car is there (seconds from setting out), what it costs the driver, the
    stop it is at or by, how far along the road, the guess of the rest of the way, and the car's way there."""

    def __init__(self, at, after, detour, far, guess, stop=None, home=False, shape=None, length=0):
        self.at, self.after, self.detour, self.far, self.guess = at, after, detour, far, guess
        self.stop, self.home, self.shape, self.length = stop, home, shape, length

    def __repr__(self):
        return "Place(%.5f,%.5f after %d min, detour %ds, guess %d min%s)" % (
            self.at + (self.after // 60, self.detour, self.guess // 60, " home" if self.home else ""))


WALKS = ("w%d: planConnection(origin: {location: {coordinate: {latitude: %.6f, longitude: %.6f}}}, destination: {location: "
         "{coordinate: {latitude: %.6f, longitude: %.6f}}}, modes: {directOnly: true, direct: [WALK]}) "
         "{ edges { node { legs { distance legGeometry { points } } } } }")
ROAD_OFF = 12  # metres a street's own line may be off the driver's road, which the app gives drawn to about ten


def walkable(kav, pieces):
    """Whether people walk along each of these short pieces of road (its points): whether the planner walks from its one
    end to its other along it. On a motorway it doesn't: its map has no walking there, so the walk starts on another
    street, or goes another way round, even where a footbridge crosses right over it."""
    if not pieces:
        return []
    parts = [WALKS % ((i,) + tuple(p[0]) + tuple(p[-1])) for i, p in enumerate(pieces)]
    found = in_parts(kav, parts)
    out = []
    for i, piece in enumerate(pieces):
        edges = (found.get("w%d" % i) or {}).get("edges") or []
        legs = edges[0]["node"]["legs"] if edges else []
        way = [p for l in legs for p in kav.decode((l.get("legGeometry") or {}).get("points") or "")]
        long = sum(metres(a, b) for a, b in zip(piece, piece[1:]))
        out.append(bool(way) and metres(way[0], piece[0]) <= ROAD_OFF and metres(way[-1], piece[-1]) <= ROAD_OFF
                   and sum(l["distance"] for l in legs) <= 1.3 * long + 2 * ROAD_OFF)
    return out


def tail(points, long=50):
    """The last metres of a path."""
    out, left = [points[-1]], long
    for a, b in zip(reversed(points[:-1]), reversed(points)):
        d = metres(a, b)
        if d >= left:
            out.append((b[0] + (a[0] - b[0]) * left / d, b[1] + (a[1] - b[1]) * left / d))
            break
        out.append(a)
        left -= d
    return out[::-1]


CALLS = "c%d: stop(id: \"%s\") { patterns { route { type } patternGeometry { points } } }"


def by_the_kerb(kav, net, found):
    """Whether the car stops where the buses do at each of these places: on the very road a line calling there drives, the
    same way. So a bus stop on a fast road counts, though nobody walks along it, and one on the bridge over it doesn't."""
    if not found:
        return []
    got = in_parts(kav, [CALLS % (i, net.ids[p.stop]) for i, p in enumerate(found)])
    out = []
    for i, p in enumerate(found):
        piece = tail(p.shape, 40)
        here, yes = piece[-1], False
        for x in (got.get("c%d" % i) or {}).get("patterns") or []:
            if (x.get("route") or {}).get("type") == 2 or yes:
                continue
            line = kav.decode((x.get("patternGeometry") or {}).get("points") or "")
            for a, b in zip(line, line[1:]):
                if abs(a[0] - here[0]) > 0.02 and abs(b[0] - here[0]) > 0.02:
                    continue
                off, _ = Road([a, b], 1, [(0, 0), (1, 1)]).nearest(here)
                if off <= 9 and along(piece[0], here, a, b):
                    yes = True
                    break
        out.append(yes)
    return out


def along(a, b, c, d):
    """Whether two pieces of road head the same way, within about 35 degrees."""
    k = math.cos(math.radians(a[0]))
    x, y, u, v = (b[1] - a[1]) * k, b[0] - a[0], (d[1] - c[1]) * k, d[0] - c[0]
    long = math.hypot(x, y) * math.hypot(u, v)
    return long > 0 and (x * u + y * v) / long > 0.82


def lets_off(kav, net, found):
    """Those of these places where the rider can get out: on a road people walk along, or where the buses stop."""
    ok = walkable(kav, [tail(p.shape) for p in found])
    left = [p for p, yes in zip(found, ok) if not yes and p.stop is not None and metres(p.shape[-1], p.at) <= 30]
    kerb = {id(p) for p, yes in zip(left, by_the_kerb(kav, net, left)) if yes}
    return [p for p, yes in zip(found, ok) if yes or id(p) in kerb]


def measured(kav, road, wanted, guesses, most):
    """What getting off at each of these places costs the driver and when the car is there: Places within most seconds of
    detour. wanted: (place, metres off the road, metres along it, stop or None). The detour is measured over a stretch of
    the driver's own road: there and back to it, against driving the stretch."""
    asked, spans = [], []
    for at, off, far, _ in wanted:
        lead = LEAD + off
        a, b = max(0.0, far - lead), min(road.length, far + lead)
        spans.append((a, b))
        asked += [(road.point(a), at), (at, road.point(b)), (road.point(a), road.point(b))]
    took = drives(kav, asked, shape=True)
    out = []
    for n, (at, off, far, stop) in enumerate(wanted):
        there, back, stretch = took[3 * n:3 * n + 3]
        a, b = spans[n]
        if there is None:
            continue
        ends = there[2][-1] if there[2] else at
        if metres(ends, at) > 60:
            continue  # the car doesn't get to it: a stop inside a station, or on a street closed to cars
        last = road.length - far < 60
        if last:
            detour = 0 if off < 60 else there[0] + (back[0] if back else 0)
        elif back is None or stretch is None or not 0.8 * (b - a) <= stretch[1] <= 1.25 * (b - a) + 300:
            continue  # the planner drives the stretch itself another way round: nothing to measure against
        else:
            detour = there[0] + back[0] - stretch[0]
        detour = max(0, round(detour * road.scale))
        if detour > most:
            continue
        after = road.time(a) + there[0] * road.scale
        way = road.upto(a) + (there[2] or [at])
        out.append(Place(at, round(after), detour if detour > ON_THE_WAY else 0, far, guesses(stop, at), stop,
                         shape=way, length=round(a + there[1])))
    return out


def places(kav, net, road, to, modes, most, until):
    """The places worth asking the planner about, the likeliest first: no more than most seconds of detour each, and
    among them, for the better way, those with less than BETTER_DETOUR."""
    to_go = net.to_go(to, modes)
    home = road.nearest(to)
    reach = max(most, BETTER_DETOUR)
    wide = min(8000.0, max(WALK_FROM_ROAD, reach / 2 * 12))
    seen = []
    for off, far, i in road.stops_by(net, wide):
        if i in to_go:
            seen.append((road.time(far) + to_go[i] + off / 8, off, far, i))
    seen.sort()
    # One of each few stops side by side, the likeliest of them, so the questions aren't spent on one corner.
    picked, taken = [], collections.defaultdict(list)
    for guess, off, far, i in seen:
        here = net.at[i]
        y, x = net.cell(here)
        if any(metres(here, p) < 120 for dy in (-1, 0, 1) for dx in (-1, 0, 1) for p in taken[(y + dy, x + dx)]):
            continue
        taken[(y, x)].append(here)
        picked.append((guess, off, far, i))
        if len(picked) >= MEASURED:
            break
    # The likeliest of those the car needn't leave its road for, or hardly, however many likelier ones are further off.
    close = [s for s in seen if s[1] <= 150 and s not in picked]
    for s in close:
        if len(picked) >= MEASURED + 16:
            break
        if all(metres(net.at[s[3]], net.at[p[3]]) >= 120 for p in picked):
            picked.append(s)
    wanted = [(net.at[i], off, far, i) for _, off, far, i in picked]
    if home[0] <= max(wide, reach * 10):
        wanted.append((to, home[0], home[1], None))
    wanted.append((road.points[-1], 0.0, road.length, None))
    guess = lambda stop, at: 0 if at == to else to_go[stop] if stop is not None else \
        min((to_go[i] + d / 1.2 for d, i in net.near(at, 900) if i in to_go), default=metres(at, to) / 1.0)
    found = measured(kav, road, wanted, guess, reach)
    for p in found:
        p.home = p.at == to
    # Where the car doesn't leave its road and the rider walks on from it to the stop (or the destination), when the road
    # is one people walk along.
    there = {p.stop for p in found if p.detour == 0}
    walkers = [(off, far, i) for _, off, far, i in picked if i not in there and off <= WALK_FROM_ROAD]
    if 60 < home[0] <= NEAR_HOME:
        walkers.append((home[0], home[1], None))
    if time.time() < until:
        for off, far, i in walkers:
            rest = off * 1.3 / 1.2 + (to_go[i] if i is not None else 0)
            found.append(Place(road.point(far), round(road.time(far)), 0, far, rest, None, shape=road.upto(far), length=round(far)))
    found.sort(key=lambda p: p.after + p.guess + p.detour * 0.5)
    # The end of the road, wherever it comes in the guess.
    end = next((p for p in found if p.far >= road.length - 60 and not p.home), None)
    likely = [p for p in found if p.detour <= most][:LIKELY] + [p for p in found if p.detour > most][:LIKELY_BETTER]
    likely.sort(key=found.index)
    return lets_off(kav, net, likely + ([end] if end is not None and end not in likely else []))


def spread(found, many):
    """The first many of them APART from each other."""
    out = []
    for p in found:
        if len(out) < many and all(metres(p.at, q.at) >= APART for q in out):
            out.append(p)
    return out


def named(net, at):
    """The stop a place is named by, the nearest within a short walk: (metres, stop), or None."""
    return min(net.near(at, 400), default=None)


# The answer.

def spare_for(drive, live):
    share, least, most = SPARE_LIVE if live else SPARE_PLAIN
    return round(min(most, max(least, share * drive)))


def best_way(kav, doc, place, ready, when, arrive, stops, lines, agencies):
    """The best route on from a place, of the planner's answer asked from it: one walking on at once from where the car
    stops. ready: when the rider sets out from there, at the soonest. None without one."""
    found = kav.itineraries(doc, stops, lines, agencies)
    ride = [i for i in found if i["rides"]]
    if arrive:
        ride = [i for i in ride if i["arr"] <= when]
    ok = [i for i in ride if kav.walks_ok(i)] or ride
    if not ok:
        return None
    return min(ok, key=lambda i: cost(kav, i, ready, when, arrive, lines))


def cost(kav, it, ready, when, arrive, lines):
    """What a route on from a place costs the rider, in minutes, as Kav's list has it, and what missing its first bus
    would: a sixth of the wait for the line's next one, so a bus every ten minutes goes before one an hour that fits."""
    c = kav.route_cost(it, when if arrive else ready, lines, arrive)
    first = next((l for l in it["legs"] if l["k"] == "r"), None)
    if first is not None:
        gap = min([n[0] - first["dep"] for n in first.get("next") or [] if n[0] > first["dep"]], default=7200)
        c += min(gap, 7200) / 60 / 6
    return c


def walk_there(kav, frm, to, at, arrive=None):
    """The walk all the way from a place, setting out then: a route of one walk, or None."""
    doc = kav.ask_planner(kav.plan_variables(frm, to, at, False, (), "walk"))
    got = kav.itineraries(doc, {}, {}, {})
    return got[0] if got and not got[0]["rides"] else None


def moved(legs, by):
    return [dict(l, dep=l["dep"] + by, arr=l["arr"] + by) for l in legs]


def joined(kav, net, road, place, way, start):
    """The whole route: the drive from start, then the way on. The walk from the car sets out as the rider gets off it,
    and the wait is at the stop."""
    off = start + place.after
    legs = [dict(l) for l in way["legs"]] if way else []
    first = next((n for n, l in enumerate(legs) if l["k"] == "r"), len(legs))
    if first:
        legs = moved(legs[:first], off - legs[0]["dep"]) + legs[first:]
    # A walk of a few steps from the kerb to the stop beside it isn't one.
    while legs and legs[0]["k"] == "w" and legs[0]["m"] < 25 and len(legs) > 1:
        legs = legs[1:]
    car = {"k": "h", "dep": start, "arr": off, "m": place.length, "shape": kav.encode(place.shape),
           "from": [round(x, 6) for x in place.shape[0]], "to": [round(x, 6) for x in place.at],
           # How far along the drive the car is when: the app's estimate on the way goes by it.
           "at": [[round(m), round(s)] for m, s in road.marks if m < place.length and s < place.after] + [[place.length, place.after]]}
    if place.detour:
        car["detour"] = place.detour
    near = None if place.home else named(net, place.at) if place.stop is None else (metres(place.at, net.at[place.stop]), place.stop)
    said = {}
    if near:
        sid = kav.local_id(net.ids[near[1]])
        # At the stop itself, or only by it: the app names the place after it either way.
        car["stop" if near[0] <= 50 else "near"] = sid
        said[sid] = net.said[near[1]]
    it = {"dep": start, "arr": legs[-1]["arr"] if legs else off, "rides": way["rides"] if way else 0,
          "walk": sum(l["arr"] - l["dep"] for l in legs if l["k"] == "w"), "legs": [car] + legs, "cost": 0}
    return it, said


def answer(kav, frm, to, driver, when, way, modes, via, detour, given, came):
    """The tremp's routes: {"it": up to SHOWN, the best place first, "better": one with a small detour when it gets there
    much sooner, ...} as a plan's answer has them (API.md), or None when there's no way to drive."""
    until = came + TIME_LEFT
    net = network(kav)
    road, live = driven(kav, frm, driver, given)
    if road is None:
        return None
    arrive = way in "al"
    by = kav.last_way(when) if way == "l" else when
    most = min(detour, DETOUR_MOST) * 60
    first = tuple(via[0][:2]) if via else to
    found = places(kav, net, road, first, modes, most, until)
    allowed = [p for p in found if p.detour <= most]
    asked = spread(allowed, ASKED)
    # Where the road ends is always asked about: staying to the end is a way like any other.
    last = next((p for p in allowed if p.far >= road.length - 60 and not p.home), None)
    if last is not None and all(metres(last.at, p.at) >= APART for p in asked):
        asked = asked[:ASKED - 1] + [last]
    more = []
    if most < BETTER_DETOUR:
        sooner = min((p.after + p.guess for p in asked), default=math.inf)
        more = spread([p for p in found if most < p.detour < BETTER_DETOUR and p.after + p.guess < sooner], ASKED_BETTER)
    stops, lines, agencies = {}, {}, {}
    table = threading.Lock()
    me = kav.rider()
    # A train station is got to on its platforms, and a bus stop at its twin across the street, as any trip's is.
    kav.twins_at(to)
    ends = (None, kav.station_at(to))

    def ask(p, later=None):
        return kav.as_rider(me, ask_one, p, later)

    def ask_one(p, later=None):
        """The whole route by a place, or None. later: (when, window) the way on is looked for from, when nothing runs
        sooner."""
        slack = spare_for(p.after, live)
        mine, named_lines, names = {}, {}, {}
        ready = when + p.after + slack
        window = kav.LAST_WINDOW if way == "l" else kav.ARRIVE_WINDOW if arrive else None
        if later:
            ready, window = max(ready, later[0]), later[1]
        home = p.home or metres(p.at, to) < 30
        if home and not via:
            route = {"legs": [], "rides": 0}
        else:
            route = None
            if not via and metres(p.at, to) <= NEAR_HOME:
                route = walk_there(kav, p.at, to, ready)
                if route and route["legs"][0]["m"] > kav.walk_reach(NEAR_HOME):
                    route = None
            left = max(0.5, until - time.time())
            variables = kav.plan_variables(p.at, to, by if arrive else ready, arrive, modes, "main", via,
                                           window, at=ends)
            try:
                ridden = best_way(kav, kav.ask_planner(variables, left), p, ready, by, arrive, mine, named_lines, names)
            except Exception as e:
                kav.log("tremp: planner failed from a place:", repr(e))
                ridden = None
            if ridden is not None and (route is None or not walk_is_better(kav, route, ridden, ready, by, arrive, named_lines)):
                route = ridden
            if route is None:
                return None
        if arrive:
            # Back from when the first ride leaves (or from being there by the time), with the spare time before it.
            legs = route["legs"]
            n = next((n for n, l in enumerate(legs) if l["k"] == "r"), None)
            if n is None:
                start = by - sum(l["arr"] - l["dep"] for l in legs) - slack - p.after
            else:
                start = legs[0]["dep"] - slack - p.after
            if start < came - 60:
                return None
            start = int(start)
        else:
            start = when
        it, said = joined(kav, net, road, p, route, start)
        with table:
            stops.update({**said, **mine})
            lines.update(named_lines)
            agencies.update(names)
        return p, it

    def without():
        """When the rider gets there with no tremp, by the soonest route, or the latest they can leave, arriving by a time;
        None when it isn't known."""
        try:
            window = kav.LAST_WINDOW if way == "l" else kav.ARRIVE_WINDOW if arrive else None
            doc = kav.as_rider(me, kav.ask_planner, kav.plan_variables(frm, to, by, arrive, modes, "main", via, window, at=ends),
                               max(0.5, until - time.time()))
            ride = [i for i in kav.itineraries(doc, {}, {}, {}) if i["rides"]]
            ride = [i for i in ride if kav.walks_ok(i)] or ride
            if arrive:
                return max((i["dep"] for i in ride if i["arr"] <= by and i["dep"] >= came - 60), default=None)
            return min((i["arr"] for i in ride), default=None)
        except Exception:
            return None

    with ThreadPoolExecutor(PARTS) as pool:
        plain = pool.submit(without)
        got = [g for g in pool.map(ask, asked + more) if g]
        # A tremp that gets the rider there well after they would be without it is no use: rather no place than such a one.
        # Arriving by a time, what they ask is how late the tremp can leave, whatever the buses do.
        plain = plain.result()
        if plain is not None and not arrive:
            got = [g for g in got if g[1]["arr"] <= plain + NO_USE]
        if not got and not arrive and plain is None:
            # Nothing runs: after Shabbat or the holiday, or in the morning, as a trip planned then has it.
            off = kav.rest_end(when, to)
            dawn = kav.morning_after(when + road.total)
            later = (off[0], kav.REST_WINDOW) if off else (dawn, kav.MORNING_WINDOW) if dawn else None
            if later and until - time.time() > 1:
                got = [g for g in pool.map(lambda p: ask(p, later), asked) if g]
                if off:
                    for _, it in got:
                        it["tags"] = ["after_shabbat" if off[1] else "after_holiday"]
    main = [g for g in got if any(g[0] is p for p in asked)]
    extra = [g for g in got if any(g[0] is p for p in more)]

    def order(g):
        """The rider's minutes by a place: the drive, the way on, and the driver's detour, which is a favour."""
        p, it = g
        return kav.as_rider(me, total, kav, it, p, when, by, arrive, lines)

    if plain is not None and not arrive:
        # Off again at once for the bus the rider would have taken anyway: only where there is nothing better to say.
        main = [g for g in main if g[0].after >= HARDLY or g[1]["arr"] < plain] or main
    main = kept_apart(sorted(main, key=order), arrive)[:SHOWN]
    better = []
    if extra:
        best = min(extra, key=order)
        if not main:
            better = [best]
        elif arrive:
            better = [best] if best[1]["dep"] >= max(i["dep"] for _, i in main) + BETTER_BY else []
        else:
            better = [best] if best[1]["arr"] <= min(i["arr"] for _, i in main) - BETTER_BY else []
    shown = [it for _, it in main + better]
    # Much sooner without the tremp than by any of these, or leaving much later: said, for the rider to choose.
    quicker = plain is not None and all((plain - i["dep"] if arrive else i["arr"] - plain) >= BETTER_BY for i in shown)
    kav.alternatives([it for it in shown if it["rides"]], stops, lines, agencies, kav.ask_graphql, None, came + kav.PLAN_BY)
    for it in shown:
        # The last bus from there: the line, and the others offered with it, have no later one.
        rides = [l for l in it["legs"] if l["k"] == "r"]
        if rides and any(not l.get("next") and not any(a["dep"] > l["dep"] or a.get("next") for a in l.get("alts") or [])
                         for l in rides):
            it["legs"][0]["last"] = 1
    used_stops = {s for it in shown for l in it["legs"] for s in
                  ([s for leg in [l] + l.get("alts", []) for s in leg["stops"]] if l["k"] == "r" else
                   [l.get("stop") or l.get("near")] if l["k"] == "h" else [])}
    used_lines = {leg["line"] for it in shown for l in it["legs"] if l["k"] == "r" for leg in [l] + l.get("alts", [])}
    out = lambda it: {"dep": it["dep"], "arr": it["arr"], "tags": it.get("tags", []), "legs": it["legs"],
                      **kav.fare_field(dict(it, legs=it["legs"][1:]), lines, stops)}
    return {"it": [out(i) for _, i in main], "better": [out(i) for _, i in better],
            **({"without": {"dep" if arrive else "arr": plain}} if quicker else {}),
            "drive": {"sec": road.total, "m": round(road.length), "live": live},
            "stops": {k: v for k, v in stops.items() if k in used_stops},
            "lines": {k: v for k, v in lines.items() if k in used_lines},
            "agencies": {str(lines[k][5]): agencies.get(str(lines[k][5]), "") for k in used_lines}, "errors": []}


def walk_is_better(kav, walk, ridden, ready, by, arrive, lines):
    """Whether walking all the way from a place beats the best ride from it."""
    on_foot = kav.rider_cost()["walk"] * sum(l["arr"] - l["dep"] for l in walk["legs"]) / 60
    return on_foot <= cost(kav, ridden, ready, by, arrive, lines) + 6


def total(kav, it, p, when, by, arrive, lines):
    on = dict(it, legs=it["legs"][1:])
    if it["rides"]:
        rest = cost(kav, on, it["legs"][0]["arr"], by, arrive, lines)
    else:
        rest = kav.rider_cost()["walk"] * sum(l["arr"] - l["dep"] for l in on["legs"]) / 60
    # Leaving at a time the drive is minutes like any ride's; arriving by one, what counts is how late the rider can leave.
    drive = (by - it["dep"] - (it["arr"] - it["legs"][0]["arr"])) / 60 if arrive else p.after / 60
    return drive + rest + p.detour / 60


def kept_apart(ways, arrive):
    """The ways worth showing, the best first: not one that gets there long after the best (leaves long before it,
    arriving by a time), nor another place for the same bus: the ride that is most of the way on."""
    out, buses = [], set()
    for p, it in ways:
        if out:
            best = out[0][1]
            span = max(1800, 0.5 * (best["arr"] - best["dep"]))
            late = best["dep"] - it["dep"] if arrive else it["arr"] - best["arr"]
            if late > span:
                continue
        ride = max((l for l in it["legs"] if l["k"] == "r"), key=lambda l: l["arr"] - l["dep"], default=None)
        bus = (ride["line"], ride["trip"]) if ride else "walk"
        if bus in buses:
            continue
        buses.update([(l["line"], l["trip"]) for l in it["legs"] if l["k"] == "r"] or ["walk"])
        out.append((p, it))
    return out


def asked(kav, found, came):
    """The answer to a request that matches PATH: (status, body)."""
    numbers = [float(x) for x in found.groups()[:6]]
    frm, to, driver = (tuple(numbers[i:i + 2]) for i in (0, 2, 4))
    when, way, modes, via, detour, seconds, road, letters = found.groups()[6:]
    via = [(float(lat), float(lon)) + tuple(int(m) * 60 for m in stay if int(m))
           for lat, lon, *stay in (p.split(",") for p in via.split(";"))] if via else []
    if not all(kav.inside(*p[:2]) for p in [frm, to, driver] + via):
        return 400, {"error": "outside the timetable's area"}
    if metres(frm, driver) < 300:
        return 400, {"error": "the driver isn't going anywhere"}
    given = None
    if road:
        try:
            points = kav.decode(base64.urlsafe_b64decode(road + "=" * (-len(road) % 4)).decode("ascii"))
            if len(points) < 2 or not int(seconds) or not all(kav.inside(*p) for p in points):
                raise ValueError()
            # The road has to be the one between these two places.
            if metres(points[0], frm) > 3000 or metres(points[-1], driver) > 3000:
                raise ValueError()
            given = (int(seconds), points)
        except (ValueError, IndexError):
            return 400, {"error": "not a road"}
    modes = [int(m) for m in modes.split(",")] if modes else []
    try:
        body = kav.as_rider(kav.asked_as(letters), answer, kav, frm, to, driver, int(when), way, modes, via, int(detour or 0), given, came)
    except Exception as e:
        kav.log("tremp failed:", repr(e))
        return 503, {"error": "the planner didn't answer"}
    return (404, {"error": "no way to drive there"}) if body is None else (200, body)
