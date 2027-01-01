// A group's lines. Their points lie on the GPU in pieces that never change: a line handed over again, in another place in the
// order, another color or fading, is only a row in a small table. Each piece has its lines' points once for every zoom level
// they're worth drawing coarser at.
use super::fade::{Change, Kept, Thing};
use super::road::{place, Road, STEP as MOVE};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

#[derive(Clone, Debug, Default)]
pub struct Line {
    // "" for one that is told by its road alone.
    pub id: String,
    pub road: Arc<Road>,
    // Colors 0..1, not premultiplied; widths in dp, the casing's whole width (0 for none).
    pub color: [f32; 4], pub width: f32,
    pub casing: f32, pub casing_color: [f32; 4],
    // Dash and space in dp along the line, the dash's round ends outside of it; 0 for a solid line.
    pub dash: [f32; 2],
    // Comes and goes with a fade; else at once.
    pub fades: bool,
    // The shares of the way it begins and ends at, for a route that draws itself (Way::span).
    pub span: Option<[f32; 2]>,
}

impl Thing for Line {
    fn key(&self) -> u64 { if self.id.is_empty() { self.road.hash } else { super::key(&self.id) } }
    fn change(&self, b: &Line) -> Change {
        let same = self.color == b.color && self.width == b.width && self.casing == b.casing && self.casing_color == b.casing_color && self.dash == b.dash;
        if !same || self.road.hash != b.road.hash { Change::Look } else { Change::Same }
    }
    fn fades(&self) -> bool { self.fades }
}

// A point as the GPU has it. line: which of its piece's lines; none between two levels. by: how far it moves far out (Road::by).
#[repr(C)]
#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Point { pub x: u32, pub y: u32, pub along: u32, pub line: u16, pub by: [i8; 2] }
const NONE: Point = Point { x: 0, y: 0, along: 0, line: u16::MAX, by: [0; 2] };

// Kav's zooms: a level's points are right for zooms from it to the next one. The last has them all.
pub const FIRST_LEVEL: usize = 7;
pub const LEVELS: usize = 12;
// How far off a line may be drawn, in pixels, at a level's far end.
const OFF_PX: f64 = 0.25;

// The zooms between which a line goes over from its calm way through a roundabout to the real one, round the island. Levels that end
// before have only the first.
pub const FAR: [f64; 2] = [17.0, 18.3];
pub fn far(zoom: f64) -> f32 { ((FAR[1] - zoom) / (FAR[1] - FAR[0])).clamp(0.0, 1.0) as f32 }

// A place that moves by so much far out, at this share of it; world.
pub fn moved(x: f64, y: f64, by: [i8; 2], far: f32) -> (f64, f64) {
    let step = MOVE * far as f64 / 4294967296.0;
    (x + by[0] as f64 * step, y + by[1] as f64 * step)
}

pub fn level(zoom: f64) -> usize { (zoom.floor().max(0.0) as usize).clamp(FIRST_LEVEL, FIRST_LEVEL + LEVELS - 1) - FIRST_LEVEL }

fn off(level: usize) -> f32 {
    if level + 1 == LEVELS { return -1.0; }
    // World units to a pixel where the level ends: 2^32 units, 2^(8 + zoom) pixels.
    (OFF_PX * (24.0 - (FIRST_LEVEL + level + 1) as f64).exp2()) as f32
}

pub struct Piece {
    pub uid: u64,
    roads: Vec<Arc<Road>>,
    pub points: Vec<Point>,
    // For each level, each line's stretch.
    levels: Vec<Vec<Stretch>>,
}

// A line's points at a level, and the box around every STEP of them: what is off the screen isn't drawn.
#[derive(Clone)]
struct Stretch { first: u32, count: u32, boxes: Vec<Box4> }
// West, north, east, south.
pub type Box4 = [u32; 4];
const STEP: usize = 64;
fn meet(a: &Box4, b: &Box4) -> bool { a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3] }

impl Piece {
    pub(super) fn new(roads: Vec<Arc<Road>>) -> Piece {
        let mut points = vec![NONE];
        let mut levels: Vec<Vec<Stretch>> = Vec::with_capacity(LEVELS);
        for level in (0..LEVELS).rev() {
            let calm = ((FIRST_LEVEL + level) as f64) < FAR[0];
            let from = points.len();
            let mut at = Vec::with_capacity(roads.len());
            for (i, r) in roads.iter().enumerate() {
                let first = points.len();
                // More lines than a piece has numbers for are more than any phone draws.
                let line = i.min(u16::MAX as usize - 1) as u16;
                if calm { points.extend(r.far(off(level)).map(|(p, along)| Point { x: p[0], y: p[1], along, line, by: [0; 2] })); }
                else { points.extend(r.at(off(level)).zip(r.by(off(level))).map(|((p, along), by)| Point { x: p[0], y: p[1], along, line, by })); }
                // A step's last point is the next one's first.
                let boxes = (first..points.len()).step_by(STEP).map(|i| points[i..(i + STEP + 1).min(points.len())].iter()
                    .fold([u32::MAX, u32::MAX, 0, 0], |b, p| {
                        let on = [(p.x, p.by[0]), (p.y, p.by[1])].map(|(at, by)| (at as i64 + by as i64 * MOVE as i64) as u32);
                        [b[0].min(p.x).min(on[0]), b[1].min(p.y).min(on[1]), b[2].max(p.x).max(on[0]), b[3].max(p.y).max(on[1])]
                    })).collect();
                at.push(Stretch { first: first as u32, count: (points.len() - first) as u32, boxes });
            }
            // The same points as the level under it: drawn from there.
            let same = !calm || (FIRST_LEVEL + level + 1) as f64 <= FAR[0] - 1.0;
            if let Some(finer) = levels.last().filter(|f| same && f.iter().zip(&at).all(|(a, b)| a.count == b.count)) {
                points.truncate(from);
                levels.push(finer.clone());
            } else {
                points.push(NONE);
                levels.push(at);
            }
        }
        levels.reverse();
        Piece { uid: 0, roads, points, levels }
    }
}

// The roads of these lines that aren't known, each once.
pub(super) fn new_roads<'a>(lines: impl Iterator<Item = &'a Line>, known: impl Fn(u64) -> bool) -> Vec<Arc<Road>> {
    let mut seen = HashSet::new();
    lines.map(|l| l.road.clone()).filter(|r| r.points.len() >= 2 && !known(r.hash) && seen.insert(r.hash)).collect()
}

// The table's row for a line, as the shader reads it.
#[repr(C)]
#[derive(Copy, Clone, PartialEq, Debug, Default)]
pub struct Row {
    // Premultiplied, with all its fades in it.
    pub color: [f32; 4], pub casing: [f32; 4],
    // Half the widths, dash and space, in dp.
    pub size: [f32; 4],
    // The part of the way along it that shows: from and to, each as its high and low 16 bits.
    pub part: [f32; 4],
}
fn halves(a: u32, b: u32) -> [f32; 4] { [(a >> 16) as f32, (a & 0xffff) as f32, (b >> 16) as f32, (b & 0xffff) as f32] }

// A stretch of one piece's points drawn at once: lines that lie one after the other there and in the order.
#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Run { pub piece: usize, pub first: u32, pub count: u32, /* the first line's row, less its number in the piece */ pub shift: i32, pub block: usize, pub dashed: bool, pub solid: bool, pub cased: bool }

// Lines to a block of the table: 16 KB, which every phone binds at once.
pub const BLOCK: usize = 256;
// More pieces than this in a group are put together into one.
const MOST_PIECES: usize = 8;

#[derive(Default)]
pub struct Lines {
    pub kept: Vec<Kept<Line>>,
    // Each kept line's piece and number in it, in the same order.
    at: Vec<(usize, u32)>,
    pub pieces: Vec<Piece>,
    // The part shown of a line, by its key, in shares of its road (Put::Cut).
    pub cuts: HashMap<u64, [f64; 2]>,
}

impl Lines {
    // After kept changed: points for the roads that are new, and the pieces nobody draws from let go. ready: the new roads'
    // piece, if it was made already.
    pub fn place(&mut self, uids: &mut u64, ready: Option<Piece>) {
        let mut slot: HashMap<u64, (usize, u32)> = HashMap::new();
        for (p, piece) in self.pieces.iter().enumerate() { for (i, r) in piece.roads.iter().enumerate() { slot.insert(r.hash, (p, i as u32)); } }
        let used: HashSet<usize> = self.kept.iter().filter_map(|k| slot.get(&k.thing.road.hash)).map(|s| s.0).collect();
        let fresh = |known: &HashMap<u64, (usize, u32)>, kept: &[Kept<Line>]| {
            new_roads(kept.iter().map(|k| &k.thing), |h| known.contains_key(&h))
        };
        let mut new = fresh(&slot, &self.kept);
        if used.len() + !new.is_empty() as usize > MOST_PIECES { self.pieces.clear(); new = fresh(&HashMap::new(), &self.kept); }
        else { let mut i = 0; self.pieces.retain(|_| { i += 1; used.contains(&(i - 1)) }); }
        if !new.is_empty() {
            *uids += 1;
            let fits = |p: &Piece| new.iter().all(|r| p.roads.iter().any(|x| x.hash == r.hash));
            let piece = match ready { Some(p) if fits(&p) => p, _ => Piece::new(new) };
            self.pieces.push(Piece { uid: *uids, ..piece });
        }
        slot.clear();
        for (p, piece) in self.pieces.iter().enumerate() { for (i, r) in piece.roads.iter().enumerate() { slot.insert(r.hash, (p, i as u32)); } }
        let kept: HashSet<u64> = self.kept.iter().map(|k| k.key).collect();
        self.cuts.retain(|k, _| kept.contains(k));
        self.at = self.kept.iter().map(|k| slot.get(&k.thing.road.hash).copied().unwrap_or((0, 0))).collect();
    }

    // These on top of all others, the last one topmost.
    pub fn top(&mut self, keys: &[u64]) {
        let mut both: Vec<_> = self.kept.drain(..).zip(self.at.drain(..)).collect();
        both.sort_by_key(|(k, _)| keys.iter().position(|&x| x == k.key).map_or(0, |p| p + 1));
        (self.kept, self.at) = both.into_iter().unzip();
    }

    // The table for this moment. opacity: the group's. drawn: how much of the way is, for a route drawing itself.
    pub fn rows(&self, now: f32, lasts: f32, opacity: f32, drawn: f32, out: &mut Vec<Row>) {
        out.clear();
        out.extend(self.kept.iter().map(|k| {
            let l = &k.thing;
            let shown = k.fade.shown(now, lasts) * opacity;
            // A dark casing comes in slower than its line, or it would darken the road it comes in over.
            let under = if k.fade.kind == super::fade::Kind::In { shown * k.fade.shown(now, lasts).powi(2) } else { shown };
            let ink = |c: [f32; 4], a: f32| [c[0] * c[3] * a, c[1] * c[3] * a, c[2] * c[3] * a, c[3] * a];
            let all = l.road.length();
            let [mut from, mut to] = self.part(k);
            if let Some([a, b]) = l.span {
                if drawn < b { to = to.min((all as f64 * ((drawn - a) as f64 / ((b - a) as f64).max(1e-9)).clamp(0.0, 1.0)) as u32); }
            }
            from = from.min(to);
            Row {
                color: ink(l.color, shown), casing: ink(l.casing_color, under),
                size: [l.width / 2.0, l.casing / 2.0, l.dash[0], l.dash[1]], part: halves(from, to),
            }
        }));
    }

    // From where to where along its road a line shows.
    pub fn part(&self, k: &Kept<Line>) -> [u32; 2] {
        let all = k.thing.road.length();
        self.cuts.get(&k.key).map_or([0, all], |c| c.map(|s| (s * all as f64) as u32))
    }

    // view: what the camera sees, with room for half a line's width.
    pub fn runs(&self, level: usize, rows: &[Row], view: &Box4, out: &mut Vec<Run>) {
        out.clear();
        for (row, (&(p, i), r)) in self.at.iter().zip(rows).enumerate() {
            let Some(s) = self.pieces.get(p).and_then(|x| x.levels[level].get(i as usize)) else { continue };
            if s.count < 2 || r.part[..2] == r.part[2..] || r.color[3] <= 0.0 && r.casing[3] <= 0.0 { continue; }
            let (dashed, cased, shift) = (r.size[2] > 0.0, r.size[1] > 0.0, row as i32 - i as i32);
            for (n, b) in s.boxes.iter().enumerate() {
                let from = (n * STEP) as u32;
                let count = (STEP as u32 + 1).min(s.count - from);
                if count < 2 || !meet(b, view) { continue; }
                let first = s.first + from;
                match out.last_mut() {
                    Some(l) if l.piece == p && l.first + l.count >= first && l.shift == shift && l.block == row / BLOCK => {
                        l.count = first + count - l.first; l.dashed |= dashed; l.solid |= !dashed; l.cased |= cased;
                    }
                    _ => out.push(Run { piece: p, first, count, shift, block: row / BLOCK, dashed, solid: !dashed, cased }),
                }
            }
        }
    }

    // For taps: the lines from the top down, with the points drawn at this level.
    pub fn drawn(&self, level: usize) -> impl Iterator<Item = (&Kept<Line>, &[Point])> {
        self.kept.iter().zip(&self.at).rev().filter_map(move |(k, &(p, i))| {
            let piece = self.pieces.get(p)?;
            let s = piece.levels[level].get(i as usize)?;
            Some((k, piece.points.get(s.first as usize..(s.first + s.count) as usize)?))
        })
    }
}

// How far along a line's road a place is, for a cut there.
pub fn along(road: &Road, x: f64, y: f64) -> u32 { road.nearest(place(x, y)).1 as u32 }
