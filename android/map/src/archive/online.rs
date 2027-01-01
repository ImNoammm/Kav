// The archive while its file isn't on the phone yet: the pieces that are looked at, fetched as they are needed.
//
// Tiles near each other on the map are mostly near each other in the file, so those wanted together come in few requests. What failed is
// asked again after a pause that grows with every failure, or at once when the network is back (again()).
use super::gunzip;
use crate::pmtiles::{broken, lock, Archive, Index, Part, Piece, Place, TILE};
use crate::types::TileId;
use std::collections::HashMap;
use std::io::{self, ErrorKind};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant};

// The network itself: Kotlin's, as it has the TLS, the rider's proxy and the address (over HTTP a request with "Range: bytes=at-last").
pub trait Fetch: Send + Sync {
    // The bytes of this piece, fewer only where the file ends. Waits for them, with a time limit of its own, on one of FETCHERS threads.
    // Anything else is an error: no connection, an answer other than 206 (a sign-in page of a Wi-Fi network answers 200), a longer one.
    // GitHub sends every request on to an address that holds for some minutes: keeping it saves a third to a half of the first look's time.
    // When it no longer answers 206, start again from Kav's own.
    fn get(&self, piece: Piece) -> io::Result<Vec<u8>>;
}

const FETCHERS: usize = 6;
// One request brings at most this much, and skips over at most this much that nobody asked for. A slow phone gets 100 KB a second.
const RUN: u64 = 256 << 10;
const GAP: u64 = 16 << 10;
// Tiles kept as they came, for another look of the map or the way back.
const KEPT: usize = 8 << 20;
// How much is fetched ahead of the workers.
const AHEAD: usize = 12 << 20;
const FIRST_PAUSE: Duration = Duration::from_secs(1);
const LONGEST_PAUSE: Duration = Duration::from_secs(30);
// Longer than any request may take: a worker isn't held by one that never ends.
const WAIT: Duration = Duration::from_secs(60);

pub struct Online { shared: Arc<Shared> }

struct Shared { fetch: Arc<dyn Fetch>, state: Mutex<State>, changed: Condvar }

#[derive(Default)]
struct State {
    index: Index,
    zooms: (u8, u8),
    // What the workers wait for in tile(), and the list of want() with how often it changed.
    asked: Vec<TileId>,
    wanted: Vec<TileId>,
    turn: u64,
    going: Vec<Piece>,
    here: HashMap<Piece, Here>,
    failed: HashMap<Piece, Failed>,
    clock: u64,
    closed: bool,
}

struct Here { bytes: Arc<[u8]>, used: u64 }

struct Failed { times: u32, until: Instant, why: String }

// parts: the pieces in it that are needed, one alone when it is a directory.
struct Request { run: Piece, parts: Vec<Piece>, directory: bool }

impl Online {
    // zooms: the levels it is known to have, for zooms() until its beginning has come.
    pub fn new(fetch: Arc<dyn Fetch>, zooms: (u8, u8)) -> Online {
        let shared = Arc::new(Shared { fetch, state: Mutex::new(State { zooms, ..State::default() }), changed: Condvar::new() });
        for i in 0..FETCHERS {
            let shared = shared.clone();
            let _ = std::thread::Builder::new().name(format!("kavmap-net-{i}")).spawn(move || fetcher(&shared));
        }
        Online { shared }
    }

    // The network is back: what failed is asked for again now.
    pub fn again(&self) {
        lock(&self.shared.state).failed.clear();
        self.shared.changed.notify_all();
    }

    fn piece(&self, id: TileId) -> io::Result<Option<(Piece, Arc<[u8]>)>> {
        let end = Instant::now() + WAIT;
        let mut s = lock(&self.shared.state);
        let turn = s.turn;
        s.asked.push(id);
        self.shared.changed.notify_all();
        let out = loop {
            let at = match s.index.place(id) {
                Err(e) => break Err(e),
                Ok(Place::Nowhere) => break Ok(None),
                Ok(Place::Tile(at)) => {
                    if let Some(h) = s.here.get(&at) { break Ok(Some((at, h.bytes.clone()))); }
                    at
                }
                Ok(Place::Ask(at)) => at,
            };
            let now = Instant::now();
            if let Some(f) = s.failed.get(&at).filter(|f| f.until > now) { break Err(io::Error::other(f.why.clone())); }
            if s.turn != turn && !s.wanted.iter().any(|w| *w == id || w.ancestors().any(|a| a == id)) { break Err(io::Error::new(ErrorKind::Interrupted, "no longer needed")); }
            if now >= end { break Err(ErrorKind::TimedOut.into()); }
            s = self.shared.changed.wait_timeout(s, end - now).unwrap_or_else(|e| e.into_inner()).0;
        };
        if let Some(i) = s.asked.iter().position(|a| *a == id) { s.asked.swap_remove(i); }
        out
    }
}

impl Archive for Online {
    fn tile(&self, id: TileId) -> io::Result<Option<Vec<u8>>> {
        let Some((at, bytes)) = self.piece(id)? else { return Ok(None) };
        if !lock(&self.shared.state).index.header.is_some_and(|h| h.zipped) { return Ok(Some(bytes.to_vec())); }
        gunzip(&bytes, TILE).map(Some).map_err(|e| {
            // It came broken, so it is fetched again, later.
            let mut s = lock(&self.shared.state);
            s.here.remove(&at);
            s.fail(at, &e);
            io::Error::other(e)
        })
    }

    fn zooms(&self) -> (u8, u8) {
        let s = lock(&self.shared.state);
        s.index.header.map_or(s.zooms, |h| (h.low, h.high))
    }

    fn want(&self, ids: &[TileId]) {
        let mut s = lock(&self.shared.state);
        if s.wanted == ids { return; }
        s.wanted.clear();
        s.wanted.extend_from_slice(ids);
        s.turn += 1;
        drop(s);
        self.shared.changed.notify_all();
    }
}

impl Drop for Online {
    fn drop(&mut self) {
        lock(&self.shared.state).closed = true;
        self.shared.changed.notify_all();
    }
}

impl State {
    // What to fetch next, or when to look again: never without a change, or when a pause ends.
    fn next(&mut self, now: Instant) -> Result<Request, Option<Instant>> {
        self.clock += 1;
        let mut missing = Vec::new();
        let mut until: Option<Instant> = None;
        let mut size = 0;
        let ids: Vec<TileId> = self.asked.iter().chain(&self.wanted).copied().collect();
        for (i, id) in ids.iter().enumerate() {
            let (at, tile) = match self.index.place(*id) { Ok(Place::Tile(at)) => (at, true), Ok(Place::Ask(at)) => (at, false), _ => continue };
            size += at.len as usize;
            if i >= self.asked.len() && size > AHEAD { break; }
            if let Some(h) = self.here.get_mut(&at) { h.used = self.clock; continue; }
            if self.going.contains(&at) { continue; }
            if let Some(f) = self.failed.get(&at).filter(|f| f.until > now) {
                until = Some(until.map_or(f.until, |u| u.min(f.until)));
                continue;
            }
            // A directory comes alone: it says where more of the tiles are.
            if !tile && missing.is_empty() { self.tidy(); return Ok(Request { run: at, parts: vec![at], directory: true }); }
            if tile { missing.push(at); }
        }
        self.tidy();
        let Some(first) = missing.first().copied() else { return Err(until) };
        missing.sort_unstable();
        missing.dedup();
        // From the most needed one to both sides, as far as the next ones are near and it doesn't grow too large.
        let mut from = missing.iter().position(|p| *p == first).unwrap_or(0);
        let (mut to, mut run) = (from, first);
        while let Some(p) = missing.get(to + 1).filter(|p| p.at <= run.end().saturating_add(GAP) && p.end().max(run.end()) - run.at <= RUN) {
            run.len = (p.end().max(run.end()) - run.at) as u32;
            to += 1;
        }
        while let Some(p) = from.checked_sub(1).and_then(|i| missing.get(i)).filter(|p| p.end().saturating_add(GAP) >= run.at && p.end().max(run.end()) - p.at <= RUN) {
            run = Piece { at: p.at, len: (p.end().max(run.end()) - p.at) as u32 };
            from -= 1;
        }
        Ok(Request { run, parts: missing[from..=to].to_vec(), directory: false })
    }

    // Lets go of what was used longest ago, never of what is needed now.
    fn tidy(&mut self) {
        let mut size: usize = self.here.values().map(|h| h.bytes.len()).sum();
        if size <= KEPT { return; }
        let mut old: Vec<(u64, Piece)> = self.here.iter().filter(|(_, h)| h.used < self.clock).map(|(p, h)| (h.used, *p)).collect();
        old.sort_unstable();
        for (_, p) in old {
            if size <= KEPT { break; }
            size -= self.here.remove(&p).map_or(0, |h| h.bytes.len());
        }
    }

    fn fail(&mut self, at: Piece, e: &io::Error) {
        if self.failed.len() > 4096 { self.failed.clear(); }
        let f = self.failed.entry(at).or_insert(Failed { times: 0, until: Instant::now(), why: String::new() });
        f.until = Instant::now() + (FIRST_PAUSE * (1 << f.times.min(10))).min(LONGEST_PAUSE);
        f.times += 1;
        f.why = e.to_string();
    }
}

fn fetcher(shared: &Shared) {
    let mut s = lock(&shared.state);
    loop {
        if s.closed { return; }
        let Request { run, parts, directory } = match s.next(Instant::now()) {
            Ok(r) => r,
            Err(until) => {
                s = match until {
                    None => shared.changed.wait(s).unwrap_or_else(|e| e.into_inner()),
                    Some(t) => shared.changed.wait_timeout(s, t.saturating_duration_since(Instant::now())).unwrap_or_else(|e| e.into_inner()).0,
                };
                continue;
            }
        };
        let header = s.index.header;
        s.going.extend(&parts);
        drop(s);
        let came = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| shared.fetch.get(run))).unwrap_or_else(|_| Err(broken("the network's side broke")));
        // The very beginning of a small archive is all of it, so fewer bytes are right there.
        let came = came.and_then(|b| if b.len() == run.len as usize || header.is_none() && b.len() < run.len as usize { Ok(b) } else {
            Err(broken(format!("{} bytes in place of {}", b.len(), run.len)))
        });
        let done = came.and_then(|b| Ok(if directory { (Some(Part::read(header, &b)?), Vec::new()) } else {
            (None, parts.iter().map(|p| { let i = (p.at - run.at) as usize; Arc::from(&b[i..i + p.len as usize]) }).collect())
        }));
        s = lock(&shared.state);
        s.going.retain(|p| !parts.contains(p));
        match done {
            Err(e) => for p in &parts { s.fail(*p, &e); },
            Ok((part, tiles)) => {
                for p in &parts { s.failed.remove(p); }
                if let Some(part) = part { s.index.put(run, part); }
                let used = s.clock;
                for (p, bytes) in parts.iter().zip(tiles) { s.here.insert(*p, Here { bytes, used }); }
            }
        }
        shared.changed.notify_all();
    }
}
