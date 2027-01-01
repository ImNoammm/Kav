// Which names show, and where: the ones that fit, in the style's order (its last layer first), and one that is there already a little
// before one that isn't, so a moving map keeps its names. Runs on a thread of its own (mod.rs); what it says is then followed on
// every frame (draw.rs).
use super::assets::Assets;
use super::collect::{Label, Spot, TileText};
use super::glyphs::EM;
use super::look::{Look, Rules};
use super::view::{lying, upright, View};
use crate::types::TileId;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

// A name on the map. id stays the same for as long as it's the same name at the same place, whichever tile it came from.
#[derive(Clone)]
pub struct Placed {
    pub id: u64, pub label: Arc<Label>,
    // Along its road; 0 for a name at a point.
    pub at: f64,
    // Which of the label's sides it stands on.
    pub side: usize,
}

// The same name this near (dp) is the same place, in the tile of another zoom.
const SAME: f32 = 20.0;
// How far outside the screen names are kept ready (dp).
const MARGIN: f32 = 60.0;
// On a moving map a new name needs this much more room (dp) than one that's there, so neither flickers as they come near each other.
const NEW_ROOM: f32 = 3.0;

// How the map moves: in a flight what's there stays or goes, and nothing new comes.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum Pace { Rest, Moves, Flies }

// A box on the screen: left, top, right, bottom.
type Rect = [f32; 4];

#[derive(Default)]
pub struct Placer { shown: Vec<Placed>, next: u64, grid: Grid }

// round: 0 for the first name of a road, 1 for its name again further on, which waits until every road has had its turn.
struct Try<'a> { label: &'a Arc<Label>, kept: Option<usize>, round: u8 }

// The look of each set of rules at this zoom, worked out once.
struct Looks(HashMap<*const Rules, Look>, f32);

impl Looks { fn of(&mut self, l: &Label) -> Look { let zoom = self.1; *self.0.entry(Arc::as_ptr(&l.rules)).or_insert_with(|| l.rules.at(zoom)) } }

impl Placer {
    pub fn place(&mut self, view: &View, assets: &Assets, tiles: &[Arc<TileText>], pace: Pace) -> Vec<Placed> {
        let more = if pace == Pace::Rest { 0.0 } else { NEW_ROOM * view.density };
        let [w, h] = view.size;
        let margin = MARGIN * view.density;
        self.grid.start(w, h, margin);
        let mut looks = Looks(HashMap::new(), view.zoom);
        let mut last = std::mem::take(&mut self.shown);
        renew(&mut last, tiles, view);
        let mut firsts = HashSet::new();
        let mut all: Vec<Try> = last.iter().enumerate().map(|(i, p)| Try { label: &p.label, kept: Some(i), round: !firsts.insert(p.label.key) as u8 }).collect();
        if pace != Pace::Flies {
            for label in tiles.iter().flat_map(|t| &t.labels) {
                all.push(Try { label, kept: None, round: 0 });
                if matches!(label.spot, Spot::Road(_)) { all.push(Try { label, kept: None, round: 1 }); }
            }
        }
        all.retain(|t| t.label.shows_at(view.zoom) && looks.seen(t.label));
        all.sort_by(|a, b| {
            let (s, t) = (a.label.sort, b.label.sort);
            b.label.layer.cmp(&a.label.layer).then(a.round.cmp(&b.round)).then(s.0.total_cmp(&t.0)).then(s.1.total_cmp(&t.1)).then(s.2.cmp(&t.2)).then(a.kept.is_none().cmp(&b.kept.is_none()))
        });
        // Where each name is already and hasn't had its turn yet: a new one keeps away from it.
        let mut near: HashMap<u64, Vec<[f32; 2]>> = HashMap::new();
        for p in all.iter().filter_map(|t| last.get(t.kept?)) { if let Some((c, _)) = view.screen(p.label.place(p.at)) { near.entry(p.label.key).or_default().push(c); } }
        let mut taken: HashMap<u64, Vec<[f32; 2]>> = HashMap::new();
        let mut room = Room { view, assets, boxes: Vec::new() };
        for t in all {
            // Its road has one already, there or in another of its tiles.
            if t.kept.is_none() && t.round == 0 && t.label.flat && t.label.text.is_some() && taken.contains_key(&t.label.key) { continue; }
            let look = looks.of(t.label);
            let road = matches!(t.label.spot, Spot::Road(_));
            let apart = view.density * if road { t.label.apart } else { SAME * 0.6 };
            if let Some(i) = t.kept {
                let p = &last[i];
                let Some((c, _)) = view.screen(p.label.place(p.at)) else { continue };
                if let Some(all) = near.get_mut(&p.label.key) { all.retain(|n| *n != c); }
                if road && within(taken.get(&p.label.key), c, apart * 0.6) { continue; }
                // On the side it is on, or else on the first that is free.
                let Some(side) = std::iter::once(p.side).chain((0..p.label.sides.len()).filter(|s| *s != p.side))
                    .find(|s| room.of(&p.label, &look, p.at, *s, 0.0, true) && room.shows(margin) && !self.grid.hits(&room.boxes)) else { continue };
                self.grid.add(&room.boxes);
                taken.entry(p.label.key).or_default().push(c);
                // Moved to another side it is a new name there, and the old one fades out where it was.
                let id = if side == p.side { p.id } else { self.next += 1; self.next };
                self.shown.push(Placed { id, side, ..p.clone() });
                continue;
            }
            let spots = match &t.label.spot {
                Spot::Point(_) => vec![0.0],
                Spot::Road(r) if t.label.flat && r.len() * view.scale < t.label.text.as_ref().map_or(0.0, |x| (x.bounds[2] - x.bounds[0]) * look.size / EM * view.density * 0.5) as f64 => continue,
                Spot::Road(r) => spots(r.len(), view.scale / apart as f64),
            };
            for at in spots {
                let Some((c, _)) = view.screen(t.label.place(at)) else { continue };
                if !on_screen(c, w, h, w.max(h) * 0.5) || within(near.get(&t.label.key), c, apart) || within(taken.get(&t.label.key), c, apart) { continue; }
                let Some(side) = (0..t.label.sides.len()).find(|s| room.of(t.label, &look, at, *s, more, false) && room.shows(0.0) && !self.grid.hits(&room.boxes)) else { continue };
                // The more room was to come in, not to keep.
                room.of(t.label, &look, at, side, 0.0, true);
                self.grid.add(&room.boxes);
                taken.entry(t.label.key).or_default().push(c);
                self.next += 1;
                self.shown.push(Placed { id: self.next, label: t.label.clone(), at, side });
                if t.round == 0 && road { break; }
            }
        }
        self.shown.clone()
    }
}

impl Looks {
    // Not while its opacity is nothing: it would keep the room of a name that shows.
    fn seen(&mut self, l: &Label) -> bool {
        let k = self.of(l);
        (l.text.is_some() && k.opacity > 0.01) || (l.icon.is_some() && k.icon_opacity > 0.01)
    }
}

// A name shown from a tile that has gone goes on with the same name of the tile that took its place, whose road is the one drawn
// now. One that has no such name there any more is dropped.
fn renew(last: &mut Vec<Placed>, tiles: &[Arc<TileText>], view: &View) {
    let mut by: HashMap<u64, Vec<&Arc<Label>>> = HashMap::new();
    for l in tiles.iter().flat_map(|t| &t.labels) { by.entry(l.key).or_default().push(l); }
    let ids: Vec<TileId> = tiles.iter().filter_map(|t| t.id).collect();
    let reach = (SAME * view.density) as f64 / view.scale;
    last.retain_mut(|p| {
        let same = by.get(&p.label.key).map_or(&[][..], |v| v);
        if same.iter().any(|l| Arc::ptr_eq(l, &p.label)) { return true; }
        let here = p.label.place(p.at);
        let mut best = reach;
        let mut found = false;
        let side = p.side;
        for l in same {
            let (at, off) = match &l.spot { Spot::Point(q) => (0.0, (q[0] - here[0]).hypot(q[1] - here[1])), Spot::Road(r) => r.nearest(here) };
            if off < best {
                (best, found) = (off, true);
                *p = Placed { id: p.id, label: (*l).clone(), at, side: side.min(l.sides.len().max(1) - 1) };
            }
        }
        found || !ids.iter().any(|t| { let (x, y, s) = t.place(); here[0] >= x && here[1] >= y && here[0] < x + s && here[1] < y + s })
    });
}

// Where along its road a name may stand: the middle, the quarters, the eighths, then finer ones as long as they are `per` world
// lengths or more apart. Halving keeps the ones of one zoom among those of the next. Names of one road too near each other are
// left out where they are placed, so the first few are only other places to try.
fn spots(long: f64, per: f64) -> Vec<f64> {
    let mut out = vec![long * 0.5];
    let mut parts = 4u32;
    while parts <= 16 || (parts <= 256 && long / parts as f64 * per >= 0.7) {
        out.extend((1..parts).step_by(2).map(|k| long * k as f64 / parts as f64));
        parts *= 2;
    }
    out
}

fn within(all: Option<&Vec<[f32; 2]>>, c: [f32; 2], far: f32) -> bool { all.is_some_and(|v| v.iter().any(|k| (k[0] - c[0]).hypot(k[1] - c[1]) < far)) }

fn on_screen(c: [f32; 2], w: f32, h: f32, margin: f32) -> bool { c[0] >= -margin && c[1] >= -margin && c[0] <= w + margin && c[1] <= h + margin }

struct Room<'a> { view: &'a View, assets: &'a Assets, boxes: Vec<Rect> }

impl Room<'_> {
    // Whether any of it is on the screen, or this near it.
    fn shows(&self, margin: f32) -> bool {
        let [w, h] = self.view.size;
        self.boxes.iter().any(|b| b[2] > -margin && b[3] > -margin && b[0] < w + margin && b[1] < h + margin)
    }

    // The boxes a name takes there; false where it doesn't go: off its road's end, round a corner, behind the eye. there: it shows
    // already, and may hang a little over its road's end as the map moves.
    fn of(&mut self, label: &Label, look: &Look, at: f64, side: usize, more: f32, there: bool) -> bool {
        self.boxes.clear();
        let view = self.view;
        let Some((c, near)) = view.screen(label.place(at)) else { return false };
        let k = look.size * view.density / EM;
        if let Some(name) = &label.icon {
            // Without its picture it waits: a sign's number alone says nothing.
            let Some(p) = self.assets.picture(&name.name) else { return false };
            let half = look.icon_size * view.density * upright(near) / 2.0 / p.density;
            let (w, h, pad) = (p.w as f32 * half, p.h as f32 * half, look.icon_pad * view.density + more);
            self.boxes.push([c[0] - w - pad, c[1] - h - pad, c[0] + w + pad, c[1] + h + pad]);
        }
        let Some(text) = &label.text else { return !self.boxes.is_empty() };
        let pad = look.pad * view.density + more;
        match &label.spot {
            // Written on the road: a box every letter and a half along it.
            Spot::Road(road) if label.flat => {
                let g = k as f64 * lying(near) / view.scale;
                let half = (text.bounds[2] - text.bounds[0]) as f64 / 2.0 * g;
                let (slack, bend) = if there { (half * 0.25, 1.3) } else { (0.0, 1.0) };
                if at - half < -slack || at + half > road.len() + slack || !road.is_smooth(at - half, at + half, EM as f64 * 0.6 * g, label.bend * bend) { return false; }
                let r = k * EM * 0.5 * upright(near);
                let step = (r as f64 * 1.5 / view.scale).max(half / 32.0);
                if !(step > 0.0) { return false; }
                let mut s = at - half;
                loop {
                    let Some((p, _)) = view.screen(road.at(s.min(at + half)).0) else { return false };
                    self.boxes.push([p[0] - r - pad, p[1] - r - pad, p[0] + r + pad, p[1] + r + pad]);
                    if s >= at + half { break; }
                    s += step;
                }
            }
            _ => {
                let (k, b) = (k * upright(near), text.bounds);
                let s = label.sides.get(side).copied().unwrap_or_default().off(k, look.pad * view.density);
                self.boxes.push([c[0] + b[0] * k + s[0] - pad, c[1] + b[1] * k + s[1] - pad, c[0] + b[2] * k + s[0] + pad, c[1] + b[3] * k + s[1] + pad]);
            }
        }
        true
    }
}

// The boxes of the names placed so far, in squares of the screen.
#[derive(Default)]
struct Grid { cells: Vec<Vec<Rect>>, across: usize, down: usize, edge: f32 }

const CELL: f32 = 96.0;

impl Grid {
    fn start(&mut self, w: f32, h: f32, edge: f32) {
        self.edge = edge;
        self.across = ((w + 2.0 * edge) / CELL).ceil().clamp(1.0, 200.0) as usize;
        self.down = ((h + 2.0 * edge) / CELL).ceil().clamp(1.0, 200.0) as usize;
        self.cells.iter_mut().for_each(Vec::clear);
        self.cells.resize_with(self.across * self.down, Vec::new);
    }

    fn cells(&self, r: &Rect) -> impl Iterator<Item = usize> + use<> {
        let cell = |v: f32, most: usize| (((v + self.edge) / CELL).max(0.0) as usize).min(most - 1);
        let (x0, x1, y0, y1) = (cell(r[0], self.across), cell(r[2], self.across), cell(r[1], self.down), cell(r[3], self.down));
        let across = self.across;
        (y0..=y1).flat_map(move |y| (x0..=x1).map(move |x| y * across + x))
    }

    fn hits(&self, boxes: &[Rect]) -> bool {
        boxes.iter().any(|a| self.cells(a).any(|c| self.cells[c].iter().any(|b| a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3])))
    }

    fn add(&mut self, boxes: &[Rect]) { for r in boxes { for c in self.cells(r) { self.cells[c].push(*r); } } }
}
