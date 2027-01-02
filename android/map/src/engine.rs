// One map: takes the app's commands, and draws a frame. Lives on the thread that has the GL context.
use crate::buildings;
use crate::camera::Camera;
use crate::draw::{self, base::Base};
use crate::draw::buildings::Buildings;
use crate::draw::custom::{self, Foreign};
use crate::draw::glass::{Glass, Pane};
use crate::draw::share::Share;
use crate::draw::overlay::Overlay;
use crate::draw::raster::Raster;
use crate::flight::{Flight, Goal, Need, Room};
use crate::overlay::{Handed, Put, Roads, Scene, Way};
use crate::pmtiles::Archive;
use crate::raster::{self, Answered, Want};
use crate::style::table::{GROUND, ROW};
use crate::style::{Change, Style};
use crate::text::{Assets, Text};
use crate::tiles::{Tiles, MOST};
use glow::HasContext;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};

pub enum Command {
    Look { style: Arc<Style>, archive: Arc<dyn Archive> },
    // Where the camera is from now on; ends a flight.
    Camera(Camera),
    // ms: 0 for as long as the way asks for. room: the part of the screen that shows the map, or all of it. pace: the phone's animation setting.
    Fly { to: Camera, ms: f32, room: Option<Room>, pace: f32 },
    Stop,
    Retry,
    // The app's lines, dots, marks and areas (overlay).
    Put(Put),
    // What was fetched for a number of Shared.wants.
    Picture(u64, Answered),
    Glass(Vec<Pane>),
    // The map under those panes, without their glass (Shared.bare).
    Bare,
    Buildings(bool),
    // Drawn before the first group from this number on: one at each number, none to take it away.
    Foreign { before: i32, layer: Option<Foreign> },
}

// put: how many there were so far. held: those of the app's things that wait (Shared::hold), and the number before them.
#[derive(Default)]
struct Commands { put: i64, all: Vec<Command>, held: Vec<Command>, before: i64, holds: u32, closed: bool }

// What the app's thread sees of a map: where to put commands, and where the camera was in the last frame.
#[derive(Default)]
pub struct Shared {
    commands: Mutex<Commands>, pub camera: Mutex<Camera>,
    // What the app put on the map, as last drawn (hit.rs answers taps from it), and the roads of its lines.
    pub scene: Arc<Mutex<Scene>>, pub roads: Roads, pub handed: Handed,
    // The way of a route that draws itself, for what is handed over after it.
    pub way: Mutex<Option<Arc<Way>>>,
    // The picture tiles to fetch now, soonest first, when the list has changed (Frame::wants); any other one is no longer needed.
    pub wants: Mutex<Option<Vec<Want>>>,
    // The last answer to Bare (Glass::read).
    pub bare: Mutex<Option<Vec<i32>>>,
}

impl Shared {
    // Its number: the frame that has it in it says so (Frame::seen).
    pub fn put(&self, c: Command) -> i64 {
        let mut all = self.commands.lock().unwrap_or_else(|e| e.into_inner());
        if all.closed { return all.put; }
        if all.holds > 0 && matches!(c, Command::Put(_) | Command::Bare) {
            if all.held.is_empty() { all.before = all.put; }
            all.held.push(c);
        } else if let (Command::Camera(_), Some(last @ Command::Camera(_))) = (&c, all.all.last_mut()) {
            // Only the last of them is ever drawn, and a map behind another tab draws none while its page follows the rider.
            *last = c;
        } else { all.all.push(c); }
        all.put += 1;
        all.put
    }

    // What the app puts on the map between on and off comes in one frame: a mark that goes from one group to another is in neither for
    // none. What asks for the map under the glass waits with it, or the answer is older than the question; the camera and the rest don't.
    pub fn hold(&self, on: bool) {
        let mut all = self.commands.lock().unwrap_or_else(|e| e.into_inner());
        all.holds = if on { all.holds + 1 } else { all.holds.saturating_sub(1) };
        if all.holds == 0 { let held = std::mem::take(&mut all.held); all.all.extend(held); }
    }

    // What there is for the next frame, and the number up to which it has them all.
    fn take(&self) -> (i64, Vec<Command>) {
        let mut c = self.commands.lock().unwrap_or_else(|e| e.into_inner());
        (if c.held.is_empty() { c.put } else { c.before }, std::mem::take(&mut c.all))
    }

    // The map is closed: it takes in no more, and lets go of what the app gave it.
    pub fn close(&self) {
        let all = { let mut c = self.commands.lock().unwrap_or_else(|e| e.into_inner()); c.closed = true; (std::mem::take(&mut c.all), std::mem::take(&mut c.held)) };
        drop(all);
        *self.scene.lock().unwrap_or_else(|e| e.into_inner()) = Scene::default();
        *self.way.lock().unwrap_or_else(|e| e.into_inner()) = None;
        *self.wants.lock().unwrap_or_else(|e| e.into_inner()) = None;
        *self.bare.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }
}

#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Frame {
    pub again: bool, pub whole: bool, pub flying: bool, pub seen: i64, pub tiles: usize, pub bytes: usize, pub failed: usize, pub wants: bool,
    // Not again at once, but in so many seconds (a halo's next step).
    pub wait: Option<f32>,
}

pub struct Engine {
    gl: glow::Context, shared: Arc<Shared>, wake: Arc<dyn Fn() + Send + Sync>, assets: Arc<Assets>,
    base: Base, stands: Buildings, overlay: Overlay, text: Text, glass: Glass, share: Option<Share>, raster: Raster, tiles: Option<Tiles>, style: Option<Arc<Style>>,
    camera: Camera, flight: Option<Flight>, panes: Vec<Pane>, bare: bool, buildings: bool, standing: bool, up: buildings::Stands, foreign: BTreeMap<i32, (Foreign, bool)>, budget: usize, seen: i64, rows: Vec<[f32; 4]>,
    // The camera of the frame before the last, when the last was, and the time between them.
    before: (Camera, f64), apart: f64,
    // Another map was asked for: the one before, shown until that has its tiles, and since when.
    leaving: Option<(Tiles, Arc<Style>, f64)>,
    // Letters and pictures of the map that is to come, when they aren't these.
    coming: Option<Arc<Assets>>,
    signs: Vec<(String, u32, u32, Vec<u8>)>,
    // Since when the same map is to come in other colors: it stays as it was until the names are made, which carry their own.
    turning: Option<f64>,
    // The tiles the flight will show, and when that was worked out.
    needs: (f64, Vec<Need>),
}

// The buildings stand up at the first tilt and lie down again under the second, so a tilt held about there doesn't flicker.
const UP: f64 = 8.0;
const DOWN: f64 = 4.0;
// The longest a map stays for one whose tiles or names don't come.
const LEAVE: f64 = 5.0;

impl Engine {
    // budget: how many bytes of tiles the GPU keeps. wake: asks for a frame, from any thread.
    pub fn new(gl: glow::Context, shared: Arc<Shared>, assets: Arc<Assets>, budget: usize, wake: Arc<dyn Fn() + Send + Sync>) -> Result<Engine, String> {
        draw::know(&gl);
        Ok(Engine {
            base: Base::new(&gl)?, stands: Buildings::new(&gl)?, overlay: Overlay::new(&gl, shared.scene.clone())?, text: Text::new(&gl, assets.clone())?, glass: Glass::new(&gl)?, share: None, raster: Raster::new(&gl)?,
            tiles: None, style: None, camera: Camera::default(), flight: None, panes: Vec::new(), bare: false, buildings: true, standing: false, up: Default::default(), foreign: BTreeMap::new(),
            gl, shared, wake, budget, assets, seen: 0, rows: Vec::new(), before: (Camera::default(), 0.0), apart: 0.0, leaving: None, coming: None, signs: Vec::new(), turning: None, needs: (0.0, Vec::new()),
        })
    }

    fn take(&mut self, now: f64) {
        let (seen, sent) = self.shared.take();
        self.seen = seen;
        for c in sent {
            match c {
                Command::Look { style, archive } => {
                    // The same map in other colors keeps its tiles, and turns into them in one frame.
                    let other = self.coming.as_ref().unwrap_or(&self.assets).next(&style.rest);
                    let (style, change) = match (&self.style, &self.tiles) {
                        (Some(old), Some(t)) if t.reads(&archive) && other.is_none() => style.after(old),
                        _ => ((*style).clone(), Change::Tiles),
                    };
                    let style = Arc::new(style);
                    if change == Change::Names {
                        self.text.restyle();
                        // Under a map that is still to come nothing of it is seen yet.
                        if self.leaving.is_none() { self.text.turn(); self.turning.get_or_insert(now); }
                    }
                    // Names asked for in a look that is left again don't come.
                    if self.text.turns() { self.text.turn(); }
                    if change != Change::Tiles && self.turning.is_none() { style.lock().turn(); }
                    self.raster.look(&self.gl, &raster::sources(&style.rest));
                    let old = self.style.replace(style.clone());
                    match &mut self.tiles {
                        Some(t) if change == Change::Paint => t.repaint(style, archive),
                        Some(t) if change == Change::Names => t.restyle(&self.gl, style, archive),
                        _ => {
                            self.turning = None;
                            if other.is_some() { self.coming = other; }
                            let new = Tiles::new(style, archive, self.coming.as_ref().unwrap_or(&self.assets).clone(), self.budget, self.wake.clone());
                            let gone = self.tiles.replace(new);
                            // The one that never came to be seen goes; the one before it stays.
                            if self.leaving.is_some() { if let Some(mut t) = gone { t.forget(Some(&self.gl)); } }
                            else if let (Some(t), Some(s)) = (gone, old) { self.leaving = Some((t, s, now)); }
                            else { self.come(); }
                        }
                    }
                }
                Command::Camera(c) => { self.flight = None; self.camera = c; }
                Command::Fly { to, ms, room, pace } => {
                    let goal = Goal { to, lasts: ms as f64 / 1000.0, room: room.unwrap_or(Room::whole(&to)), pace: pace as f64 };
                    match &mut self.flight {
                        Some(f) => f.turn_to(goal, now),
                        None => {
                            let (before, at) = self.before;
                            let f = Flight::start(self.camera, goal, now);
                            // Taken from the rider's hand or a glide: on at that speed.
                            self.flight = Some(if before != self.camera && before.w == self.camera.w && now - at < 0.1 { f.moving(before, self.apart) } else { f });
                        }
                    }
                    if let (Some(f), Some(t)) = (&self.flight, &self.tiles) { self.needs = (now, f.needs(now, t.zooms(), MOST)); }
                }
                Command::Stop => self.flight = None,
                Command::Retry => if let Some(t) = &mut self.tiles { t.retry(); },
                // Road signs' plates belong to the names.
                Command::Put(Put::Image { name, width, height, rgba }) if name.starts_with("kav-shield-") => self.signs.push((name, width, height, rgba)),
                Command::Put(p) => self.overlay.put(p),
                Command::Picture(number, answer) => self.raster.answer(number, answer),
                Command::Glass(p) => self.panes = p,
                Command::Bare => self.bare = true,
                Command::Buildings(on) => self.buildings = on,
                Command::Foreign { before, layer } => {
                    let old = match layer { Some(l) => self.foreign.insert(before, (l, false)), None => self.foreign.remove(&before) };
                    if let Some((Foreign { context, end: Some(end), .. }, _)) = old { end(context); }
                }
            }
        }
    }

    // The new map takes over, with its own letters.
    fn come(&mut self) {
        let Some(a) = self.coming.take() else { return self.text.restyle() };
        match self.text.change(a.clone()) { Ok(()) => self.assets = a, Err(e) => crate::log(&format!("no names: {e}")) }
    }

    // Road signs' plates, once it is known how many pixels a dp has.
    fn hang(&mut self) {
        if self.camera.density <= 0.0 { return; }
        for (name, w, h, rgba) in std::mem::take(&mut self.signs) {
            if let Some(a) = &self.coming { a.image(&name, w, h, self.camera.density, rgba.clone()); }
            self.assets.image(&name, w, h, self.camera.density, rgba);
        }
    }

    // One frame, into whatever framebuffer is bound (it needs a stencil). now: the time it will be seen, seconds.
    pub fn frame(&mut self, now: f64) -> Frame {
        let was = self.camera;
        self.take(now);
        self.hang();
        let mut flying = false;
        if let Some(f) = &mut self.flight {
            let (cam, going) = f.step(now);
            self.camera = cam;
            flying = going;
        }
        if !flying { self.flight = None; self.needs.1.clear(); }
        let since = now - self.needs.0;
        self.needs.1.retain(|n| n.until > since);
        let cam = self.camera;
        self.apart = (now - self.before.1).max(1e-3);
        self.before = (was, now);
        *self.shared.camera.lock().unwrap_or_else(|e| e.into_inner()) = cam;
        let mut again = flying;
        let sized = cam.w >= 1.0 && cam.h >= 1.0;
        if let (Some(t), true) = (&mut self.tiles, sized) { again |= t.frame(&self.gl, &cam, &self.needs.1, now); }
        if let (Some((old, ..)), true) = (&mut self.leaving, sized) { old.frame(&self.gl, &cam, &[], now); }
        // Another look is seen once its names are there too: they and the ground change in one frame.
        let since = self.leaving.as_ref().map(|l| l.2).or(self.turning);
        let made = since.is_none_or(|at| now - at > LEAVE || self.tiles.as_ref().is_some_and(|t| t.named() && (t.whole || self.leaving.is_none())));
        let mut turned = false;
        if since.is_some() && made {
            if self.coming.is_some() || self.text.answered() {
                turned = true;
                self.turning = None;
                if let Some(s) = &self.style { s.lock().turn(); }
                if let Some((mut old, ..)) = self.leaving.take() { old.forget(Some(&self.gl)); self.come(); }
            } else if !self.text.turns() { self.text.turn(); }
        }
        again |= since.is_some();
        let (gl, zoom) = (&self.gl, cam.style_zoom() as f32);
        let style = self.leaving.as_ref().map(|l| &l.1).or(self.style.as_ref());
        if let Some(style) = style {
            // A worker writing in the table just now: last frame's rows do for one more, but not under another look's names.
            if turned { style.lock().write_to(zoom, cam.density, &mut self.rows); self.base.styles(gl, &self.rows); }
            else if style.rows(zoom, cam.density, &mut self.rows) { self.base.styles(gl, &self.rows); } else { again = true; }
        }
        unsafe {
            gl.viewport(0, 0, cam.w as i32, cam.h as i32);
            let ground = self.rows.get(GROUND as usize * ROW).copied().unwrap_or_default();
            gl.clear_color(ground[0], ground[1], ground[2], ground[3]);
            gl.clear_stencil(0);
            gl.clear(glow::COLOR_BUFFER_BIT | glow::STENCIL_BUFFER_BIT | glow::DEPTH_BUFFER_BIT);
            gl.enable(glow::BLEND);
            gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::CULL_FACE);
        }
        let (mut whole, mut drawn, mut bytes) = (false, 0, 0);
        let mut failed = 0;
        if let (Some(tiles), Some(style)) = (self.leaving.as_ref().map(|l| &l.0).or(self.tiles.as_ref()), style) {
            if sized {
                again |= self.raster.frame(gl, &cam, self.flight.as_ref().map(|f| f.at(now + f.lasts()).0).as_ref(), now);
                self.raster.draw(gl, &cam);
                drawn = tiles.draw(gl, &self.base, &cam);
                // Of the look to come once it is made; until then those of the one there, where the two aren't mixed.
                let texts = if made { self.tiles.as_ref().map(|t| t.texts()) } else { (!self.text.turns()).then(|| tiles.texts()) };
                self.standing = self.buildings && cam.tilt >= if self.standing { DOWN } else { UP };
                let mut moves = false;
                if let Some(mut look) = buildings::look(style, zoom) {
                    if !self.buildings || look.leans && !self.standing { look.risen = 0.0; }
                    moves = self.up.step(&tiles.right, |t| tiles.buildings(t).is_some(), &mut look, self.apart.min(0.05) as f32, tiles.anew);
                    let all: Vec<_> = self.up.up.iter().filter(|(_, up)| **up > 0.0).filter_map(|(t, up)| Some((*t, *up, tiles.buildings(*t)?))).collect();
                    self.stands.draw(gl, &cam, &all, &look);
                } else { self.up.clear(); }
                again |= moves;
                again |= self.text.frame(gl, &cam, texts.as_deref(), now);
                (whole, bytes, failed) = (tiles.whole && !moves && self.leaving.is_none() && self.turning.is_none() && self.raster.whole(), tiles.bytes + self.raster.bytes(), tiles.failed);
            }
        }
        // Something of the app's that moves on by itself, now or in a moment (a breath's next step).
        let next = self.overlay.frame(gl, &cam, now).into_iter().chain(self.tiles.as_ref().and_then(|t| t.wait())).min_by(f64::total_cmp);
        let wait = next.map(|at| (at - now) as f32);
        again |= wait.is_some_and(|w| w < 0.004);
        let mut from = i32::MIN;
        for (&before, (f, begun)) in &mut self.foreign {
            self.overlay.draw(gl, &cam, from..before);
            from = before;
            if !*begun { *begun = true; if let Some(b) = f.begin { b(f.context); } }
            if let Some(r) = f.render { r(f.context, &custom::parameters(&cam)); }
            // It may leave anything behind.
            unsafe {
                gl.enable(glow::BLEND);
                gl.blend_func(glow::ONE, glow::ONE_MINUS_SRC_ALPHA);
                gl.disable(glow::DEPTH_TEST);
                gl.disable(glow::STENCIL_TEST);
                gl.disable(glow::CULL_FACE);
                gl.bind_vertex_array(None);
                gl.active_texture(glow::TEXTURE0);
            }
        }
        self.overlay.draw(gl, &cam, from..i32::MAX);
        if let (Some(s), true) = (&mut self.share, sized) { s.draw(gl, &cam); }
        if let Some(b) = self.glass.read(gl) { *self.shared.bare.lock().unwrap_or_else(|e| e.into_inner()) = Some(b); }
        let asked = (self.bare && !self.glass.reads()).then_some(self.seen);
        if !self.panes.is_empty() || asked.is_some() { self.glass.draw(gl, &cam, &self.panes, asked); }
        if asked.is_some() { self.bare = false; }
        again |= self.bare || self.glass.reads();
        draw::discard(gl, &[glow::STENCIL, glow::DEPTH]);
        let wants = self.raster.wants();
        let new = wants.is_some();
        if new { *self.shared.wants.lock().unwrap_or_else(|e| e.into_inner()) = wants; }
        Frame { again, wait: wait.filter(|_| !again), whole, flying, seen: self.seen, tiles: drawn, bytes, failed, wants: new }
    }

    // The map for the glass in Kav's window, in these textures of w x h from the next frame on; none: no more (Share).
    pub fn share(&mut self, buffers: &[glow::Texture], w: i32, h: i32) -> Result<(), String> {
        if let Some(old) = self.share.take() { old.clear(&self.gl); }
        if !buffers.is_empty() { self.share = Some(Share::new(&self.gl, buffers, w, h)?); }
        Ok(())
    }
    pub fn keep(&mut self, busy: u32) { if let Some(s) = &mut self.share { s.busy = busy; } }
    pub fn shared(&mut self) -> (Option<usize>, bool) { self.share.as_mut().map_or((None, false), |s| s.done(&self.gl)) }

    // Whether this phone's driver draws right (Base::draws).
    pub fn draws(&mut self) -> Result<(), String> {
        if self.base.draws(&self.gl)? { Ok(()) } else { Err("this phone's driver draws wrong".into()) }
    }

    // The context went with everything in it; gl is the new one, bound already.
    pub fn lost(&mut self, gl: glow::Context) -> Result<(), String> {
        self.gl = gl;
        self.base = Base::new(&self.gl)?;
        self.stands = Buildings::new(&self.gl)?;
        self.glass = Glass::new(&self.gl)?;
        self.share = None;
        self.raster.lost(&self.gl)?;
        self.overlay.lost(&self.gl)?;
        self.text.lost(&self.gl)?;
        if let Some(t) = &mut self.tiles { t.forget(None); }
        if let Some((mut t, ..)) = self.leaving.take() { t.forget(None); self.come(); }
        for (f, begun) in self.foreign.values_mut() { if let Some(l) = f.lost { l(f.context); } *begun = false; }
        Ok(())
    }

    // Before the context goes on purpose.
    pub fn close(mut self) {
        for (f, _) in std::mem::take(&mut self.foreign).into_values() { if let Some(end) = f.end { end(f.context); } }
        for t in self.tiles.iter_mut().chain(self.leaving.iter_mut().map(|l| &mut l.0)) { t.forget(Some(&self.gl)); }
        self.raster.clear(&self.gl);
        self.shared.close();
    }
}
