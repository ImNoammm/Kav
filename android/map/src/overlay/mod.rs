// What the app puts on the map, without any GL: groups of lines, dots, marks and areas (Kav's MapLine, MapDot, MapMarker, halos,
// the rider, and the extensions' shapes). draw/overlay.rs paints it, hit.rs finds what lies under a finger.
//
// The app hands a group's things over whole, as Kav's screens make them. What stayed is found by its id, or by its place,
// and only what is new reaches the GPU; what comes and goes fades by itself. A group's opacity, size, zooms and order are
// numbers of a frame: changing them builds nothing.
pub mod area;
pub mod fade;
pub mod images;
pub mod lines;
pub mod road;
pub mod round;

pub use area::Area;
pub use fade::Swap;
pub use lines::{Line, Piece};
pub use road::{Road, Roads, Way};

use fade::{merge, Change, Fade, Kept, Kind, Thing};
use images::Images;
use lines::Lines;
use road::Place;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Arc, Mutex};

// Kav's groups, painted from the lowest number up (TileMap's KAV_LAYERS). The vehicles' own layer goes in at VEHICLES.
pub mod group {
    pub const LINES_UNDER: i32 = 10;
    pub const LINES: i32 = 20;
    pub const DRIVEN: i32 = 30;
    pub const OVER_RIDES: i32 = 40;
    pub const EXT_SHAPES: i32 = 50;
    pub const DOTS_OUT: i32 = 60;
    pub const DOTS_STOPS: i32 = 70;
    pub const DOTS_IN: i32 = 80;
    pub const DOTS: i32 = 90;
    pub const MARKS: i32 = 100;
    pub const HALOS_OUT: i32 = 110;
    pub const HALOS: i32 = 120;
    pub const RIDER_HALO: i32 = 130;
    pub const LIVE_DOTS: i32 = 140;
    pub const RIDER: i32 = 150;
    pub const VEHICLES: i32 = 160;
    pub const PICKED: i32 = 170;
    pub const EXT_MARKS: i32 = 180;
}

// Places are world 0..1, colors 0..1 and not premultiplied, sizes in dp. id: the same thing from one hand-over to the next,
// "" for one that is the same while it keeps its place and size.
#[derive(Clone, Debug, Default)]
pub struct Dot {
    pub id: String, pub x: f64, pub y: f64, pub radius: f32, pub color: [f32; 4],
    // Around the radius.
    pub ring: f32, pub ring_color: [f32; 4],
    // The share of the way at which a route drawing itself gets here (Way::reach).
    pub reach: Option<f32>,
}

#[derive(Clone, Debug)]
pub struct Mark {
    pub id: String, pub x: f64, pub y: f64, pub icon: String,
    // Degrees clockwise. turns: lies on the ground and turns with the map, instead of upright on the screen.
    pub rotation: f32, pub turns: bool,
    // From its place. bottom: stands on its place instead of being centered on it.
    pub offset: [f32; 2], pub bottom: bool,
    pub scale: f32, pub alpha: f32,
    pub reach: Option<f32>,
}

impl Default for Mark {
    fn default() -> Mark {
        Mark { id: String::new(), x: 0.0, y: 0.0, icon: String::new(), rotation: 0.0, turns: false, offset: [0.0; 2], bottom: false, scale: 1.0, alpha: 1.0, reach: None }
    }
}

pub fn key(id: &str) -> u64 { id.bytes().fold(0xcbf29ce484222325, |h, b| (h ^ b as u64).wrapping_mul(0x100000001b3)) }
fn placed(p: Place, size: f32) -> u64 { key("") ^ ((p[0] as u64) << 32 | p[1] as u64).wrapping_mul(0x9e3779b97f4a7c15) ^ size.to_bits() as u64 }

impl Thing for Dot {
    fn key(&self) -> u64 { if self.id.is_empty() { placed(road::place(self.x, self.y), self.radius) } else { key(&self.id) } }
    fn change(&self, b: &Dot) -> Change {
        if self.x != b.x || self.y != b.y { Change::Moved }
        else if (self.color, self.ring_color, self.radius, self.ring) != (b.color, b.ring_color, b.radius, b.ring) { Change::Look } else { Change::Same }
    }
}

impl Thing for Mark {
    fn key(&self) -> u64 { if self.id.is_empty() { placed(road::place(self.x, self.y), 0.0) } else { key(&self.id) } }
    fn change(&self, b: &Mark) -> Change {
        if self.x != b.x || self.y != b.y { Change::Moved } else if self.icon != b.icon { Change::Look } else { Change::Same }
    }
}

// What the app asks for, in the order it is to happen. ms: how long it takes, 0 for at once.
pub enum Put {
    // ready: what Handed::ready gave for them, or None.
    Lines { group: i32, lines: Vec<Line>, ready: Option<Piece>, swap: Swap, ms: f32 },
    Dots { group: i32, dots: Vec<Dot>, swap: Swap, ms: f32 },
    Marks { group: i32, marks: Vec<Mark>, swap: Swap, ms: f32 },
    Areas { group: i32, areas: Vec<Area> },
    // These lines over the group's others, the last one topmost.
    Top { group: i32, ids: Vec<String> },
    // Only this part of a line shows, in shares of its road: the part driven.
    Cut { group: i32, id: String, from: f64, to: f64, ms: f32 },
    Opacity { group: i32, to: f32, ms: f32 },
    // All dots and marks of a group times this.
    Size { group: i32, by: f32 },
    Show { group: i32, on: bool },
    // Its dots breathe, as halos do.
    Pulse { group: i32, on: bool },
    // With the phone's animations off or its power saver on: nothing breathes.
    Calm(bool),
    // Premultiplied RGBA, 4 bytes a pixel, in real pixels.
    Image { name: String, width: u32, height: u32, rgba: Vec<u8> },
    DropImage(String),
    // A dot or mark goes along this from where it is. A hand-over meanwhile doesn't stop it.
    Glide { group: i32, id: String, path: Arc<Road>, ms: f32 },
    Turn { group: i32, id: String, rotation: f32 },
    Route(Route),
}

// A route that draws itself (Kav's RouteDraw): the lines with a span and what has a reach.
#[derive(Copy, Clone, PartialEq, Debug, Default)]
pub enum Route { /* nothing of it yet */ Hold, Draw { ms: f32 }, #[default] Whole }

// How long after the line gets there a stop takes to come in, as a share of the line's time, and a mark, as a share of the way.
pub const STOP_IN: f32 = 240.0 / 700.0;
pub const MARK_IN: f32 = 0.2;

#[derive(Copy, Clone, Debug)]
struct Ease { from: f32, to: f32, at: f64, lasts: f32 }
impl Ease {
    fn still(v: f32) -> Ease { Ease { from: v, to: v, at: 0.0, lasts: 0.0 } }
    fn value(&self, now: f64) -> f32 { if self.over(now) { self.to } else { self.from + (self.to - self.from) * ((now - self.at) as f32 / self.lasts).max(0.0) } }
    fn over(&self, now: f64) -> bool { now - self.at >= self.lasts as f64 }
}

// When a kind of thing in a group was last handed over, and how long its fades take.
#[derive(Copy, Clone, Debug, Default)]
pub struct Hand { pub at: f64, pub lasts: f32, until: f64, /* another number whenever something changed */ pub turn: u64 }
impl Hand {
    pub fn now(&self, now: f64) -> f32 { (now - self.at) as f32 }
    fn next<'a>(&mut self, now: f64, lasts: f32, turn: &mut u64, fades: impl Iterator<Item = &'a Fade>) {
        *turn += 1;
        *self = Hand { at: now, lasts, turn: *turn, until: fades.fold(0.0, |u: f64, f| u.max(now + (f.since + lasts) as f64)) };
    }
}

pub struct Group {
    pub areas: Vec<Area>, pub areas_turn: u64,
    pub edges: Lines, pub edges_hand: Hand,
    pub lines: Lines, pub lines_hand: Hand,
    pub dots: Vec<Kept<Dot>>, pub dots_hand: Hand,
    pub marks: Vec<Kept<Mark>>, pub marks_hand: Hand,
    opacity: Ease, size: f32, pub shows: bool, pub pulse: bool,
}

impl Default for Group {
    fn default() -> Group {
        Group {
            areas: Vec::new(), areas_turn: 0, edges: Lines::default(), edges_hand: Hand::default(), lines: Lines::default(), lines_hand: Hand::default(),
            dots: Vec::new(), dots_hand: Hand::default(), marks: Vec::new(), marks_hand: Hand::default(),
            opacity: Ease::still(1.0), size: 1.0, shows: true, pulse: false,
        }
    }
}

impl Group {
    pub fn shown(&self, now: f64) -> f32 { if self.shows { self.opacity.value(now) } else { 0.0 } }
    pub fn empty(&self) -> bool { self.areas.is_empty() && self.lines.kept.is_empty() && self.dots.is_empty() && self.marks.is_empty() }
    fn moving(&self, now: f64) -> bool { [&self.lines_hand, &self.dots_hand, &self.marks_hand].iter().any(|h| now < h.until) || !self.opacity.over(now) }
}

struct Glide { group: i32, key: u64, path: Arc<Road>, from: f64, /* how far off the path it set out */ off: [f64; 2], at: f64, lasts: f64 }
struct Cutting { group: i32, key: u64, was: [f64; 2], to: [f64; 2], at: f64, lasts: f64 }

// The roads of the lines each group was handed over last. The app's own, so handing over never waits for the drawing.
#[derive(Default)]
pub struct Handed(Mutex<HashMap<i32, HashSet<u64>>>);

impl Handed {
    // The points of the roads a group hasn't had, as the GPU takes them: made on the thread that hands the lines over, so the draw
    // thread doesn't have to.
    pub fn ready(&self, group: i32, lines: &[Line]) -> Option<Piece> {
        let now = lines.iter().map(|l| l.road.hash).collect();
        let known = self.0.lock().unwrap_or_else(|e| e.into_inner()).insert(group, now).unwrap_or_default();
        let new = lines::new_roads(lines.iter(), |h| known.contains(&h));
        (!new.is_empty()).then(|| Piece::new(new))
    }
}

pub struct Scene {
    pub groups: BTreeMap<i32, Group>, pub images: Images,
    pub now: f64, route: Route, route_at: f64, glides: Vec<Glide>, cuts: Vec<Cutting>,
    pulse: f64, calm: bool, turn: u64, uids: u64,
    // The lines' roads with a roundabout, as they lie on one another, and whether the lines have changed since.
    rounds: Vec<Arc<Road>>, pub new_lines: bool,
}

// Metres from a line up to which a dot or mark is on it, and from which it's a thing of its own.
const ON_LINE: [f64; 2] = [1.5, 6.0];

// More halos than this and they stop near their smallest: a phone draws hundreds of see-through circles for nothing.
const CROWD: usize = 150;
const BREATH: f64 = 2.8;

impl Default for Scene {
    fn default() -> Scene {
        Scene {
            groups: BTreeMap::new(), images: Images::new(2048), now: 0.0, route: Route::Whole, route_at: 0.0, glides: Vec::new(), cuts: Vec::new(),
            pulse: 0.0, calm: false, turn: 0, uids: 0, rounds: Vec::new(), new_lines: false,
        }
    }
}

impl Scene {
    // On to this time, seconds, with what the app asked for since. When the next frame is wanted: None once all is at rest.
    pub fn step(&mut self, now: f64, puts: impl IntoIterator<Item = Put>) -> Option<f64> {
        let passed = (now - self.now).clamp(0.0, 0.1);
        self.now = now;
        for p in puts { self.put(p); }
        if std::mem::take(&mut self.new_lines) { self.find_rounds(); }
        let groups = &self.groups;
        if self.images.settle(|| groups.values().flat_map(|g| g.marks.iter().map(|k| k.thing.icon.clone())).collect()) { self.replaced(); }
        self.go();
        // Those that left stay in their group until the next hand-over.
        let halos: usize = self.groups.values().filter(|g| g.pulse && g.shows && !(g.opacity.over(now) && g.opacity.to <= 0.0))
            .map(|g| g.dots.iter().filter(|k| k.fade.kind == Kind::In).count()).sum();
        let breathes = halos > 0 && !self.calm && (halos <= CROWD || breath(self.pulse) >= 0.88);
        if breathes { self.pulse = (self.pulse + passed) % BREATH; }
        let drawing = matches!(self.route, Route::Draw { .. });
        if drawing || !self.glides.is_empty() || !self.cuts.is_empty() || self.groups.values().any(|g| g.moving(now)) { Some(now) }
        // Under a pixel a step: thirty a second are enough.
        else if breathes { Some(now + 1.0 / 30.0) }
        else { None }
    }

    // Marks waiting for their picture, or holding its old place.
    fn replaced(&mut self) {
        self.turn += 1;
        for g in self.groups.values_mut().filter(|g| !g.marks.is_empty()) { g.marks_hand.turn = self.turn; }
    }

    fn find_rounds(&mut self) {
        let lines = self.groups.values().flat_map(|g| &g.lines.kept).filter(|k| k.fade.kind == Kind::In && k.thing.road.has_rounds());
        let new: Vec<Arc<Road>> = lines.map(|k| k.thing.road.clone()).collect();
        if new.iter().map(|r| r.hash).eq(self.rounds.iter().map(|r| r.hash)) { return; }
        self.rounds = new;
        self.turn += 1;
        for g in self.groups.values_mut() { (g.dots_hand.turn, g.marks_hand.turn) = (self.turn, self.turn); }
    }

    // Far out a line goes straight on through a roundabout (round.rs), and what is on it goes with it: how far, in STEPs, as the
    // line's own points have it. Of two lines there the upper one's.
    pub fn by(&self, x: f64, y: f64) -> [i8; 2] {
        let (p, metre) = (road::place(x, y), road::metre(y));
        let mut best = (f64::MAX, [0.0; 2]);
        for m in self.rounds.iter().filter_map(|r| r.moves(p, ON_LINE[1] * metre)) { if m.0 <= best.0 + 0.3 * metre { best = m; } }
        let share = ((ON_LINE[1] - best.0 / metre) / (ON_LINE[1] - ON_LINE[0])).clamp(0.0, 1.0);
        best.1.map(|v| (v * share).round() as i8)
    }

    fn group(&mut self, group: i32) -> &mut Group { self.groups.entry(group).or_default() }

    fn put(&mut self, p: Put) {
        let now = self.now;
        match p {
            Put::Lines { group, lines, ready, swap, ms } => {
                let (turn, uids) = (&mut self.turn, &mut self.uids);
                let g = self.groups.entry(group).or_default();
                hand_lines(&mut g.lines, &mut g.lines_hand, lines, ready, swap, ms, now, turn, uids);
                self.new_lines = true;
            }
            Put::Dots { group, mut dots, swap, ms } => {
                self.keep_gliding(group, &mut dots, |d| (&mut d.x, &mut d.y));
                let g = self.groups.entry(group).or_default();
                let lasts = seconds(ms);
                g.dots = merge(std::mem::take(&mut g.dots), dots, swap, g.dots_hand.now(now), g.dots_hand.lasts, lasts);
                g.dots_hand.next(now, lasts, &mut self.turn, g.dots.iter().map(|k| &k.fade));
            }
            Put::Marks { group, mut marks, swap, ms } => {
                self.keep_gliding(group, &mut marks, |m| (&mut m.x, &mut m.y));
                let g = self.groups.entry(group).or_default();
                let lasts = seconds(ms);
                // Those that turn over the upright ones, each as listed.
                marks.sort_by_key(|m| m.turns);
                g.marks = merge(std::mem::take(&mut g.marks), marks, swap, g.marks_hand.now(now), g.marks_hand.lasts, lasts);
                g.marks_hand.next(now, lasts, &mut self.turn, g.marks.iter().map(|k| &k.fade));
            }
            Put::Areas { group, areas } => {
                let (turn, uids) = (&mut self.turn, &mut self.uids);
                let g = self.groups.entry(group).or_default();
                let edges = areas.iter().filter_map(Area::edge).collect();
                hand_lines(&mut g.edges, &mut g.edges_hand, edges, None, Swap::Cross, 0.0, now, turn, uids);
                g.areas = areas;
                g.areas_turn = *turn;
            }
            Put::Top { group, ids } => { let ids: Vec<u64> = ids.iter().map(|i| key(i)).collect(); self.group(group).lines.top(&ids); }
            Put::Cut { group, id, from, to, ms } => {
                let (key, to) = (key(&id), [from, to].map(|v| if v.is_finite() { v.clamp(0.0, 1.0) } else { 1.0 }));
                self.cuts.retain(|c| (c.group, c.key) != (group, key));
                let cuts = &mut self.group(group).lines.cuts;
                let was = *cuts.entry(key).or_insert(to);
                let lasts = seconds(ms) as f64;
                if lasts == 0.0 { cuts.insert(key, to); } else { self.cuts.push(Cutting { group, key, was, to, at: now, lasts }); }
            }
            Put::Opacity { group, to, ms } => {
                let g = self.group(group);
                g.opacity = Ease { from: g.opacity.value(now), to: if to.is_finite() { to.clamp(0.0, 1.0) } else { 1.0 }, at: now, lasts: seconds(ms) };
            }
            Put::Size { group, by } => self.group(group).size = if by.is_finite() { by.max(0.0) } else { 1.0 },
            Put::Show { group, on } => self.group(group).shows = on,
            Put::Pulse { group, on } => self.group(group).pulse = on,
            Put::Calm(on) => self.calm = on,
            Put::Image { name, width, height, rgba } => {
                self.images.put(name, width, height, rgba);
                self.replaced();
            }
            Put::DropImage(name) => self.images.drop(&name),
            Put::Glide { group, id, path, ms } => {
                let key = key(&id);
                self.glides.retain(|g| (g.group, g.key) != (group, key));
                let Some((x, y)) = self.where_is(group, key) else { return };
                let (_, from) = path.nearest(road::place(x, y));
                let (px, py) = road::world(path.place(from));
                if !path.points.is_empty() { self.glides.push(Glide { group, key, path, from, off: [x - px, y - py], at: now, lasts: seconds(ms) as f64 }); }
            }
            Put::Turn { group, id, rotation } => {
                let key = key(&id);
                self.turn += 1;
                let turn = self.turn;
                let g = self.group(group);
                for k in g.marks.iter_mut().filter(|k| k.key == key) { k.thing.rotation = rotation; g.marks_hand.turn = turn; }
            }
            Put::Route(r) => { self.route = r; self.route_at = now; }
        }
    }

    fn where_is(&self, group: i32, key: u64) -> Option<(f64, f64)> {
        let g = self.groups.get(&group)?;
        g.marks.iter().find(|k| k.key == key).map(|k| (k.thing.x, k.thing.y)).or_else(|| g.dots.iter().find(|k| k.key == key).map(|k| (k.thing.x, k.thing.y)))
    }

    // One on its way stays where it has got to.
    fn keep_gliding<T: Thing>(&self, group: i32, new: &mut [T], at: fn(&mut T) -> (&mut f64, &mut f64)) {
        let there: HashMap<u64, (f64, f64)> = self.glides.iter().filter(|l| l.group == group).filter_map(|l| Some((l.key, self.where_is(group, l.key)?))).collect();
        if there.is_empty() { return; }
        for t in new { if let Some(&p) = there.get(&t.key()) { let (x, y) = at(t); (*x, *y) = p; } }
    }

    // What moves by itself, to where it is now.
    fn go(&mut self) {
        let now = self.now;
        let share = |at: f64, lasts: f64| if lasts <= 0.0 { 1.0 } else { ((now - at) / lasts).clamp(0.0, 1.0) };
        let places: HashMap<(i32, u64), (f64, f64)> = self.glides.iter().map(|l| {
            let t = share(l.at, l.lasts);
            let (x, y) = road::world(l.path.place(l.from + (l.path.length() as f64 - l.from) * t));
            ((l.group, l.key), (x + l.off[0] * (1.0 - t), y + l.off[1] * (1.0 - t)))
        }).collect();
        if !places.is_empty() {
            self.turn += 1;
            for (&id, g) in self.groups.iter_mut().filter(|(&id, _)| self.glides.iter().any(|l| l.group == id)) {
                for k in &mut g.dots { if let Some(&p) = places.get(&(id, k.key)) { (k.thing.x, k.thing.y) = p; g.dots_hand.turn = self.turn; } }
                for k in &mut g.marks { if let Some(&p) = places.get(&(id, k.key)) { (k.thing.x, k.thing.y) = p; g.marks_hand.turn = self.turn; } }
            }
        }
        // One whose mark was taken away meanwhile has nothing left to move.
        let here: Vec<bool> = self.glides.iter().map(|l| now - l.at < l.lasts && self.where_is(l.group, l.key).is_some()).collect();
        let mut here = here.iter();
        self.glides.retain(|_| here.next() == Some(&true));
        for c in &self.cuts {
            let Some(g) = self.groups.get_mut(&c.group) else { continue };
            let t = share(c.at, c.lasts);
            g.lines.cuts.insert(c.key, [0, 1].map(|i| c.was[i] + (c.to[i] - c.was[i]) * t));
        }
        self.cuts.retain(|c| now - c.at < c.lasts);
        if let Route::Draw { ms } = self.route { if self.route_time(ms) >= 1.0 + STOP_IN.max(MARK_IN) { self.route = Route::Whole; } }
    }

    fn route_time(&self, ms: f32) -> f32 { let lasts = seconds(ms); if lasts == 0.0 { f32::MAX } else { (self.now - self.route_at) as f32 / lasts } }

    // How far a route drawing itself has got: the share of the way, and the share of the line's time. Both go on past 1.
    pub fn drawn(&self) -> (f32, f32) {
        match self.route {
            Route::Hold => (0.0, 0.0),
            Route::Whole => (1e9, 1e9),
            Route::Draw { ms } => { let t = self.route_time(ms); (ease(t.min(1.0)) + (t - 1.0).max(0.0), t) }
        }
    }

    pub fn size(&self, g: &Group) -> f32 { g.size * if g.pulse { breath(self.pulse) } else { 1.0 } }
}

// What isn't a number is over at once, and nothing goes on for longer than a minute: the map has to come to rest.
fn seconds(ms: f32) -> f32 { if ms.is_finite() { ms.clamp(0.0, 60_000.0) / 1000.0 } else { 0.0 } }

#[allow(clippy::too_many_arguments)]
fn hand_lines(l: &mut Lines, hand: &mut Hand, new: Vec<Line>, ready: Option<Piece>, swap: Swap, ms: f32, now: f64, turn: &mut u64, uids: &mut u64) {
    let new = new.into_iter().filter(|x| x.road.points.len() >= 2).collect();
    let lasts = seconds(ms);
    l.kept = merge(std::mem::take(&mut l.kept), new, swap, hand.now(now), hand.lasts, lasts);
    hand.next(now, lasts, turn, l.kept.iter().map(|k| &k.fade));
    l.place(uids, ready);
}

// Android's FastOutSlowIn, a cubic from 0 to 1 pulled to (0.4, 0) and (0.2, 1), and the time at which it gets to a value.
fn curve(a: f32, b: f32, t: f32) -> f32 { let u = 1.0 - t; 3.0 * u * u * t * a + 3.0 * u * t * t * b + t * t * t }
fn solve(a: f32, b: f32, v: f32) -> f32 {
    let (mut lo, mut hi) = (0.0f32, 1.0f32);
    for _ in 0..20 { let m = (lo + hi) / 2.0; if curve(a, b, m) < v { lo = m } else { hi = m } }
    (lo + hi) / 2.0
}
pub fn ease(t: f32) -> f32 { if t <= 0.0 { 0.0 } else if t >= 1.0 { 1.0 } else { curve(0.0, 1.0, solve(0.4, 0.2, t)) } }
pub fn ease_back(v: f32) -> f32 { if v <= 0.0 { 0.0 } else if v >= 1.0 { 1.0 } else { curve(0.4, 0.2, solve(0.0, 1.0, v)) } }

// A halo's size through a breath: 0.85 to 1.35 and back, 1.4 s each way.
fn breath(t: f64) -> f32 { let k = (t / (BREATH / 2.0)) as f32; 0.85 + 0.5 * ease(if k < 1.0 { k } else { 2.0 - k }) }

// How much of a thing shows by its own fade, for taps: what is going isn't there any more.
pub fn there(fade: &Fade, hand: &Hand, now: f64) -> bool { fade.kind == Kind::In && fade.shown(hand.now(now), hand.lasts) >= 0.5 }
