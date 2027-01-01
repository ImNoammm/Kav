// Which tiles the camera needs, made on worker threads and kept on the GPU, and what is drawn where the right one isn't there yet.
use crate::buildings;
use crate::camera::Camera;
use crate::cover::{cover, ready, READY};
use crate::flight::Need;
use crate::draw::base::{Base, GpuMesh, Shown};
use crate::draw::buildings::GpuBuildings;
use crate::mesh;
use crate::mvt;
use crate::play::Play;
use crate::pmtiles::Archive;
use crate::style::Style;
use crate::text::{self, Assets, TileText};
use crate::types::TileId;
use std::collections::{HashMap, HashSet};
use std::io::{self, ErrorKind};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};

// How many bytes of new tiles go to the GPU in one frame, at most (a larger one goes in pieces).
const UPLOAD: usize = 1_000_000;
const WORKERS: usize = 3;
// A coarse tile this many levels up is asked for first where nothing at all is there.
const COARSE: u8 = 3;
// The level at which a few tiles are all of the country: kept, so a move to the other end of it has something to show.
const LAND: u8 = 6;
// More tiles than this are never asked for at once.
pub const MOST: usize = 40;

pub struct TileData { pub id: TileId, pub mesh: mesh::Mesh, pub buildings: buildings::Mesh, pub text: Arc<TileText> }

// Beside each tile whether only its names are made again, for a map in another look.
struct Work { queue: Vec<(TileId, bool)>, going: HashSet<TileId>, style: Arc<Style>, archive: Arc<dyn Archive>, turn: u32, closed: bool }

enum New { Tile(TileData), Names(Arc<TileText>) }
type Made = (u32, TileId, io::Result<New>);

struct Shared { work: Mutex<Work>, ready: Condvar }

enum State { Gpu { mesh: Option<GpuMesh>, buildings: Option<GpuBuildings>, text: Arc<TileText> }, Failed }

// turn: the style it was made with. again: a new one couldn't be had, and isn't asked for before this time.
struct Slot { state: State, used: u64, bytes: usize, turn: u32, again: f64 }

impl Slot {
    fn delete(self, gl: &glow::Context) {
        if let State::Gpu { mesh, buildings, .. } = self.state {
            if let Some(m) = mesh { m.delete(gl); }
            if let Some(b) = buildings { b.delete(gl); }
        }
    }
}

// A large tile on its way to the GPU, so many bytes of it there.
struct Half { data: TileData, mesh: GpuMesh, there: usize }

pub struct Tiles {
    shared: Arc<Shared>, from: Receiver<Made>, made: HashMap<TileId, (TileData, u64)>, half: Option<Half>,
    slots: HashMap<TileId, Slot>, play: Play, frame: u64, last: f64, turn: u32,
    pub bytes: usize, pub budget: usize, zooms: (u8, u8),
    // The right tiles of the last frame, and whether each was there whole.
    pub right: Vec<TileId>, pub whole: bool,
    // Its first picture was there.
    begun: bool,
    // It wasn't yet when this frame began.
    pub anew: bool,
    // How many of them couldn't be read.
    pub failed: usize,
    // The pause after the last failure: until when, and how long.
    pause: (f64, f64),
}

impl Tiles {
    pub fn new(style: Arc<Style>, archive: Arc<dyn Archive>, assets: Arc<Assets>, budget: usize, wake: Arc<dyn Fn() + Send + Sync>) -> Tiles {
        let zooms = archive.zooms();
        let shared = Arc::new(Shared {
            work: Mutex::new(Work { queue: Vec::new(), going: HashSet::new(), style, archive, turn: 0, closed: false }), ready: Condvar::new(),
        });
        let (tx, from) = channel();
        for i in 0..WORKERS {
            let (shared, assets, tx, wake) = (shared.clone(), assets.clone(), tx.clone(), wake.clone());
            let _ = std::thread::Builder::new().name(format!("kavmap-{i}")).spawn(move || worker(shared, assets, tx, wake));
        }
        Tiles { shared, from, made: HashMap::new(), half: None, slots: HashMap::new(), play: Play::default(), frame: 0, last: 0.0, turn: 0, bytes: 0, budget, zooms, right: Vec::new(), whole: false, begun: false, anew: true, failed: 0, pause: (0.0, 0.0) }
    }

    // Other names: those of every tile are made again, and the old ones stay until then (named).
    pub fn restyle(&mut self, gl: &glow::Context, style: Arc<Style>, archive: Arc<dyn Archive>) {
        if let Some(h) = self.half.take() { h.mesh.delete(gl); }
        self.turn += 1;
        self.set(style, archive, true);
        self.made.clear();
        self.retry();
    }

    // The same tiles in other colors, or read from another place.
    pub fn repaint(&mut self, style: Arc<Style>, archive: Arc<dyn Archive>) { self.set(style, archive, false); }

    fn set(&mut self, style: Arc<Style>, archive: Arc<dyn Archive>, anew: bool) {
        let mut w = lock(&self.shared.work);
        (w.style, w.archive, w.turn) = (style, archive, self.turn);
        if anew { w.queue.clear(); w.going.clear(); }
    }

    pub fn reads(&self, archive: &Arc<dyn Archive>) -> bool { Arc::ptr_eq(&lock(&self.shared.work).archive, archive) }

    // gl: None when the context is gone and its buffers with it.
    pub fn forget(&mut self, gl: Option<&glow::Context>) {
        if let (Some(h), Some(gl)) = (self.half.take(), gl) { h.mesh.delete(gl); }
        for (_, s) in self.slots.drain() {
            if let Some(gl) = gl { s.delete(gl); }
        }
        self.made.clear();
        self.play.clear();
        self.bytes = 0;
        self.begun = false;
    }

    // One frame: takes in what the workers made, asks for what is missing, and works out what to draw. needs: what the flight will show, in the order to make it. True while more frames are needed.
    pub fn frame(&mut self, gl: &glow::Context, cam: &Camera, needs: &[Need], now: f64) -> bool {
        self.frame += 1;
        let dt = if self.last == 0.0 { 0.0 } else { (now - self.last).clamp(0.0, 0.05) };
        self.last = now;
        while let Ok((turn, id, made)) = self.from.try_recv() {
            if turn != self.turn { continue; }
            lock(&self.shared.work).going.remove(&id);
            match made {
                Ok(New::Tile(d)) => { self.pause = (0.0, 0.0); self.made.insert(id, (d, self.frame)); }
                // Let go meanwhile: it is asked for again, whole.
                Ok(New::Names(new)) => if let Some(Slot { state: State::Gpu { text, .. }, turn: made, .. }) = self.slots.get_mut(&id) { (*text, *made) = (new, turn); },
                // Sent away: it was no longer needed.
                Err(e) if e.kind() == ErrorKind::Interrupted => {}
                // Broken bytes don't mend by themselves; anything else may.
                Err(e) => {
                    let again = if e.kind() == ErrorKind::InvalidData { f64::INFINITY } else { self.later(now) };
                    // One made for the style before stays.
                    if self.there(id) { if let Some(s) = self.slots.get_mut(&id) { s.again = again; } }
                    else { self.slots.insert(id, Slot { state: State::Failed, used: self.frame, bytes: 0, turn, again }); }
                }
            }
        }
        self.zooms = lock(&self.shared.work).archive.zooms();
        let right = cover(cam, self.zooms, MOST);
        self.ask(cam, &right, needs, now);
        let waiting = self.upload(gl, &right);
        // Nobody sees a map before its first picture is whole (the app covers it): what comes until then is there at once.
        self.anew = !self.begun && self.failed == 0;
        let dt = if self.anew { 1.0 } else { dt };
        let slots = &self.slots;
        let fading = self.play.step(&right, |t| matches!(slots.get(&t), Some(Slot { state: State::Gpu { .. }, .. })), dt);
        for p in &self.play.parts { if let Some(s) = self.slots.get_mut(&p.id) { s.used = self.frame; } }
        self.failed = right.iter().filter(|t| matches!(self.slots.get(t), Some(Slot { state: State::Failed, .. }))).count();
        self.whole = right.iter().all(|t| self.there(*t)) && !fading;
        self.begun |= self.whole;
        self.right = right;
        self.evict(gl);
        fading || waiting
    }

    pub fn zooms(&self) -> (u8, u8) { self.zooms }

    // Whether the right tiles have the names of the look asked for last, but for those that can't be had now.
    pub fn named(&self) -> bool { self.right.iter().all(|t| self.slots.get(t).is_some_and(|s| s.turn == self.turn || s.again > self.last)) }

    // The ones that failed, asked for again now.
    pub fn retry(&mut self) {
        self.slots.retain(|_, s| { s.again = 0.0; !matches!(s.state, State::Failed) });
        self.pause = (0.0, 0.0);
    }

    // When what failed now is asked for again: all of it together, each time later.
    fn later(&mut self, now: f64) -> f64 {
        let (until, last) = self.pause;
        if now >= until { let lasts = (last * 2.0).clamp(2.0, 15.0); self.pause = (now + lasts, lasts); }
        self.pause.0
    }

    // When the next frame is wanted, to ask again for the right tiles that failed.
    pub fn wait(&self) -> Option<f64> { self.right.iter().filter_map(|t| self.slots.get(t)).map(|s| s.again).filter(|a| *a > self.last && a.is_finite()).min_by(f64::total_cmp) }

    fn there(&self, id: TileId) -> bool { matches!(self.slots.get(&id), Some(Slot { state: State::Gpu { .. }, .. })) }

    fn ask(&mut self, cam: &Camera, right: &[TileId], needs: &[Need], now: f64) {
        let bare: Vec<TileId> = right.iter().copied().filter(|t| t.z > self.zooms.0 && !self.there(*t) && !t.ancestors().take(READY as usize).any(|a| self.there(a))).collect();
        let mut near = ready(cam, self.zooms);
        let land = LAND.clamp(self.zooms.0, self.zooms.1);
        if let Some(t) = near.first().and_then(|t| t.up(t.z.checked_sub(land)?)) {
            for (x, y) in (0..9).map(|i| (t.x + i % 3, t.y + i / 3)) { if x > 0 && y > 0 && x <= 1 << land && y <= 1 << land { near.push(TileId { z: land, x: x - 1, y: y - 1 }); } }
        }
        self.slots.retain(|_, s| !matches!(s.state, State::Failed) || now < s.again);
        let missing: Vec<TileId> = near.iter().copied().filter(|t| !self.there(*t)).collect();
        let mut queue = Vec::new();
        let mut seen = HashSet::new();
        let (turn, frame, slots, made, half) = (self.turn, self.frame, &mut self.slots, &mut self.made, self.half.as_ref().map(|h| h.data.id));
        let mut want = |id: TileId| {
            if half == Some(id) { return; }
            if let Some(s) = slots.get_mut(&id) { s.used = frame; if s.turn == turn || now < s.again { return; } }
            if let Some(m) = made.get_mut(&id) { m.1 = frame; } else if seen.insert(id) { queue.push(id); }
        };
        // Where nothing is there to stand in, one coarse tile first: it covers the most for the least.
        for t in &bare { want(t.up(COARSE).unwrap_or(*t)); }
        for n in needs { want(n.tile); }
        // Before the right ones, or a camera that never rests leaves them behind; only a map's first picture comes before all.
        if self.begun { for t in missing { want(t); } }
        // On the way the flight knows best what is worth making: this moment's own tiles would be gone before they are there.
        if needs.is_empty() { for t in right { want(*t); } }
        for t in near { want(t); }
        let mut w = lock(&self.shared.work);
        w.archive.want(&queue);
        queue.retain(|t| !w.going.contains(t));
        if queue.is_empty() { w.queue.clear(); return; }
        queue.reverse(); // workers take from the end
        w.queue = queue.into_iter().map(|t| (t, self.there(t))).collect();
        drop(w);
        self.shared.ready.notify_all();
    }

    fn upload(&mut self, gl: &glow::Context, right: &[TileId]) -> bool {
        // Made for a way that was left since: not worth the GPU.
        self.made.retain(|_, m| m.1 + 300 > self.frame);
        let mut order: Vec<TileId> = self.made.keys().copied().collect();
        order.sort_by_key(|t| (!right.contains(t), *t));
        let mut left = UPLOAD;
        if let Some(mut h) = self.half.take() {
            let was = h.there;
            h.there = h.mesh.fill(gl, &h.data.mesh, was, left);
            if h.there < h.mesh.bytes { self.half = Some(h); return true; }
            left -= h.there - was;
            self.keep(gl, h.data, Some(h.mesh));
        }
        for id in order {
            let Some(size) = self.made.get(&id).map(|m| m.0.mesh.bytes() + m.0.buildings.bytes()) else { continue };
            if size > left && size <= UPLOAD { return true; }
            let Some((data, _)) = self.made.remove(&id) else { continue };
            // No memory for its buffers: the place goes without, the map goes on.
            let mesh = GpuMesh::new(gl, &data.mesh, size <= left).unwrap_or(None);
            match mesh {
                Some(mesh) if size > left => {
                    let there = mesh.fill(gl, &data.mesh, 0, left);
                    self.half = Some(Half { data, mesh, there });
                    return true;
                }
                mesh => self.keep(gl, data, mesh),
            }
            left = left.saturating_sub(size);
        }
        false
    }

    // A tile that is all there takes its place.
    fn keep(&mut self, gl: &glow::Context, data: TileData, mesh: Option<GpuMesh>) {
        let bytes = data.mesh.bytes() + data.buildings.bytes();
        let buildings = GpuBuildings::new(gl, &data.buildings).unwrap_or(None);
        let slot = Slot { state: State::Gpu { mesh, buildings, text: data.text }, used: self.frame, bytes, turn: self.turn, again: 0.0 };
        if let Some(old) = self.slots.insert(data.id, slot) { self.bytes -= old.bytes; old.delete(gl); }
        self.bytes += bytes;
    }

    fn evict(&mut self, gl: &glow::Context) {
        if self.bytes <= self.budget && self.slots.len() < 600 { return; }
        let mut old: Vec<(u64, TileId)> = self.slots.iter().filter(|(_, s)| s.used + 2 < self.frame).map(|(id, s)| (s.used, *id)).collect();
        old.sort();
        for (_, id) in old {
            if self.bytes <= self.budget * 9 / 10 && self.slots.len() < 500 { break; }
            if let Some(s) = self.slots.remove(&id) {
                self.bytes -= s.bytes;
                s.delete(gl);
            }
        }
    }

    pub fn draw(&self, gl: &glow::Context, base: &Base, cam: &Camera) -> usize {
        let shown: Vec<Shown> = self.play.parts.iter().map(|p| {
            let mesh = match self.slots.get(&p.id) { Some(Slot { state: State::Gpu { mesh, .. }, .. }) => mesh.as_ref(), _ => None };
            Shown { id: p.id, mesh, fade: ease(p.shows) }
        }).collect();
        base.draw(gl, cam, &shown);
        shown.len()
    }

    // A tile's standing buildings.
    pub fn buildings(&self, id: TileId) -> Option<&GpuBuildings> {
        match self.slots.get(&id) { Some(Slot { state: State::Gpu { buildings, .. }, .. }) => buildings.as_ref(), _ => None }
    }

    // The tiles whose names may show, coarse to fine: the right ones that are there, and what stands in for the others.
    pub fn texts(&self) -> Vec<(TileId, Arc<TileText>)> {
        let missing: Vec<TileId> = self.right.iter().copied().filter(|t| !self.there(*t)).collect();
        let mut all: Vec<TileId> = self.right.iter().copied().filter(|t| self.there(*t)).collect();
        all.extend(self.play.parts.iter().map(|p| p.id).filter(|p| !self.right.contains(p) && missing.iter().any(|m| p.contains(m) || m.contains(p))));
        all.sort();
        all.into_iter().filter_map(|id| match self.slots.get(&id) {
            Some(Slot { state: State::Gpu { text, .. }, .. }) => Some((id, text.clone())),
            _ => None,
        }).collect()
    }
}

impl Drop for Tiles {
    fn drop(&mut self) {
        lock(&self.shared.work).closed = true;
        self.shared.ready.notify_all();
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

fn ease(t: f32) -> f32 { t * t * (3.0 - 2.0 * t) }

fn worker(shared: Arc<Shared>, assets: Arc<Assets>, tx: Sender<Made>, wake: Arc<dyn Fn() + Send + Sync>) {
    #[cfg(target_os = "android")]
    unsafe { libc::setpriority(libc::PRIO_PROCESS as _, 0, 5); }
    loop {
        let (id, names, style, archive, turn) = {
            let mut w = lock(&shared.work);
            loop {
                if w.closed { return; }
                if let Some((id, names)) = w.queue.pop() {
                    w.going.insert(id);
                    break (id, names, w.style.clone(), w.archive.clone(), w.turn);
                }
                w = shared.ready.wait(w).unwrap_or_else(|e| e.into_inner());
            }
        };
        // A tile that breaks the code is a failed tile, never a dead thread.
        let made = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            if names { Ok(New::Names(Arc::new(read(id, &*archive)?.map_or_else(TileText::default, |tile| text::collect(id, &tile, &style, &assets))))) }
            else { make(id, &style, &*archive, &assets).map(New::Tile) }
        })).unwrap_or_else(|_| Err(io::Error::new(ErrorKind::InvalidData, "it broke the code")));
        if let Some(e) = made.as_ref().err().filter(|e| e.kind() != ErrorKind::Interrupted) { crate::log(&format!("tile {id:?}: {e}")); }
        if tx.send((turn, id, made)).is_err() { return; }
        wake();
    }
}

// None where there is nothing in the file, nor in any coarser tile.
fn read(id: TileId, archive: &dyn Archive) -> io::Result<Option<mvt::Tile>> {
    // Where the file ends, the land and the sea go on as the nearest coarser tile has them.
    let Some(found) = std::iter::once(id).chain(id.ancestors()).find_map(|t| archive.tile(t).map(|d| d.map(|d| (t, d))).transpose()) else { return Ok(None) };
    let (from, data) = found?;
    let mut tile = mvt::decode(&data).map_err(|e| io::Error::new(ErrorKind::InvalidData, e))?;
    if from != id { mesh::ground(&mut tile, from, id); }
    Ok(Some(tile))
}

pub fn make(id: TileId, style: &Style, archive: &dyn Archive, assets: &Assets) -> io::Result<TileData> {
    let Some(tile) = read(id, archive)? else {
        return Ok(TileData { id, mesh: mesh::Mesh::default(), buildings: buildings::Mesh::default(), text: Arc::new(TileText::default()) });
    };
    Ok(TileData { id, mesh: mesh::build(id, &tile, style), buildings: buildings::build(id, &tile, style), text: Arc::new(text::collect(id, &tile, style, assets)) })
}
