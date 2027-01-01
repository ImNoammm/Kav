// Picture tiles (Esri's satellite photos, GovMap's streets and photos): which ones a view needs, and what each square of it
// shows meanwhile. No GL here (draw/raster.rs), and nothing is fetched: the app is given a list of addresses, soonest first, and
// answers with pixels.
//
// The view is cut into the squares of its right tiles, each drawn once: with its own picture, or its part of the nearest coarser
// one there is. A better picture comes in over the one before in FADE seconds, mixed in the shader, so nothing pops and a square
// that ever had a picture is never bare. Zooming out, the finer squares stay on top until the coarser picture is there whole, and
// then fade away over it.
use crate::camera::Camera;
use crate::geo;
use crate::cover::{cover, ready};
use crate::pmtiles::Archive;
use crate::types::TileId;
use serde_json::Value;
use std::collections::HashMap;
use std::io;

pub const FADE: f64 = 0.2;
// Where a square has no picture at all, one this many levels up is asked for first: it covers the most for the least.
const COARSE: u8 = 3;
// At most so many squares to a view (cover takes coarser ones far away).
const MOST: usize = 60;
// Squares of finer levels kept over a coarser one that isn't there yet.
const LEAVING: usize = 64;

#[derive(Clone, Debug, PartialEq)]
pub struct Source {
    pub url: String,
    pub low: u8, pub high: u8,
    // A tile's side in dp.
    pub size: f64,
    // What it covers, world 0..1: left, top, right, bottom.
    pub bounds: [f64; 4],
}

// The style's picture layers, the lowest first.
pub fn sources(style: &Value) -> Vec<Source> {
    let layers = style["layers"].as_array().map_or(&[][..], |l| l);
    layers.iter().filter(|l| l["type"] == "raster").filter_map(|l| {
        let s = &style["sources"][l["source"].as_str()?];
        let level = |key: &str, none: u64| s[key].as_u64().unwrap_or(none).min(24) as u8;
        let b: Vec<f64> = s["bounds"].as_array().map_or(Vec::new(), |b| b.iter().filter_map(Value::as_f64).collect());
        Some(Source {
            url: s["tiles"][0].as_str()?.to_string(), low: level("minzoom", 0), high: level("maxzoom", 22),
            size: s["tileSize"].as_f64().filter(|s| *s >= 64.0).unwrap_or(512.0),
            bounds: if let [west, south, east, north] = b[..] { [geo::x(west), geo::y(north), geo::x(east), geo::y(south)] } else { [0.0, 0.0, 1.0, 1.0] },
        })
    }).filter(|s| s.low <= s.high).collect()
}

impl Source {
    pub fn address(&self, t: TileId) -> String {
        self.url.replace("{z}", &t.z.to_string()).replace("{x}", &t.x.to_string()).replace("{y}", &t.y.to_string())
    }

    fn squares(&self, cam: &Camera) -> Vec<TileId> { self.of(cam, |c, zooms| cover(c, zooms, MOST)) }

    fn of(&self, cam: &Camera, tiles: impl Fn(&Camera, (u8, u8)) -> Vec<TileId>) -> Vec<TileId> {
        // The nearest level, not the one below, as MapLibre has it for pictures: half a level more than `cover` rounds down to.
        let more = (512.0 / self.size).log2() + 0.5;
        if cam.style_zoom() + more < self.low as f64 { return Vec::new(); }
        let mut all = tiles(&Camera { density: (cam.density as f64 / more.exp2()) as f32, ..*cam }, (self.low, self.high));
        all.retain(|t| {
            let (x, y, side) = t.place();
            x < self.bounds[2] && y < self.bounds[3] && x + side > self.bounds[0] && y + side > self.bounds[1]
        });
        all
    }
}

// The map file of a style that has none.
pub struct NoTiles;
impl Archive for NoTiles {
    fn tile(&self, _: TileId) -> io::Result<Option<Vec<u8>>> { Ok(None) }
    fn zooms(&self) -> (u8, u8) { (0, 0) }
}

// Premultiplied RGBA, 4 bytes a pixel, rows from the top.
#[derive(Clone, Debug, PartialEq)]
pub struct Picture { pub width: u32, pub height: u32, pub rgba: Vec<u8> }

impl Picture {
    fn good(&self) -> bool {
        (1..=512).contains(&self.width) && (1..=512).contains(&self.height) && self.rgba.len() == (self.width * self.height * 4) as usize
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Want { pub number: u64, pub url: String }

// The app's answer to a wanted number; None when there is no such picture.
pub type Answered = Option<Picture>;

// T: a picture on the GPU.
enum State<T> { Asked(u64), Here(Picture), There(T), Nothing }

struct Slot<T> { state: State<T>, used: u64, bytes: usize }

// A part of the view, with the picture it shows (its own or a coarser one's part) coming in over the one before. alpha: under 1
// for a finer one that is going away.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct Square { pub id: TileId, pub low: Option<TileId>, pub top: Option<TileId>, pub shows: f32, pub alpha: f32 }

pub struct Pyramid<T> {
    pub source: Source,
    slots: HashMap<TileId, Slot<T>>, squares: Vec<Square>, leaving: Vec<Square>,
    frame: u64, pub bytes: usize,
    // What it needs and hasn't got, soonest first: the number to answer with, and the tile.
    pub wanted: Vec<(u64, TileId)>,
}

impl<T> Pyramid<T> {
    pub fn new(source: Source) -> Pyramid<T> {
        Pyramid { source, slots: HashMap::new(), squares: Vec::new(), leaving: Vec::new(), frame: 0, bytes: 0, wanted: Vec::new() }
    }

    // One step of dt seconds. going: where a flight ends. number: the last number given to a wanted picture, by all sources.
    // True while something comes in.
    pub fn step(&mut self, cam: &Camera, going: Option<&Camera>, dt: f64, number: &mut u64) -> bool {
        self.frame += 1;
        let right = self.source.squares(cam);
        self.settle(&right);
        for s in &mut self.squares {
            let best = best(&self.slots, s.id);
            if s.top.is_none() || s.shows >= 1.0 {
                s.low = None;
                if best.map(|t| t.z) > s.top.map(|t| t.z) { (s.low, s.top, s.shows) = (s.top, best, 0.0); }
            }
            if s.top.is_some() { s.shows = (s.shows + (dt / FADE) as f32).min(1.0); }
        }
        // A finer square goes once the one it lies in shows its own picture whole.
        for l in &mut self.leaving {
            let Some(s) = self.squares.iter().find(|s| s.id.contains(&l.id)) else { l.alpha = 0.0; continue };
            if s.top == Some(s.id) && s.shows >= 1.0 { l.alpha -= (dt / FADE) as f32; }
        }
        self.leaving.retain(|l| l.alpha > 0.0);
        for t in self.squares.iter().chain(&self.leaving).flat_map(|s| [s.low, s.top]).flatten() {
            if let Some(slot) = self.slots.get_mut(&t) { slot.used = self.frame; }
        }
        self.ask(cam, &right, going, number);
        self.squares.iter().any(|s| s.top.is_some() && s.shows < 1.0) || self.leaving.iter().any(|l| l.alpha < 1.0)
    }

    // The view's squares, each going on with what its place showed until now.
    fn settle(&mut self, right: &[TileId]) {
        if right.len() == self.squares.len() && right.iter().zip(&self.squares).all(|(t, s)| *t == s.id) { return; }
        let old: Vec<Square> = self.squares.drain(..).chain(self.leaving.drain(..)).collect();
        for t in right {
            let was = old.iter().find(|s| s.id == *t).or_else(|| old.iter().filter(|s| s.id.contains(t)).max_by_key(|s| s.id.z));
            self.squares.push(match was {
                // One that was fading away comes back from there.
                Some(s) if s.alpha < 1.0 => {
                    let under = old.iter().find(|o| o.id != s.id && o.id.contains(&s.id)).and_then(|o| o.top);
                    Square { id: *t, low: under, top: s.top, shows: s.alpha, alpha: 1.0 }
                }
                Some(s) => Square { id: *t, ..*s },
                // New on the screen: what is here already is there at once.
                None => {
                    let top = best(&self.slots, *t);
                    Square { id: *t, low: None, top, shows: if top.is_some() { 1.0 } else { 0.0 }, alpha: 1.0 }
                }
            });
        }
        self.leaving = old.into_iter().filter(|s| s.top.is_some() && right.iter().any(|t| *t != s.id && t.contains(&s.id))).collect();
        self.leaving.sort_by_key(|s| s.id.z);
        self.leaving.truncate(LEAVING);
    }

    fn ask(&mut self, cam: &Camera, right: &[TileId], going: Option<&Camera>, number: &mut u64) {
        let mut order: Vec<TileId> = Vec::new();
        // On its way somewhere: what's passed on the way would come too late, and only costs the rider's data.
        if let Some(to) = going { order.extend(self.source.squares(to)); }
        for s in &self.squares {
            if s.top.is_none() && self.leaving.iter().all(|l| !s.id.contains(&l.id)) { order.push(s.id.up(COARSE).filter(|t| t.z >= self.source.low).unwrap_or(s.id)); }
        }
        if going.is_none() { order.extend(right); }
        // For wherever it goes next.
        order.extend(self.source.of(cam, ready));
        self.wanted.clear();
        for t in order {
            let slot = self.slots.entry(t).or_insert_with(|| { *number += 1; Slot { state: State::Asked(*number), used: 0, bytes: 0 } });
            if slot.used == self.frame { continue; }
            if let State::Asked(n) = slot.state { self.wanted.push((n, t)); }
            slot.used = self.frame;
        }
        // No longer needed and not here yet: the app stops fetching it.
        let frame = self.frame;
        self.slots.retain(|_, s| s.used == frame || !matches!(s.state, State::Asked(_)));
    }

    // False, and the picture left where it is, when it wasn't this source that asked.
    pub fn answer(&mut self, number: u64, picture: &mut Answered) -> bool {
        let Some(slot) = self.slots.values_mut().find(|s| matches!(s.state, State::Asked(n) if n == number)) else { return false };
        slot.state = match picture.take() { Some(p) if p.good() => State::Here(p), _ => State::Nothing };
        true
    }

    // Puts what has come on the GPU, as much as `left` bytes allow (what is on the screen first). True when some is left for the next frame.
    pub fn upload(&mut self, left: &mut usize, mut put: impl FnMut(&Picture) -> Option<T>) -> bool {
        let mut here: Vec<(bool, TileId)> = self.slots.iter().filter(|(_, s)| matches!(s.state, State::Here(_)))
            .map(|(id, _)| (!self.squares.iter().any(|s| id.contains(&s.id)), *id)).collect();
        here.sort();
        for (_, id) in here {
            let Some(slot) = self.slots.get_mut(&id) else { continue };
            let State::Here(p) = &slot.state else { continue };
            if p.rgba.len() > *left { return true; }
            *left -= p.rgba.len();
            slot.bytes = p.rgba.len();
            slot.state = match put(p) { Some(t) => State::There(t), None => State::Nothing };
            self.bytes += slot.bytes;
        }
        false
    }

    // Lets go of the pictures not used the longest until there are at most `budget` bytes; never of one on the screen.
    pub fn evict(&mut self, budget: usize, mut drop: impl FnMut(T)) {
        if self.bytes <= budget && self.slots.len() < 2000 { return; }
        let mut old: Vec<(u64, TileId)> = self.slots.iter().filter(|(_, s)| s.used < self.frame).map(|(id, s)| (s.used, *id)).collect();
        old.sort();
        for (_, id) in old {
            if self.bytes <= budget && self.slots.len() < 1500 { break; }
            if let Some(s) = self.slots.remove(&id) {
                self.bytes -= s.bytes;
                if let State::There(t) = s.state { drop(t); }
            }
        }
    }

    // All pictures of this source, on the GPU or not, forgotten.
    pub fn clear(&mut self, mut drop: impl FnMut(T)) {
        for (_, s) in self.slots.drain() { if let State::There(t) = s.state { drop(t); } }
        self.squares.clear();
        self.leaving.clear();
        self.wanted.clear();
        self.bytes = 0;
    }

    pub fn picture(&self, id: TileId) -> Option<&T> {
        match self.slots.get(&id) { Some(Slot { state: State::There(t), .. }) => Some(t), _ => None }
    }

    // Every square shows its own picture, or there is none to be had for it.
    pub fn whole(&self) -> bool {
        self.squares.iter().all(|s| s.top == Some(s.id) && s.shows >= 1.0 || matches!(self.slots.get(&s.id), Some(Slot { state: State::Nothing, .. })))
    }

    // What to draw, the lowest first: coarse squares before fine ones, which take the edge between them.
    pub fn draws(&self, out: &mut Vec<Square>) {
        out.clear();
        out.extend(self.squares.iter().filter(|s| s.top.is_some()));
        out.sort_by_key(|s| s.id.z);
        out.extend(&self.leaving);
    }
}

// The nearest picture there is for a tile: its own, or a coarser one's.
fn best<T>(slots: &HashMap<TileId, Slot<T>>, t: TileId) -> Option<TileId> {
    std::iter::once(t).chain(t.ancestors()).find(|t| matches!(slots.get(t), Some(Slot { state: State::There(_), .. })))
}

// Where a tile lies in the picture of one it's in: left, top and side, 0..1.
pub fn part(id: TileId, of: TileId) -> [f32; 3] {
    let levels = id.z.saturating_sub(of.z);
    let n = (levels as f64).exp2();
    let at = |v: u32, o: u32| ((v as f64 - o as f64 * n) / n) as f32;
    [at(id.x, of.x), at(id.y, of.y), (1.0 / n) as f32]
}
