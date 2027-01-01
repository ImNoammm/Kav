// Names on the map, with the road signs and arrows. A tile's names are collected and measured on the worker threads (collect), a thread
// of this part's own decides which of them show and where (place), and every frame draws those where the camera has them now
// (draw). A frame never waits for the other two.
mod assets;
mod collect;
mod draw;
mod glyphs;
mod look;
mod place;
mod road;
mod shape;
mod view;

pub use assets::Assets;
pub use collect::{collect, TileText};

use crate::camera::Camera;
use crate::types::TileId;
use draw::Names;
use place::{Pace, Placed, Placer};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use view::View;

// A thread that broke leaves what it had as it is; the map goes on.
fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

// The least between two placings of a moving map, seconds.
const PAUSE: f64 = 0.1;
// Faster than this the map is in flight: levels of zoom, and screens, a second.
const FAST_ZOOM: f64 = 2.5;
const FAST_MOVE: f64 = 1.5;

struct Ask { cam: Camera, tiles: Vec<Arc<TileText>>, pace: Pace }

#[derive(Default)]
struct Desk { ask: Mutex<(Option<Ask>, bool)>, bell: Condvar, answer: Mutex<Option<Vec<Placed>>> }

// The names stay as they are; those of the other look were asked for; they are there, and come all at once.
#[derive(Copy, Clone, PartialEq)]
enum Turn { Stays, Asked, There }

pub struct Text {
    assets: Arc<Assets>, desk: Arc<Desk>, names: Names,
    // What was last asked about, and when; and whether the answer is still to come.
    cam: Camera, tiles: Vec<Arc<TileText>>, pace: Pace, news: u32, asked: f64, waiting: bool,
    // The last frame's camera and time, and when it last moved and how.
    was: (Camera, f64), moved: f64, way: Pace,
    // The map is to come in another look.
    turn: Option<Turn>,
}

impl Text {
    pub fn new(gl: &glow::Context, assets: Arc<Assets>) -> Result<Text, String> {
        let desk = Arc::new(Desk::default());
        let (theirs, with) = (desk.clone(), assets.clone());
        std::thread::Builder::new().name("kavmap-names".into()).spawn(move || placing(theirs, with)).map_err(|e| e.to_string())?;
        Ok(Text { names: Names::new(gl)?, assets, desk, cam: Camera::default(), tiles: Vec::new(), pace: Pace::Rest, news: 0, asked: f64::MIN, waiting: false, was: (Camera::default(), 0.0), moved: 0.0, way: Pace::Rest, turn: None })
    }

    // Another style.
    pub fn restyle(&mut self) { self.assets.forget_rules(); }

    // The names there now stay until frame was given those of another look and answered says they are there: the next frame has them.
    pub fn turn(&mut self) { self.turn = Some(Turn::Stays); }
    pub fn turns(&self) -> bool { self.turn.is_some() }
    pub fn answered(&mut self) -> bool {
        if self.turn == Some(Turn::Asked) && lock(&self.desk.answer).is_some() { self.turn = Some(Turn::There); }
        self.turn == Some(Turn::There)
    }

    // A style with other letters or pictures.
    pub fn change(&mut self, assets: Arc<Assets>) -> Result<(), String> {
        let desk = Arc::new(Desk::default());
        let (theirs, with) = (desk.clone(), assets.clone());
        std::thread::Builder::new().name("kavmap-names".into()).spawn(move || placing(theirs, with)).map_err(|e| e.to_string())?;
        self.end();
        (self.desk, self.assets, self.waiting, self.turn) = (desk, assets, false, None);
        self.tiles.clear();
        self.names.restart();
        Ok(())
    }

    // The placing thread ends once it is done.
    fn end(&self) {
        lock(&self.desk.ask).1 = true;
        self.desk.bell.notify_one();
    }

    // Draws the names of the tiles shown, or, without them, those it has. True while something fades or waits. Leaves blending on and no VAO, depth or stencil.
    pub fn frame(&mut self, gl: &glow::Context, cam: &Camera, shown: Option<&[(TileId, Arc<TileText>)]>, now: f64) -> bool {
        let view = View::new(cam);
        // Held only while the other thread puts an answer in or this one takes it out.
        let answer = if self.turn == Some(Turn::Asked) { None } else { lock(&self.desk.answer).take() };
        if let Some(placed) = answer {
            self.waiting = false;
            // One asked for before the turn comes too late.
            if self.turn != Some(Turn::Stays) { self.names.take(placed, &view, self.turn.take().is_some()); }
        }
        self.way = self.moves(cam, now);
        let pace = self.way;
        let news = self.assets.news.load(Ordering::Relaxed);
        let Some(shown) = shown else {
            self.names.step(cam, &view, now);
            self.names.draw(gl, view.size, &self.assets);
            return true;
        };
        let same = self.turn != Some(Turn::Stays) && shown.len() == self.tiles.len() && shown.iter().zip(&self.tiles).all(|((_, a), b)| Arc::ptr_eq(a, b));
        let stale = !same || *cam != self.cam || pace != self.pace || news != self.news;
        if stale && !self.waiting && (!same || now - self.asked >= PAUSE || now < self.asked) {
            if !same { self.tiles = shown.iter().map(|(_, t)| t.clone()).collect(); }
            (self.cam, self.pace, self.news, self.asked, self.waiting) = (*cam, pace, news, now, true);
            if self.turn.is_some() { self.turn = Some(Turn::Asked); }
            lock(&self.desk.ask).0 = Some(Ask { cam: *cam, tiles: self.tiles.clone(), pace });
            self.desk.bell.notify_one();
        }
        let fading = self.names.step(cam, &view, now);
        self.names.draw(gl, view.size, &self.assets);
        fading || self.waiting || stale || pace != Pace::Rest
    }

    fn moves(&mut self, cam: &Camera, now: f64) -> Pace {
        let (was, then) = self.was;
        let dt = now - then;
        if !(dt > 0.0) { return self.way; }
        self.was = (*cam, now);
        // Not at once: an app may move the camera only every second frame.
        if was == *cam { return if now - self.moved > PAUSE { Pace::Rest } else { self.way }; }
        // The first there is.
        if was.w == 0.0 { return Pace::Rest; }
        self.moved = now;
        if dt > 0.25 || was.w != cam.w { return Pace::Moves; }
        let moved = (cam.x - was.x).hypot(cam.y - was.y) * cam.px_per_world() / cam.h.max(1.0) as f64;
        // Under half the speed again before new names come: a flight's end is slow anyway, and a speed about the limit doesn't flicker.
        let least = if self.way == Pace::Flies { 0.5 } else { 1.0 };
        if (cam.zoom - was.zoom).abs() / dt > FAST_ZOOM * least || moved / dt > FAST_MOVE * least { Pace::Flies } else { Pace::Moves }
    }

    // The GL context went with all in it; gl is the new one.
    pub fn lost(&mut self, gl: &glow::Context) -> Result<(), String> { self.names.lost(gl) }
}

impl Drop for Text {
    fn drop(&mut self) { self.end(); }
}

fn placing(desk: Arc<Desk>, assets: Arc<Assets>) {
    #[cfg(target_os = "android")]
    unsafe { libc::setpriority(libc::PRIO_PROCESS as _, 0, 4); }
    let mut placer = Placer::default();
    loop {
        let ask = {
            let mut a = lock(&desk.ask);
            loop {
                if a.1 { return; }
                if let Some(ask) = a.0.take() { break ask; }
                a = desk.bell.wait(a).unwrap_or_else(|e| e.into_inner());
            }
        };
        let placed = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| placer.place(&View::new(&ask.cam), &assets, &ask.tiles, ask.pace)));
        *lock(&desk.answer) = Some(placed.unwrap_or_else(|_| { crate::log("placing names broke"); placer = Placer::default(); Vec::new() }));
    }
}
