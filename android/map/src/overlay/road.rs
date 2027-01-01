// The roads lines are drawn along. Places are whole numbers, 2^32 to the world (a 16th of a pixel at Kav's zoom 20), so
// they mean the same in every buffer and nothing trembles however far a road goes.
use std::sync::Arc;

pub type Place = [u32; 2];

const WORLD: f64 = 4294967296.0;

pub fn place(x: f64, y: f64) -> Place { [(x * WORLD) as u32, (y * WORLD) as u32] }
pub fn world(p: Place) -> (f64, f64) { (p[0] as f64 / WORLD, p[1] as f64 / WORLD) }

// Units to a metre at this height of the world.
pub fn metre(y: f64) -> f64 { WORLD / (40075016.7 * crate::geo::lat(y).to_radians().cos().max(0.01)) }

fn gap(a: Place, b: Place) -> (f64, f64) { (b[0] as f64 - a[0] as f64, b[1] as f64 - a[1] as f64) }

// The place on a..b nearest to p: how far it is, and what share of a..b lies before it.
pub fn beside(p: Place, a: Place, b: Place) -> (f64, f64) {
    let ((dx, dy), (px, py)) = (gap(a, b), gap(a, p));
    let len2 = dx * dx + dy * dy;
    let t = if len2 == 0.0 { 0.0 } else { ((px * dx + py * dy) / len2).clamp(0.0, 1.0) };
    ((px - dx * t).hypot(py - dy * t), t)
}

#[derive(Debug, Default)]
pub struct Road {
    pub points: Vec<Place>,
    // The way to each point.
    pub along: Vec<u32>,
    // How coarse a drawing may be before it does without the point: the distance the line would move by.
    rank: Vec<f32>,
    // The same line as it is drawn far out, straight on through its roundabouts (round.rs), if it has any.
    far: Option<Far>,
    pub low: Place, pub high: Place,
    pub hash: u64,
}

// by: how far each point moves, in STEPs, for the zooms where the line goes over from one to the other. rounds: the stretches of
// points that do, with the box around each.
#[derive(Debug)]
struct Far { points: Vec<Place>, rank: Vec<f32>, by: Vec<[i8; 2]>, rounds: Vec<(std::ops::Range<usize>, [Place; 2])> }
// Units: 0.3 m on the ground at most. A move of 127 of them is over round.rs's furthest.
pub const STEP: f64 = 32.0;

impl Road {
    // points: world 0..1. Off the draw thread: a road of thousands of points takes a millisecond or two.
    pub fn new(points: impl IntoIterator<Item = (f64, f64)>) -> Arc<Road> { Arc::new(Road::of(points)) }

    // One that is driven: what the app's lines are along.
    pub fn driven(points: impl IntoIterator<Item = (f64, f64)>) -> Arc<Road> {
        let mut r = Road::of(points);
        let Some(&at) = r.points.first() else { return Arc::new(r) };
        let unit = 1.0 / metre(world(at).1);
        let metres: Vec<[f64; 2]> = r.points.iter().map(|&p| { let (x, y) = gap(at, p); [x * unit, -y * unit] }).collect();
        r.far = super::round::calm(&metres).map(|moved| {
            let by: Vec<[i8; 2]> = moved.iter().map(|m| [m[0], -m[1]].map(|m| (m / unit / STEP).round() as i8)).collect();
            let points: Vec<Place> = r.points.iter().zip(&by).map(|(p, by)| [0, 1].map(|c| (p[c] as i64 + by[c] as i64 * STEP as i64) as u32)).collect();
            let mut rounds: Vec<(std::ops::Range<usize>, [Place; 2])> = Vec::new();
            for i in (1..by.len()).filter(|&i| by[i - 1] != [0; 2] || by[i] != [0; 2]) {
                match rounds.last_mut() { Some((on, _)) if on.end == i => on.end = i + 1, _ => rounds.push((i - 1..i + 1, [[0; 2]; 2])) }
            }
            for (on, around) in &mut rounds { *around = [u32::min, u32::max].map(|f| on.clone().map(|i| r.points[i]).reduce(|a, b| [f(a[0], b[0]), f(a[1], b[1])]).unwrap_or_default()); }
            Far { rank: ranks(&points), points, by, rounds }
        });
        Arc::new(r)
    }

    fn of(points: impl IntoIterator<Item = (f64, f64)>) -> Road {
        let mut r = Road { low: [u32::MAX; 2], ..Road::default() };
        let mut way = 0.0;
        for (x, y) in points {
            if !x.is_finite() || !y.is_finite() { continue; }
            let p = place(x, y);
            if let Some(&last) = r.points.last() {
                if last == p { continue; }
                let (dx, dy) = gap(last, p);
                way += dx.hypot(dy);
            }
            for i in 0..2 { r.low[i] = r.low[i].min(p[i]); r.high[i] = r.high[i].max(p[i]); }
            r.points.push(p);
            r.along.push(way as u32);
        }
        r.rank = ranks(&r.points);
        r.hash = hash(&r.points);
        r
    }

    pub fn length(&self) -> u32 { self.along.last().copied().unwrap_or(0) }

    // The points a drawing has that may be off by so many units.
    pub fn at(&self, off: f32) -> impl Iterator<Item = (Place, u32)> + '_ {
        self.points.iter().zip(&self.along).zip(&self.rank).filter(move |(_, &r)| r > off).map(|((&p, &a), _)| (p, a))
    }

    // The same far out.
    pub fn far(&self, off: f32) -> impl Iterator<Item = (Place, u32)> + '_ {
        let (points, rank) = self.far.as_ref().map_or((&self.points, &self.rank), |f| (&f.points, &f.rank));
        points.iter().zip(&self.along).zip(rank).filter(move |(_, &r)| r > off).map(|((&p, &a), _)| (p, a))
    }

    // How far each of at()'s points moves far out.
    pub fn by(&self, off: f32) -> impl Iterator<Item = [i8; 2]> + '_ {
        self.rank.iter().enumerate().filter(move |(_, &r)| r > off).map(|(i, _)| self.far.as_ref().map_or([0; 2], |f| f.by[i]))
    }

    pub fn has_rounds(&self) -> bool { self.far.is_some() }

    // For a place within so many units of a stretch that moves far out: how far from it, and how far it moves there, in STEPs.
    pub fn moves(&self, p: Place, within: f64) -> Option<(f64, [f64; 2])> {
        let f = self.far.as_ref()?;
        let near = |[low, high]: &[Place; 2]| (0..2).all(|c| p[c] as f64 + within >= low[c] as f64 && p[c] as f64 - within <= high[c] as f64);
        f.rounds.iter().filter(|r| near(&r.1)).flat_map(|r| r.0.clone().skip(1)).map(|i| {
            let (d, t) = beside(p, self.points[i - 1], self.points[i]);
            (d, [0, 1].map(|c| f.by[i - 1][c] as f64 * (1.0 - t) + f.by[i][c] as f64 * t))
        }).filter(|m| m.0 <= within).min_by(|a, b| a.0.total_cmp(&b.0))
    }

    // Where it is so far along.
    pub fn place(&self, along: f64) -> Place {
        let i = self.along.partition_point(|&a| (a as f64) < along);
        if i == 0 { return self.points.first().copied().unwrap_or_default(); }
        let (Some(&a), Some(&b)) = (self.points.get(i - 1), self.points.get(i)) else { return self.points.last().copied().unwrap_or_default() };
        let t = (along - self.along[i - 1] as f64) / ((self.along[i] - self.along[i - 1]) as f64).max(1.0);
        let (dx, dy) = gap(a, b);
        [(a[0] as f64 + dx * t) as u32, (a[1] as f64 + dy * t) as u32]
    }

    // The nearest place on it: how far off it is, and how far along.
    pub fn nearest(&self, p: Place) -> (f64, f64) {
        let mut best = (f64::MAX, 0.0);
        for (s, a) in self.points.windows(2).zip(self.along.windows(2)) {
            let (d, t) = beside(p, s[0], s[1]);
            if d < best.0 { best = (d, a[0] as f64 + (a[1] - a[0]) as f64 * t); }
        }
        best
    }
}

fn hash(points: &[Place]) -> u64 { points.iter().flatten().fold(0xcbf29ce484222325, |h, &v| (h ^ v as u64).wrapping_mul(0x100000001b3).rotate_left(23)) }

// The roads in use, so one handed over again isn't measured again.
#[derive(Default)]
pub struct Roads(std::sync::Mutex<std::collections::HashMap<u64, std::sync::Weak<Road>>>);

impl Roads {
    pub fn get(&self, points: &[(f64, f64)]) -> Arc<Road> {
        let mut places: Vec<Place> = points.iter().filter(|p| p.0.is_finite() && p.1.is_finite()).map(|&(x, y)| place(x, y)).collect();
        places.dedup();
        let key = hash(&places);
        if let Some(r) = self.0.lock().unwrap_or_else(|e| e.into_inner()).get(&key).and_then(|r| r.upgrade()) { return r; }
        let road = Road::driven(points.iter().copied());
        let mut all = self.0.lock().unwrap_or_else(|e| e.into_inner());
        all.retain(|_, r| r.strong_count() > 0);
        all.insert(key, Arc::downgrade(&road));
        road
    }
}

// Douglas and Peucker's cutting, kept as a number a point: a point never outranks the one it was cut out under, so what a
// coarser drawing has a finer one has too.
fn ranks(points: &[Place]) -> Vec<f32> {
    let mut rank = vec![0f32; points.len()];
    let Some(last) = points.len().checked_sub(1) else { return rank };
    rank[0] = f32::INFINITY;
    rank[last] = f32::INFINITY;
    let mut left = vec![(0, last, f32::INFINITY)];
    while let Some((i, j, most)) = left.pop() {
        if j < i + 2 { continue; }
        let mut far = (-1.0, i + 1);
        for k in i + 1..j {
            let d = beside(points[k], points[i], points[j]).0;
            if d > far.0 { far = (d, k); }
        }
        let r = (far.0 as f32).min(most);
        rank[far.1] = r;
        left.push((i, far.1, r));
        left.push((far.1, j, r));
    }
    rank
}

// A route's roads in the order they are travelled, for one that draws itself (Kav's DrawnRoute): what share of the whole way
// lies before a place or a line.
pub struct Way { roads: Vec<(Arc<Road>, f64)>, total: f64 }

const NEAR_M: f64 = 40.0;

impl Way {
    pub fn new(roads: impl IntoIterator<Item = Arc<Road>>) -> Way {
        let mut total = 0.0;
        let roads = roads.into_iter().map(|r| { let from = total; total += r.length() as f64; (r, from) }).collect();
        Way { roads, total }
    }

    // On the first road that passes the place, else on the nearest one.
    pub fn reach(&self, x: f64, y: f64) -> f32 {
        let p = place(x, y);
        let near = NEAR_M * metre(y);
        let mut best = (f64::MAX, 0.0);
        for (r, from) in &self.roads {
            let (d, a) = r.nearest(p);
            if d < best.0 { best = (d, from + a); }
            if d < near { break; }
        }
        if self.total > 0.0 { (best.1 / self.total).clamp(0.0, 1.0) as f32 } else { 0.0 }
    }

    // Where a line that is a leg of the way, or a piece of one, begins and ends on it.
    pub fn span(&self, leg: usize, line: &Road) -> Option<[f32; 2]> {
        let (road, from) = self.roads.get(leg)?;
        let start = from + if road.hash == line.hash { 0.0 } else { road.nearest(*line.points.first()?).1 };
        (self.total > 0.0).then(|| [(start / self.total) as f32, ((start + line.length() as f64) / self.total) as f32])
    }
}
