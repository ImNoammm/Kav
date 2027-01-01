"""What the road ahead of a bus takes, stretch by stretch (from one stop to the next), for the last look at its times before
they go to live.py (eta.Look): the usual time of every stretch in every half hour, from the days before; how much slower the
buses of any line took it lately; where on its stretch the bus is; and how it has kept to those times itself.

The network (eta.Model) goes by differences between whole trips' medians, and by the stretches whose two stops a bus named one
after the other. Buses pass short stretches without naming both stops, so those it sees run slow. Here a bus that named two
stops up to JUMP stretches apart says something of each stretch between them (Roads.share), so the times add up along the way."""
import datetime
import os
import zoneinfo

import numpy as np
import polars as pl

ISRAEL = zoneinfo.ZoneInfo("Asia/Jerusalem")
SLOTS = 48  # the half hours of the clock
JUMP = 6  # stretches between two named stops, at most, for the time between them to be shared out
BACK, HALF = 28, 14.0  # days before that the usual times come from, and after how many a day counts half
ROUTE_LEAN, PAIR_LEAN = 4.0, 6.0  # buses' worth of every line's time a route's own leans on, and of the whole day's that one does
LATELY = 2700.0  # seconds after which a bus's time on a stretch says a third as much of how it runs now
WINDOW = 3 * 3600  # and past which it's left out
FEW = 2.0  # buses' worth of the usual time that what buses took lately leans on
NEAR = 300  # a place reported longer ago than this isn't used


def midnight(day):
    return int(datetime.datetime.combine(day, datetime.time(), ISRAEL).timestamp())


class Roads:
    """Every route's stops, one row each by route and place on the trip (row i), and the stretch from each to the next."""

    def __init__(self, stops):
        """stops: route, order, code, dist (meters along the route), sched (seconds after setting out), a route's once."""
        s = stops.select(pl.col("route").cast(pl.Int64), pl.col("order").cast(pl.Int64), pl.col("code").cast(pl.Int64),
                         pl.col("dist").cast(pl.Float64), pl.col("sched").cast(pl.Float64)).sort("route", "order")
        s = s.with_columns(pl.col("dist").fill_null(strategy="forward").fill_null(0))
        self.route, self.order, self.code, self.dist, self.sched = (s[c].to_numpy() for c in s.columns)
        self.n = s.height
        self.key = self.route * 1000 + self.order
        after = lambda x: np.r_[x[1:], 0]
        # The last stop of a route has no stretch after it, nor has one with a place missing after it.
        self.leg = after(self.key) == self.key + 1
        self.meters = np.where(self.leg, after(self.dist) - self.dist, 0).clip(0)
        self.planned = np.where(self.leg, after(self.sched) - self.sched, 0).clip(0)
        # How a time over several stretches is shared among them: by the timetable and the road (8 m/s) together.
        self.share = np.where(self.leg, self.planned + self.meters / 8 + 5, 0)
        self.shares = np.r_[0, np.cumsum(self.share)]
        # The same two stops one after the other on any line are one piece of road.
        self.next_code = np.where(self.leg, after(self.code), -1)
        _, self.pair = np.unique(np.where(self.leg, self.code * 10_000_000 + self.next_code, -1), return_inverse=True)
        self.pairs = int(self.pair.max()) + 1 if self.n else 0

    def rows(self, route, order):
        """The row of each route's place, -1 where it has none."""
        key = np.asarray(route, np.int64) * 1000 + np.asarray(order, np.int64)
        i = np.searchsorted(self.key, key).clip(0, max(self.n - 1, 0))
        return np.where(self.key[i] == key, i, -1)

    def named(self, rows):
        """The recorded rows (route, start_sec, order, code, at) of one service day as (run, row, at), by run and place: a run
        that named a stop twice left out as two buses on one trip, and so is a stop named before one earlier on its way."""
        x = rows.select(pl.col("route").cast(pl.Int64), pl.col("start_sec").cast(pl.Int64), pl.col("order").cast(pl.Int64),
                        pl.col("code").cast(pl.Int64), pl.col("at").cast(pl.Int64)).sort("route", "start_sec", "order")
        run = x["route"].to_numpy() * 1_000_000 + x["start_sec"].to_numpy() + 100_000
        order, code, at = (x[c].to_numpy() for c in ("order", "code", "at"))
        twice = np.r_[False, (run[1:] == run[:-1]) & (order[1:] == order[:-1])]
        keep = ~np.isin(run, run[twice]) if twice.any() else np.ones(len(run), bool)
        i = self.rows(x["route"].to_numpy(), order)
        keep &= (i >= 0) & (self.code[i] == code) if self.n else False
        run, i, at = run[keep], i[keep], at[keep]
        if len(run):
            # the latest time so far within each run: the runs' own times a day apart, so one running maximum does for all
            start = np.r_[True, run[1:] != run[:-1]]
            apart = (np.cumsum(start) - 1) * 10_000_000 + (at - at.min())
            ok = apart >= np.maximum.accumulate(apart)
            run, i, at = run[ok], i[ok], at[ok]
        return run, i, at

    def drives(self, named):
        """Each stretch a bus drove, from named(): the stretch, when it began, when its end was known, its seconds, and
        over how many stretches the time was shared out."""
        run, i, at = named
        ok = (run[1:] == run[:-1]) & (i[1:] - i[:-1] <= JUMP) & (at[1:] - at[:-1] <= 3600)
        a, b, since, until = i[:-1][ok], i[1:][ok], at[:-1][ok], at[1:][ok]
        n = b - a
        of = np.repeat(np.arange(len(n)), n)
        leg = a[of] + np.arange(len(of)) - np.repeat(np.cumsum(n) - n, n)
        whole = np.maximum(self.shares[b] - self.shares[a], 1e-9)[of]
        took = (until - since)[of] * self.share[leg] / whole
        began = since[of] + (until - since)[of] * (self.shares[leg] - self.shares[a[of]]) / whole
        good = self.leg[leg]
        return leg[good], began[good], until[of][good], took[good], n[of][good]

    def day_sums(self, rows, day):
        """A day's seconds on every stretch in every half hour, added up, and how many buses."""
        leg, began, _, took, _ = self.drives(self.named(rows))
        took = took.clip(0.15 * self.share[leg], 5 * self.share[leg] + 120)
        slot = leg * SLOTS + ((began.astype(np.int64) - midnight(day)) // 1800).clip(0, 60) % SLOTS
        size = self.n * SLOTS
        return (np.bincount(slot, took, size).astype(np.float32).reshape(-1, SLOTS),
                np.bincount(slot, minlength=size).astype(np.float32).reshape(-1, SLOTS))

    def usual(self, days, day):
        """Each stretch's usual seconds in every half hour of `day`, from the days before of its kind (days: each with its
        day_sums()): the route's own, leaning on every line's over the same two stops then, and that on theirs all day."""
        total, count = np.zeros((self.n, SLOTS), np.float32), np.zeros((self.n, SLOTS), np.float32)
        for past, (s, n) in days:
            weight = np.float32(0.5 ** ((day - past).days / HALF))
            total += weight * s
            count += weight * n
        # a half hour leans on the ones beside it
        total, count = (x + 0.5 * np.roll(x, 1, 1) + 0.5 * np.roll(x, -1, 1) for x in (total, count))
        share = self.share.astype(np.float32)
        spent, due = np.zeros((self.pairs, SLOTS), np.float32), np.zeros((self.pairs, SLOTS), np.float32)
        np.add.at(spent, self.pair, total)
        np.add.at(due, self.pair, count * share[:, None])
        # A piece of road nobody has driven yet takes its share as the country's roads do.
        everywhere = float(spent.sum(dtype=np.float64) / max(due.sum(dtype=np.float64), 1)) or 0.5
        all_day = (spent.sum(1) + 20 * everywhere) / (due.sum(1) + 20)
        lean = PAIR_LEAN * np.bincount(self.pair, share, self.pairs) / np.maximum(np.bincount(self.pair, minlength=self.pairs), 1)
        pace = (spent + (lean * all_day)[:, None]) / (due + np.maximum(lean, 1e-3)[:, None])
        out = (total + ROUTE_LEAN * pace[self.pair] * share[:, None]) / (count + ROUTE_LEAN)
        out[~self.leg] = 0
        return out.astype(np.float32)


def save_sums(path, roads, sums):
    """A day's day_sums() with the stops they're of, so a later timetable can take them (load_sums())."""
    s, n = sums
    some = n.any(1)
    with open(path + ".part", "wb") as f:
        np.savez_compressed(f, key=roads.key[some], code=roads.code[some], next=roads.next_code[some], s=s[some], n=n[some].astype(np.uint16))
    os.replace(path + ".part", path)


def load_sums(path, roads):
    """day_sums() from save_sums()'s file, on the stretches that are still between the same two stops."""
    z = np.load(path)
    key = z["key"]
    i = np.searchsorted(roads.key, key).clip(0, max(roads.n - 1, 0))
    ok = (roads.key[i] == key) & (roads.code[i] == z["code"]) & (roads.next_code[i] == z["next"])
    s, n = np.zeros((roads.n, SLOTS), np.float32), np.zeros((roads.n, SLOTS), np.float32)
    s[i[ok]], n[i[ok]] = z["s"][ok], z["n"][ok]
    return s, n


class Now:
    """The road at one moment: what each stretch takes usually, and by the buses that took it lately, added up along every
    route, from the day's recorded rows by then."""

    def __init__(self, roads, usual, rows, day, now):
        self.roads, self.now = roads, now
        # An hour more than the road is judged by, for the times of a bus's own stops before.
        self.run, self.i, self.at = roads.named(rows.filter(pl.col("at") > now - WINDOW - 3600))
        self.place = self.run * 1000 + roads.order[self.i]
        leg, began, seen, took, n = roads.drives((self.run, self.i, self.at))
        late = seen > now - WINDOW
        leg, began, seen, took, n = leg[late], began[late], seen[late], took[late], n[late]
        start = midnight(day)
        then = usual[leg, ((began.astype(np.int64) - start) // 1800).clip(0, 60) % SLOTS].astype(np.float64).clip(5)
        slower = (took / then - 1).clip(-0.8, 3)
        weight = np.exp((seen - now) / LATELY) / n
        known = np.bincount(roads.pair[leg], weight, roads.pairs)
        slower = np.bincount(roads.pair[leg], weight * slower, roads.pairs) / (known + FEW)
        # The half hours' times are theirs at the half: now is between two of them.
        slot, part = divmod(now - start, 1800)
        part = part / 1800 + 0.5
        first = slot - 1 if part < 1 else slot
        part %= 1
        at = lambda k: (1 - part) * usual[:, (first + k) % SLOTS] + part * usual[:, (first + k + 1) % SLOTS]
        usually = at(0).astype(np.float64)
        along = lambda x: np.r_[0, np.cumsum(np.where(roads.leg, x, 0).astype(np.float64))]
        self.sums = {"now": along(usually), "later": along(at(1)), "slow": along(usually * slower[roads.pair]),
                     "m": along(roads.meters), "sched": along(roads.planned)}

    def reached(self, run, order):
        """When each run named its place on the trip, 0 where it hasn't."""
        if not len(self.place):
            return np.zeros(len(run), np.int64)
        key = run * 1000 + order
        k = np.searchsorted(self.place, key).clip(0, len(self.place) - 1)
        return np.where(self.place[k] == key, self.at[k], 0)

    def line_before(self, i, at):
        """When a bus of the route last named each stop (row) before each time, 0 where none has lately."""
        if not len(self.at):
            return np.zeros(len(i), np.int64)
        late = self.at > self.now - WINDOW
        stop, when = self.i[late], self.at[late]
        by = np.lexsort((when, stop))
        stop, when = stop[by], when[by]
        start = self.now - WINDOW
        k = np.searchsorted(stop * 100_000 + (when - start), i * 100_000 + (at - start).clip(0, 99_999)) - 1
        ok = k >= 0
        k = k.clip(0)
        return np.where(ok & (len(stop) > 0) & (stop[k] == i), when[k], 0) if len(stop) else np.zeros(len(i), np.int64)


INPUTS = ["age", "frac", "left_m", "passed", "k_now", "p_now", "k_later", "k_slow", "p_slow", "k_m", "k_sched", "p_sched", "leg",
          "from_stop", "from_place", "live_stop", "live_place", "place_on_trip", "last", "own3", "own8", "own20", "late", "headway"]


def inputs(asked, moment, places):
    """INPUTS for the times asked (route, start_sec, first, t, order_j, and of a bus that has reached a stop order, that stop,
    and elapsed, the seconds since; a bus just set out has neither): `asked` with a column each, null where it can't be told.
    moment: Now; places: each bus's place (route, first, dist, recorded: eta.places()), or None."""
    roads, now, sums = moment.roads, moment.now, moment.sums
    x = asked.select(pl.col("route").cast(pl.Int64), pl.col("start_sec").cast(pl.Int64), pl.col("first").cast(pl.Int64),
                     pl.col("order_j").cast(pl.Int64),
                     (pl.col("order").cast(pl.Int64) if "order" in asked.columns else pl.lit(None, pl.Int64)).fill_null(1).alias("order"),
                     (pl.col("elapsed").cast(pl.Float64) if "elapsed" in asked.columns else pl.lit(None, pl.Float64)).alias("elapsed"))
    if places is None or places.height == 0:
        x = x.with_columns(pl.lit(None, pl.Float64).alias("dist"), pl.lit(None, pl.Float64).alias("recorded"))
    else:
        x = x.join(places.select(pl.col("route").cast(pl.Int64), pl.col("first").cast(pl.Int64), pl.col("dist").cast(pl.Float64),
                                 pl.col("recorded").cast(pl.Float64)).unique(["route", "first"], keep="first"),
                   on=["route", "first"], how="left", maintain_order="left")
    route, start, first, order_j, order, elapsed, at, recorded = (x[c].to_numpy() for c in x.columns)
    elapsed = np.where(np.isnan(elapsed), now - first, elapsed)
    j, k = roads.rows(route, order_j), roads.rows(route, order)
    ok = (j >= 0) & (k >= 0)
    j, k = np.where(ok, j, 0), np.where(ok, k, 0)
    age = now - recorded
    with np.errstate(invalid="ignore"):
        placed = ok & (age <= NEAR) & (at >= roads.dist[k] - 150) & (at <= roads.dist[j] + 100)
    at, age = np.where(placed, at, 0), np.where(placed, age, 0)
    begin, end = np.searchsorted(roads.route, route), np.searchsorted(roads.route, route, side="right") - 1
    # The stretch it is on by its place, a few stops past the one it named at most.
    c = k.copy()
    for _ in range(12):
        on = np.minimum(c + 1, roads.n - 1)
        c = np.where(placed & (c + 1 < j) & (roads.dist[on] <= at), c + 1, c)
    along = np.where(placed, ((at - roads.dist[c]) / roads.meters[c].clip(20)).clip(0, 1), 0)
    ahead = lambda name: sums[name][j] - sums[name][k]
    left = lambda name: sums[name][j] - sums[name][c] - along * (sums[name][c + 1] - sums[name][c])
    out = {"age": (age, placed), "frac": (along, placed), "left_m": (roads.dist[j] - at, placed), "passed": (c - k, ok)}
    for name in ("now", "later", "slow", "m", "sched"):
        out["k_" + name] = ahead(name), ok
        if name in ("now", "slow", "sched"):
            out["p_" + name] = left(name), placed
    out["leg"] = sums["now"][k + 1] - sums["now"][k], ok
    out["from_stop"], out["from_place"] = (ahead("now") - elapsed, ok), (left("now") - age, placed)
    out["live_stop"], out["live_place"] = (ahead("now") + ahead("slow") - elapsed, ok), (left("now") + left("slow") - age, placed)
    out["place_on_trip"], out["last"] = ((j - begin) / (end - begin).clip(1), ok), (end - j, ok)
    # Its own time over its last stretches against what they take usually.
    run = route * 1_000_000 + start + 100_000
    then = moment.reached(run, roads.order[k])
    for back in (3, 8, 20):
        a = np.maximum(k - back, np.minimum(begin, k))
        since, usually = moment.reached(run, roads.order[a]), sums["now"][k] - sums["now"][a]
        out["own%d" % back] = (then - since) / usually.clip(60) - 1, ok & (since > 0) & (then > 0) & (usually > 60)
    out["late"] = now - elapsed - first - roads.sched[k], ok
    before = moment.line_before(k, (now - elapsed).astype(np.int64))
    out["headway"] = now - elapsed - before, ok & (before > 0)
    return asked.with_columns([pl.Series(name, np.where(good, value, np.nan), dtype=pl.Float32).fill_nan(None) for name, (value, good) in out.items()])
