// The camera's way from one place to another by itself, one movement from its start to its end.
//
// The way is van Wijk's ("Smooth and efficient zooming and panning", 2003): of all the ways to pan and zoom from one view to
// another, the one on which the least passes by the eye. It goes out only when the two places don't fit one view, and then no
// further than to where they do. Turn, tilt and the anchor go along with it.
//
// A new goal on the way begins a new way from where the camera is, and what speed and acceleration the camera had beyond the new
// way's own fade out over it (Carry). So neither ever jumps, whatever the new goal: a swipe back slows down, turns and goes.
//
// Everything is worked out from the time alone, so it is the same at 60 and at 120 frames a second, and any moment of it can be
// asked for ahead (needs).
use crate::camera::Camera;
use crate::cover::cover;
use crate::types::TileId;

// van Wijk's weight of zooming against panning at its best by his readers' own judgment, the square of it.
const RHO2: f64 = 2.0;
// Views that hold both places have them this much apart at most, as a part of the view.
const BOTH: f64 = 0.87;
// How long a way takes, in seconds: LEAST and then PER for each of its lengths (about a view's width panned, or half a zoom level), up to MOST.
const LEAST: f64 = 0.36;
const PER: f64 = 0.08;
const MOST: f64 = 1.3;
// How hard it starts from rest (in ways per its time, twice): from the first frame on, but no harder than it slows down.
const START: f64 = 6.0;
// How long a speed carried over takes to fade out: where it goes against the new way, and where it goes along with it.
const AGAINST: f64 = 0.24;
const ALONG: f64 = 0.42;
// A frame that comes later than this after the last one doesn't take the camera further than this would have.
const LATE: f64 = 0.04;
// How soon a goal changed by next to nothing is reached.
const SLIGHT: f64 = 0.2;
// needs: how many moments of the way it looks at, and how long a tile has to be on the screen to be worth its making.
const LOOKS: usize = 24;
const GLIMPSE: f64 = 0.08;

// The part of the screen that shows the map, between the cards: its middle and its size, in pixels. The way is laid through it.
#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Room { pub x: f32, pub y: f32, pub w: f32, pub h: f32 }

impl Room {
    pub fn whole(c: &Camera) -> Room { Room { x: c.w / 2.0, y: c.h / 2.0, w: c.w, h: c.h } }
}

// Where to go. lasts: seconds, 0 for as long as the way asks for. pace: the phone's own animation speed setting, 1 as it comes, 2 half as
// fast, and 0 for a rider who wants none: then the camera is there at once.
#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Goal { pub to: Camera, pub lasts: f64, pub room: Room, pub pace: f64 }

// A tile a flight will show, from and until when, in seconds from now; those of its end have no until.
#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Need { pub tile: TileId, pub from: f64, pub until: f64 }

// A camera by what the way moves: the place in the middle of the room (0, 1), zoom, bearing, tilt, anchor (5, 6).
type Pose = [f64; 7];

fn pose(c: &Camera, room: &Room) -> Pose {
    let (x, y) = c.to_world(room.x, room.y).unwrap_or((c.x, c.y));
    [x, y, c.zoom, c.bearing, c.tilt, c.ax as f64, c.ay as f64]
}

fn scale(zoom: f64) -> f64 { 256.0 * zoom.exp2() }

// A camera on the screen as another one has it.
fn on(c: &Camera, screen: &Camera) -> Camera { Camera { w: screen.w, h: screen.h, density: screen.density, ..*c } }

// What lies between two poses: the places in pixels, as they are at the second one.
fn beyond(was: &Pose, now: &Pose) -> Pose {
    let k = scale(now[2]);
    std::array::from_fn(|i| if i < 2 { (was[i] - now[i]) * k } else if i == 3 { turn(now[i], was[i]) } else { was[i] - now[i] })
}

fn turn(from: f64, to: f64) -> f64 { (to - from + 540.0).rem_euclid(360.0) - 180.0 }

// What is left of the speed and acceleration taken over from what the camera did before, in pixels, levels and degrees: v and a at
// its start, all gone (and with no speed or acceleration of its own) after `lasts`.
#[derive(Copy, Clone, Default)]
struct Carry { v: Pose, a: Pose, lasts: f64 }

impl Carry {
    fn at(&self, t: f64) -> Pose {
        if t >= self.lasts || t <= 0.0 { return [0.0; 7]; }
        let f = t / self.lasts;
        let left = (1.0 - f).powi(3);
        let (v, a) = (f * left * (1.0 + 3.0 * f) * self.lasts, f * f * left / 2.0 * self.lasts * self.lasts);
        std::array::from_fn(|i| self.v[i] * v + self.a[i] * a)
    }
}

// van Wijk's way between two views w0 and w1 wide whose middles are u1 apart, all in one measure.
#[derive(Copy, Clone)]
struct Way { u1: f64, w0: f64, rho: f64, r0: f64, length: f64 }

impl Way {
    fn with(u1: f64, w0: f64, w1: f64, rho2: f64) -> Way {
        let rho = rho2.sqrt();
        // Two places as good as one: only the zoom.
        if u1 < 1e-9 * w0 { return Way { u1: 0.0, w0, rho, r0: 0.0, length: (w1 / w0).ln() / rho }; }
        let b = |w: f64, sign: f64| (w1 * w1 - w0 * w0 + sign * rho2 * rho2 * u1 * u1) / (2.0 * w * rho2 * u1);
        let (r0, r1) = (-b(w0, 1.0).asinh(), -b(w1, -1.0).asinh());
        Way { u1, w0, rho, r0, length: (r1 - r0) / rho }
    }

    // The widest view on it.
    fn widest(&self, w1: f64) -> f64 {
        let peak = -self.r0 / self.rho;
        if self.u1 > 0.0 && peak > 0.0 && peak < self.length { self.w0 * self.r0.cosh() } else { self.w0.max(w1) }
    }

    // As wide as it likes, but never wider than what holds both places: then zooming weighs more against panning, just enough.
    fn new(u1: f64, w0: f64, w1: f64) -> Way {
        let free = Way::with(u1, w0, w1, RHO2);
        let limit = w0.max(w1).max(u1 / BOTH) * 1.01;
        if free.widest(w1) <= limit { return free; }
        let (mut low, mut high) = (1e-3, RHO2);
        for _ in 0..40 {
            let mid = (low + high) / 2.0;
            if Way::with(u1, w0, w1, mid).widest(w1) > limit { high = mid; } else { low = mid; }
        }
        Way::with(u1, w0, w1, low)
    }

    // At a part of its length: how much of the way between the places is done, and how wide the view is.
    fn at(&self, f: f64) -> (f64, f64) {
        let s = f * self.length * self.rho;
        if self.u1 == 0.0 { return (f, self.w0 * s.exp()); }
        let w = self.w0 * self.r0.cosh() / (s + self.r0).cosh();
        (self.w0 / (self.rho * self.rho) * s.sinh() / (s + self.r0).cosh() / self.u1, w)
    }
}

// How far along a way from rest to rest is after a part of its time: the smoothest there is (the least jerk), begun a little harder.
fn eased(f: f64) -> f64 {
    let f = f.clamp(0.0, 1.0);
    f * f * f * (10.0 - 15.0 * f + 6.0 * f * f) + START / 2.0 * f * f * (1.0 - f).powi(3)
}

#[derive(Copy, Clone)]
pub struct Flight { from: Pose, to: Camera, end: Pose, room: Room, way: Way, carry: Carry, began: f64, lasts: f64, last: f64 }

impl Flight {
    // From a camera at rest, now (seconds). For a zoom about a place on the screen, the room's middle is that place: it stays where it is.
    pub fn start(from: Camera, goal: Goal, now: f64) -> Flight {
        let Goal { to, lasts, room, pace } = goal;
        // The screen is as it is now, whatever it was when the camera last moved.
        let (a, mut b) = (pose(&on(&from, &to), &room), pose(&to, &room));
        b[3] = a[3] + turn(a[3], b[3]);
        let k = scale(a[2]);
        let (dx, dy) = ((b[0] - a[0]) * k, (b[1] - a[1]) * k);
        let u1 = dx.hypot(dy);
        // The room's size the way it goes: more fits along its longer side.
        let size = if u1 > 1e-6 { (room.w as f64 / (dx / u1).abs()).min(room.h as f64 / (dy / u1).abs()) } else { room.w as f64 }.max(1.0);
        let w1 = size * (a[2] - b[2]).exp2();
        let long = Way::with(u1, size, w1, RHO2).length.abs();
        let turns = (b[3] - a[3]).abs().max((b[4] - a[4]).abs()) / 45.0;
        let lasts = if lasts > 0.0 { lasts } else { (LEAST + PER * long.max(turns)).min(MOST) } * pace;
        // Something that isn't a number among it all: there at once, never a camera of nothing.
        let lasts = if lasts.is_finite() && a.iter().all(|v| v.is_finite()) { lasts } else { 0.0 };
        Flight { from: a, to, end: b, room, way: Way::new(u1, size, w1), carry: Carry::default(), began: now, lasts, last: now }
    }

    // From a camera that something else was moving (a fling, the rider followed) and that was at `before` dt seconds ago: on at its speed.
    pub fn moving(mut self, before: Camera, dt: f64) -> Flight {
        let e = beyond(&pose(&on(&before, &self.to), &self.room), &self.from);
        // Put somewhere else at once is not a speed.
        if e[0].hypot(e[1]) > self.room.w as f64 / 2.0 || e[2].abs() > 0.5 { return self; }
        if dt > 0.0 && e.iter().all(|v| v.is_finite()) { self.carry = Carry { v: e.map(|e| -e / dt), a: [0.0; 7], lasts: self.lasts.min(self.fade(&e.map(|e| -e))) }; }
        self
    }

    // How long a speed in a direction may last: the more of it goes this way anyway, the longer.
    fn fade(&self, v: &Pose) -> f64 {
        let way = beyond(&self.pose_at(self.lasts * 0.1), &self.from);
        // A level of zoom moves the room's edge this much.
        let level = self.room.w as f64 * 0.35;
        let dot = |a: &Pose, b: &Pose| a[0] * b[0] + a[1] * b[1] + a[2] * b[2] * level * level;
        let cos = dot(v, &way) / (dot(v, v) * dot(&way, &way)).sqrt();
        AGAINST + (ALONG - AGAINST) * if cos.is_finite() { (1.0 + cos) / 2.0 } else { 0.0 }
    }

    // A new goal on the way, taken up at the speed the camera has.
    pub fn turn_to(&mut self, goal: Goal, now: f64) {
        const H: f64 = 1e-3;
        let old = *self;
        let mut new = Flight::start(old.at(now).0, goal, now);
        // Hardly another goal: there when the old one would have been, or as soon as so small a change takes.
        if goal.lasts <= 0.0 {
            let shift = SLIGHT + Flight::start(old.to, goal, now).way.length.abs() / 2.0;
            new.lasts = new.lasts.min((shift * goal.pace).max(old.began + old.lasts - now));
        }
        // The speed and acceleration of the old way here, beyond those of the new one.
        let e = |t: f64| beyond(&pose(&on(&old.at(now + t).0, &goal.to), &goal.room), &new.pose_at(t));
        let (e1, e2) = (e(H), e(2.0 * H));
        let v = std::array::from_fn(|i| (4.0 * e1[i] - e2[i]) / (2.0 * H));
        new.carry = Carry { v, a: std::array::from_fn(|i| (e2[i] - 2.0 * e1[i]) / (H * H)), lasts: new.lasts.min(new.fade(&v)) };
        if new.carry.v.iter().chain(&new.carry.a).any(|v| !v.is_finite()) { new.carry = Carry::default(); }
        *self = new;
    }

    // The way's own pose at a time since it began.
    fn pose_at(&self, t: f64) -> Pose {
        let (a, b) = (&self.from, &self.end);
        if t >= self.lasts { return *b; }
        let f = eased(t / self.lasts);
        let (u, w) = self.way.at(f);
        let mut p: Pose = std::array::from_fn(|i| a[i] + (b[i] - a[i]) * if i < 2 { u } else { f });
        p[2] = a[2] - (w / self.way.w0).log2();
        p
    }

    pub fn lasts(&self) -> f64 { self.lasts }

    // Where the camera is, and whether it is still going.
    pub fn at(&self, now: f64) -> (Camera, bool) {
        let t = now - self.began;
        if t >= self.lasts { return (self.to, false); }
        let (mut p, c) = (self.pose_at(t), self.carry.at(t));
        let k = scale(p[2]);
        for i in 0..7 { p[i] += if i < 2 { c[i] / k } else { c[i] }; }
        // The camera that has this place in the middle of the room.
        let cam = Camera { x: 0.0, y: 0.0, zoom: p[2], bearing: p[3].rem_euclid(360.0), tilt: p[4].clamp(0.0, 60.0), ax: p[5] as f32, ay: p[6] as f32, ..self.to };
        let off = cam.to_world(self.room.x, self.room.y).unwrap_or((0.0, 0.0));
        (Camera { x: p[0] - off.0, y: p[1] - off.1, ..cam }, true)
    }

    // As at, for the frame being drawn: after a frame that came late the flight goes on from where it was instead of jumping ahead.
    pub fn step(&mut self, now: f64) -> (Camera, bool) {
        self.began += (now - self.last - LATE).max(0.0);
        self.last = now;
        self.at(now)
    }

    // The tiles it will show from now on: those of its end first, the map stays there; then those of the way, the soonest first. The way's
    // are two levels coarser than a camera at rest would have: they stand in for the right ones, last longer on the screen and are a
    // sixteenth as many. What is only passed in a moment is left out.
    pub fn needs(&self, now: f64, zooms: (u8, u8), most: usize) -> Vec<Need> {
        let left = (self.began + self.lasts - now).max(0.0);
        let mut all: Vec<Need> = cover(&self.to, zooms, most).into_iter().map(|tile| Need { tile, from: left, until: f64::INFINITY }).collect();
        let (end, step) = (all.len(), left / LOOKS as f64);
        for i in 1..LOOKS {
            let t = step * i as f64;
            let c = self.at(now + t).0;
            for tile in cover(&Camera { zoom: c.zoom - 2.0, ..c }, zooms, most) {
                match all.iter_mut().find(|n| n.tile == tile) {
                    Some(n) => { n.from = n.from.min(t); n.until = n.until.max(t + step); }
                    None => all.push(Need { tile, from: t, until: t + step }),
                }
            }
        }
        let mut way = all.split_off(end);
        way.retain(|n| n.until - n.from >= GLIMPSE);
        way.sort_by(|a, b| a.from.total_cmp(&b.from));
        all.extend(way);
        all
    }
}
