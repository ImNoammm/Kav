// The map's archive (PMTiles 3): one file, its directories read as they are needed. This is the format alone: what to read next and
// what the bytes mean. The bytes come from a file here and over the network in archive/online.rs.
//
// Every number in the file is checked before it is used, so a file cut short or changed gives errors and never a crash.
use crate::archive::{gunzip, read_at};
use crate::types::TileId;
use std::fs::File;
use std::io;
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};

pub trait Archive: Send + Sync {
    // A tile's bytes, inflated; None when the archive has none there. An error is not "none": ask again later. InvalidData means the
    // bytes themselves are broken, and InvalidInput that the archive has no such level.
    fn tile(&self, id: TileId) -> io::Result<Option<Vec<u8>>>;
    // Its lowest and highest level. Over the network they may change once, when its beginning has come.
    fn zooms(&self) -> (u8, u8);
    // Every tile that is needed now, the most needed first, those being made included. Over the network they are fetched together
    // ahead of tile(), and who waits in tile() for one that is no longer in the list is sent away with an error. Never waits.
    fn want(&self, _ids: &[TileId]) {}
}

pub struct PmTiles { file: File, index: Mutex<Index> }

impl PmTiles {
    pub fn open(path: &Path) -> io::Result<PmTiles> {
        let file = File::open(path)?;
        let mut index = Index::default();
        // The header and the first directory.
        while let Some(at) = index.beginning() { index.put(at, Part::read(index.header, &read_at(&file, at)?)?); }
        Ok(PmTiles { file, index: Mutex::new(index) })
    }

    pub fn header(&self) -> Header { lock(&self.index).header.unwrap_or_default() }

    // Where a tile's bytes are.
    pub fn find(&self, id: TileId) -> io::Result<Option<Piece>> {
        loop {
            let place = lock(&self.index).place(id)?;
            let at = match place { Place::Nowhere => return Ok(None), Place::Tile(at) => return Ok(Some(at)), Place::Ask(at) => at };
            let part = Part::read(Some(self.header()), &read_at(&self.file, at)?)?;
            lock(&self.index).put(at, part);
        }
    }

    // A tile as it lies in the file.
    pub fn zipped(&self, id: TileId) -> io::Result<Option<Vec<u8>>> {
        let Some(at) = self.find(id)? else { return Ok(None) };
        let bytes = read_at(&self.file, at)?;
        if bytes.len() < at.len as usize { return Err(broken("the file ends before the tile does")); }
        Ok(Some(bytes))
    }
}

impl Archive for PmTiles {
    fn tile(&self, id: TileId) -> io::Result<Option<Vec<u8>>> {
        let Some(bytes) = self.zipped(id)? else { return Ok(None) };
        Ok(Some(if self.header().zipped { gunzip(&bytes, TILE)? } else { bytes }))
    }

    fn zooms(&self) -> (u8, u8) { let h = self.header(); (h.low, h.high) }
}

// Nothing done under these locks can leave half a change behind, so one that broke off is no reason to stop.
pub(crate) fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

pub(crate) fn broken(why: impl Into<String>) -> io::Error { io::Error::new(io::ErrorKind::InvalidData, why.into()) }

// The most one tile or one directory may be, inflated. Israel's largest tile is 0.5 MB and its largest directory 24 KB.
pub(crate) const TILE: usize = 16 << 20;
const DIRECTORY: usize = 1 << 20;
// The format promises the header and the first directory within these.
const BEGINNING: u32 = 16_384;
// The directories kept, in entries of 24 bytes: about 1 MB. Each covers a part of the country, so a rider needs one or two.
const KEPT: usize = 40_000;
// Directories within directories, at most.
const DEEP: usize = 4;

// Some bytes of the archive.
#[derive(Copy, Clone, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct Piece { pub at: u64, pub len: u32 }

impl Piece {
    pub fn end(&self) -> u64 { self.at.saturating_add(self.len as u64) }
}

#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct Header {
    pub root: (u64, u64),
    pub leaves: (u64, u64),
    pub tiles: (u64, u64),
    pub low: u8,
    pub high: u8,
    // West, south, east and north, in degrees.
    pub bounds: [f64; 4],
    pub addressed: u64,
    zipped_directories: bool,
    pub zipped: bool,
}

impl Header {
    fn parse(b: &[u8]) -> io::Result<Header> {
        let Some(b) = b.first_chunk::<127>() else { return Err(broken("shorter than an archive's header")) };
        if &b[..7] != b"PMTiles" || b[7] != 3 { return Err(broken("not a PMTiles 3 archive")); }
        let long = |i: usize| u64::from_le_bytes(std::array::from_fn(|k| b[i + k]));
        let degrees = |i: usize| i32::from_le_bytes(std::array::from_fn(|k| b[i + k])) as f64 / 1e7;
        let zipped = |i: usize| match b[i] { 0 | 1 => Ok(false), 2 => Ok(true), n => Err(broken(format!("compressed in a way this can't read ({n})"))) };
        if b[99] > 1 { return Err(broken(format!("its tiles are not vector tiles ({})", b[99]))); }
        let (low, high) = (b[100], b[101]);
        if low > high || high > 30 { return Err(broken(format!("levels {low} to {high}"))); }
        Ok(Header {
            root: (long(8), long(16)), leaves: (long(40), long(48)), tiles: (long(56), long(64)), low, high,
            bounds: [degrees(102), degrees(106), degrees(110), degrees(114)], addressed: long(72), zipped_directories: zipped(97)?, zipped: zipped(98)?,
        })
    }
}

#[derive(Copy, Clone, Debug, PartialEq)]
pub(crate) struct Entry { id: u64, at: u64, len: u32, run: u32 }

// Entries in order of their tiles' numbers. One with no run points to another directory.
fn directory(b: &[u8]) -> io::Result<Vec<Entry>> {
    let mut b = b;
    let mut next = || {
        let mut n = 0u64;
        for i in 0..10 {
            let (first, rest) = b.split_first().ok_or_else(|| broken("a directory cut short"))?;
            b = rest;
            n |= ((first & 127) as u64) << (7 * i);
            if *first < 128 { return Ok(n); }
        }
        Err(broken("a number too long in a directory"))
    };
    let n = next()? as usize;
    // Four numbers an entry, a byte each at least.
    if n > DIRECTORY / 4 { return Err(broken("a directory too long")); }
    let mut out = Vec::new();
    let mut id = 0u64;
    for i in 0..n {
        let step = next()?;
        if i > 0 && step == 0 { return Err(broken("a directory out of order")); }
        id = id.checked_add(step).ok_or_else(|| broken("a directory's tile number too high"))?;
        out.push(Entry { id, at: 0, len: 0, run: 0 });
    }
    for e in &mut out { e.run = u32::try_from(next()?).map_err(|_| broken("a run too long"))?; }
    for e in &mut out { e.len = u32::try_from(next()?).map_err(|_| broken("a tile too long"))?; }
    let mut end = 0u64;
    for (i, e) in out.iter_mut().enumerate() {
        // 0: right after the one before.
        let at = match next()? { 0 if i > 0 => Some(end), 0 => None, at => Some(at - 1) };
        e.at = at.ok_or_else(|| broken("a directory's first entry is nowhere"))?;
        end = e.at.checked_add(e.len as u64).ok_or_else(|| broken("a tile past the end of all"))?;
    }
    out.shrink_to_fit();
    Ok(out)
}

pub(crate) enum Place { Nowhere, Tile(Piece), Ask(Piece) }

// A piece the index asked for, read. Apart from putting it in, so that nobody waits for the index meanwhile.
pub(crate) enum Part { Beginning(Header, Option<Vec<Entry>>), Directory(Vec<Entry>) }

impl Part {
    // header: the index's own, none before the beginning came.
    pub fn read(header: Option<Header>, bytes: &[u8]) -> io::Result<Part> {
        if let Some(h) = header { return Ok(Part::Directory(open(&h, bytes)?)); }
        let h = Header::parse(bytes)?;
        if h.root.1 > DIRECTORY as u64 || h.root.1 == 0 { return Err(broken("a first directory of a size that can't be")); }
        // The first directory is most often within the same piece.
        let inside = usize::try_from(h.root.0).ok().and_then(|a| bytes.get(a..a.checked_add(h.root.1 as usize)?));
        Ok(Part::Beginning(h, inside.map(|b| open(&h, b)).transpose()?))
    }
}

// What is known of an archive so far. It reads nothing itself: it says which piece it needs next (Ask) and is given it (put).
#[derive(Default)]
pub(crate) struct Index {
    pub header: Option<Header>,
    root: Option<Vec<Entry>>,
    // The other directories by their place, the last used at the end.
    leaves: Vec<(Piece, Arc<[Entry]>)>,
}

impl Index {
    // The piece of the beginning that is still missing.
    pub fn beginning(&self) -> Option<Piece> {
        match self.header {
            None => Some(Piece { at: 0, len: BEGINNING }),
            // Part::read has seen that it fits.
            Some(h) => self.root.is_none().then_some(Piece { at: h.root.0, len: h.root.1 as u32 }),
        }
    }

    pub fn place(&mut self, id: TileId) -> io::Result<Place> {
        if let Some(at) = self.beginning() { return Ok(Place::Ask(at)); }
        let (Some(h), Some(root)) = (self.header, &self.root) else { return Ok(Place::Nowhere) };
        if id.z < h.low || id.z > h.high {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, format!("level {} is not in the archive ({} to {})", id.z, h.low, h.high)));
        }
        let Some(number) = number(id) else { return Ok(Place::Nowhere) };
        let mut found = find(root, number);
        for _ in 0..DEEP {
            let Some(e) = found else { return Ok(Place::Nowhere) };
            let (start, size) = if e.run > 0 { h.tiles } else { h.leaves };
            if e.at.checked_add(e.len as u64).is_none_or(|end| end > size) || e.len == 0 { return Err(broken("a directory points past the archive's end")); }
            let at = Piece { at: start.checked_add(e.at).ok_or_else(|| broken("a place past the end of all"))?, len: e.len };
            if e.run > 0 {
                return if e.len as usize > TILE { Err(broken("a tile too long")) } else { Ok(Place::Tile(at)) };
            }
            let Some(i) = self.leaves.iter().position(|(p, _)| *p == at) else {
                return if e.len as usize > DIRECTORY { Err(broken("a directory too long")) } else { Ok(Place::Ask(at)) };
            };
            let leaf = self.leaves.remove(i);
            found = find(&leaf.1, number);
            self.leaves.push(leaf);
        }
        Err(broken("directories within directories without end"))
    }

    pub fn put(&mut self, at: Piece, part: Part) {
        match part {
            Part::Beginning(h, root) => { self.header = Some(h); self.root = root; }
            Part::Directory(entries) if self.root.is_none() => self.root = Some(entries),
            Part::Directory(entries) => {
                self.leaves.retain(|(p, _)| *p != at);
                self.leaves.push((at, entries.into()));
                while self.leaves.len() > DEEP && self.leaves.iter().map(|(_, l)| l.len()).sum::<usize>() > KEPT { self.leaves.remove(0); }
            }
        }
    }
}

fn open(h: &Header, bytes: &[u8]) -> io::Result<Vec<Entry>> {
    if h.zipped_directories { directory(&gunzip(bytes, DIRECTORY)?) } else { directory(bytes) }
}

fn find(entries: &[Entry], number: u64) -> Option<Entry> {
    let e = *entries.get(entries.partition_point(|e| e.id <= number).checked_sub(1)?)?;
    (e.run == 0 || number - e.id < e.run as u64).then_some(e)
}

// A tile's number: all the levels above it, then its place along a Hilbert curve, so neighbours are near each other in the file.
pub fn number(id: TileId) -> Option<u64> {
    let TileId { z, mut x, mut y } = id;
    if z > 30 || x >> z > 0 || y >> z > 0 { return None; }
    let mut n = ((1u64 << (2 * z)) - 1) / 3;
    for k in (0..z).rev() {
        let s = 1u32 << k;
        let (right, down) = (x & s > 0, y & s > 0);
        n += (1u64 << (2 * k)) * ((3 * right as u64) ^ down as u64);
        // Only the bits below count from here on.
        x &= s - 1;
        y &= s - 1;
        if !down {
            if right { x = s - 1 - x; y = s - 1 - y; }
            std::mem::swap(&mut x, &mut y);
        }
    }
    Some(n)
}
