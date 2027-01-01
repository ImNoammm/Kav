// A vector tile (Mapbox Vector Tile 2) as features with their properties. Owns all it has, so it can cross threads.
//
// The bytes come from a file or the network and may be anything. What can't be read as a tile is an error; a feature that makes no
// sense is left out and the rest stays. No size in the bytes is believed before it is checked against the bytes that are there.
use std::sync::Arc;

#[derive(Clone, Debug, PartialEq)]
pub enum Value { Null, Bool(bool), Num(f64), Str(Arc<str>) }

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum GeomType { Point, Line, Polygon }

#[derive(Clone, Debug)]
pub struct Feature {
    pub kind: GeomType,
    // In tile units (4096 to a side, whatever the layer's extent). Points: one part each. Lines: two points or more, none twice in
    // a row. Polygons: an outer ring, its holes after it, then the next outer ring; outer rings have a positive area with y down,
    // no ring repeats its first point, and points in the middle of a straight side are left out.
    pub parts: Vec<Vec<[i32; 2]>>,
    // Into the layer's keys and values; both are always there.
    pub tags: Vec<(u32, u32)>,
    pub id: u64,
}

#[derive(Clone, Debug, Default)]
pub struct Layer { pub name: String, pub keys: Vec<Arc<str>>, pub values: Vec<Value>, pub features: Vec<Feature> }

#[derive(Clone, Debug, Default)]
pub struct Tile { pub layers: Vec<Layer> }

impl Layer {
    pub fn get(&self, f: &Feature, key: &str) -> Option<&Value> {
        f.tags.iter().find(|(k, _)| self.keys.get(*k as usize).is_some_and(|k| &**k == key)).and_then(|(_, v)| self.values.get(*v as usize))
    }
}

impl Tile {
    pub fn layer(&self, name: &str) -> Option<&Layer> { self.layers.iter().find(|l| l.name == name) }
}

// Points lie at most this far from the tile's corner (64 tiles), so no sum or product of theirs overflows further on.
const FAR: i64 = 1 << 18;
// What one tile may take in memory. The largest of Israel takes about a thirtieth of it.
const ROOM: usize = 64 << 20;

pub fn decode(data: &[u8]) -> Result<Tile, String> {
    let mut tile = Tile::default();
    let mut room = Room(ROOM);
    let mut all = Reader(data);
    while let Some((n, field)) = all.field()? {
        if let (3, Field::Bytes(b)) = (n, field) { tile.layers.push(layer(b, &mut room)?); }
    }
    Ok(tile)
}

fn layer(data: &[u8], room: &mut Room) -> Result<Layer, String> {
    // First what is in it and how much, as a name or the extent may come after the features.
    let (mut name, mut extent, mut features, mut keys, mut values) = (String::new(), 4096, 0, 0, 0);
    let mut all = Reader(data);
    while let Some((n, field)) = all.field()? {
        match (n, field) {
            (1, Field::Bytes(b)) => name = String::from_utf8_lossy(b).into_owned(),
            (2, Field::Bytes(_)) => features += 1,
            (3, Field::Bytes(_)) => keys += 1,
            (4, Field::Bytes(_)) => values += 1,
            (5, Field::Num(e)) => extent = e,
            _ => {}
        }
    }
    if extent == 0 || extent > 1 << 20 { return Err(format!("layer {name} has an extent of {extent}")); }
    room.take(features * size_of::<Feature>() + keys * size_of::<Arc<str>>() + values * size_of::<Value>())?;
    let mut l = Layer { name, keys: Vec::with_capacity(keys), values: Vec::with_capacity(values), features: Vec::with_capacity(features) };
    let mut all = Reader(data);
    while let Some((n, field)) = all.field()? {
        match (n, field) {
            (2, Field::Bytes(b)) => if let Some(f) = feature(b, extent as i64, keys, values, room)? { l.features.push(f); },
            (3, Field::Bytes(b)) => l.keys.push(text(b, room)?),
            (4, Field::Bytes(b)) => l.values.push(value(b, room)?),
            _ => {}
        }
    }
    Ok(l)
}

fn text(b: &[u8], room: &mut Room) -> Result<Arc<str>, String> {
    // What isn't UTF-8 may grow to three times its size.
    room.take(b.len() * 3 + 16)?;
    Ok(String::from_utf8_lossy(b).as_ref().into())
}

fn value(data: &[u8], room: &mut Room) -> Result<Value, String> {
    let mut v = Value::Null;
    let mut all = Reader(data);
    while let Some(field) = all.field()? {
        v = match field {
            (1, Field::Bytes(b)) => Value::Str(text(b, room)?),
            (2, Field::Four(n)) => Value::Num(f32::from_bits(n) as f64),
            (3, Field::Eight(n)) => Value::Num(f64::from_bits(n)),
            (4, Field::Num(n)) => Value::Num(n as i64 as f64),
            (5, Field::Num(n)) => Value::Num(n as f64),
            (6, Field::Num(n)) => Value::Num(zigzag(n) as f64),
            (7, Field::Num(n)) => Value::Bool(n != 0),
            _ => v,
        };
    }
    Ok(v)
}

fn feature(data: &[u8], extent: i64, keys: usize, values: usize, room: &mut Room) -> Result<Option<Feature>, String> {
    let (mut id, mut kind, mut tags, mut shape) = (0, 0, &[][..], &[][..]);
    let mut all = Reader(data);
    while let Some((n, field)) = all.field()? {
        match (n, field) {
            (1, Field::Num(n)) => id = n,
            (2, Field::Bytes(b)) => tags = b,
            (3, Field::Num(n)) => kind = n,
            (4, Field::Bytes(b)) => shape = b,
            _ => {}
        }
    }
    let kind = match kind { 1 => GeomType::Point, 2 => GeomType::Line, 3 => GeomType::Polygon, _ => return Ok(None) };
    let parts = parts(Reader(shape), kind, extent, room)?;
    if parts.is_empty() { return Ok(None); }
    let mut pairs = Vec::new();
    let mut r = Reader(tags);
    // Every number ends in a byte under 128, so that many are there.
    let n = tags.iter().filter(|b| **b < 128).count() / 2;
    room.take(n * 8)?;
    pairs.reserve_exact(n);
    while let (Some(k), Some(v)) = (r.varint(), r.varint()) {
        if k < keys as u64 && v < values as u64 { pairs.push((k as u32, v as u32)); }
    }
    Ok(Some(Feature { kind, parts, tags: pairs, id }))
}

// A feature's shape, cleaned. Commands that make no sense end it there: what came before them stays.
fn parts(mut r: Reader, kind: GeomType, extent: i64, room: &mut Room) -> Result<Vec<Vec<[i32; 2]>>, String> {
    let mut out: Vec<Vec<[i32; 2]>> = Vec::new();
    let mut now: Vec<[i32; 2]> = Vec::new();
    let (mut x, mut y, mut start) = (0i64, 0i64, None);
    // The first ring says which way round the outer ones go: version 1 of the format left it open.
    let mut outer = 0i64;
    while let Some(command) = r.varint() {
        let (what, n) = (command & 7, (command >> 3) as usize);
        // A closed ring needs no closing point, and a ring ends with the next one's start as well.
        if what == 7 { continue; }
        // Two numbers a point, a byte each at least.
        if !(what == 1 || what == 2) || n > r.0.len() / 2 { break; }
        // A list's own size, its header in the heap and its points.
        room.take(n * if kind == GeomType::Point { 48 } else { 8 } + 40)?;
        if what == 2 && now.is_empty() {
            // Lines go on from a point.
            let Some(p) = start.take() else { break };
            now.reserve_exact(n + 1);
            now.push(p);
        }
        for _ in 0..n {
            let (Some(dx), Some(dy)) = (r.varint(), r.varint()) else { break };
            x = x.saturating_add(zigzag(dx)).clamp(-FAR << 8, FAR << 8);
            y = y.saturating_add(zigzag(dy)).clamp(-FAR << 8, FAR << 8);
            let p = if extent == 4096 { [x, y] } else { [x * 4096 / extent, y * 4096 / extent] }.map(|v| v.clamp(-FAR, FAR) as i32);
            match (what, kind) {
                (1, GeomType::Point) => { if out.is_empty() { out.reserve_exact(n); } out.push(vec![p]); }
                (1, _) => { finish(std::mem::take(&mut now), kind, &mut outer, &mut out); start = Some(p); }
                (_, GeomType::Point) => {}
                (_, GeomType::Line) => if now.last() != Some(&p) { now.push(p); },
                (_, GeomType::Polygon) => corner(&mut now, p),
            }
        }
    }
    finish(now, kind, &mut outer, &mut out);
    Ok(out)
}

// The next corner of a ring. A corner that turned out to lie on a straight side goes, and so does a spike's end.
fn corner(ring: &mut Vec<[i32; 2]>, p: [i32; 2]) {
    while let [.., a, b] = ring[..] {
        if cross(a, b, p) != 0 { break; }
        ring.pop();
    }
    if ring.last() != Some(&p) { ring.push(p); }
}

// How far c lies to the side of the line from a to b: 0 when it is on it.
fn cross(a: [i32; 2], b: [i32; 2], c: [i32; 2]) -> i64 {
    let d = |p: [i32; 2]| (p[0] as i64 - a[0] as i64, p[1] as i64 - a[1] as i64);
    let ((bx, by), (cx, cy)) = (d(b), d(c));
    bx * cy - by * cx
}

fn finish(mut part: Vec<[i32; 2]>, kind: GeomType, outer: &mut i64, out: &mut Vec<Vec<[i32; 2]>>) {
    if out.is_empty() { out.reserve_exact(1); }
    if kind == GeomType::Line && part.len() >= 2 { out.push(part); return; }
    if kind != GeomType::Polygon { return; }
    // Where the ring meets its own start the same rules hold: no closing point, no corner on a straight side.
    let mut from = 0;
    loop {
        let [a, b, .., y, z] = part[from..] else { break };
        if a == z || cross(y, z, a) == 0 { part.pop(); } else if cross(z, a, b) == 0 { from += 1; } else { break; }
    }
    part.drain(..from);
    if part.len() < 3 { return; }
    let area = area(&part);
    if area == 0 { return; }
    if *outer == 0 { *outer = area.signum(); }
    if *outer < 0 { part.reverse(); }
    out.push(part);
}

// Twice a ring's area: over 0 when it goes round to the right on a screen, as an outer ring does.
pub fn area(ring: &[[i32; 2]]) -> i64 {
    let Some(last) = ring.last() else { return 0 };
    let mut a = *last;
    let mut sum = 0i64;
    for b in ring {
        sum += a[0] as i64 * b[1] as i64 - b[0] as i64 * a[1] as i64;
        a = *b;
    }
    sum
}

struct Room(usize);

impl Room {
    fn take(&mut self, bytes: usize) -> Result<(), String> {
        self.0 = self.0.checked_sub(bytes).ok_or("a tile too large to hold")?;
        Ok(())
    }
}

fn zigzag(n: u64) -> i64 { (n >> 1) as i64 ^ -((n & 1) as i64) }

// Protocol Buffers, as much as a tile needs.
struct Reader<'a>(&'a [u8]);

enum Field<'a> { Num(u64), Eight(u64), Four(u32), Bytes(&'a [u8]) }

impl<'a> Reader<'a> {
    #[inline]
    fn varint(&mut self) -> Option<u64> {
        let (first, rest) = self.0.split_first()?;
        if *first < 128 { self.0 = rest; return Some(*first as u64); }
        let mut n = 0u64;
        for (i, b) in self.0.iter().enumerate().take(10) {
            n |= ((b & 127) as u64) << (7 * i);
            if *b < 128 { self.0 = &self.0[i + 1..]; return Some(n); }
        }
        None
    }

    fn bytes(&mut self, n: u64) -> Option<&'a [u8]> {
        let (a, b) = self.0.split_at_checked(usize::try_from(n).ok()?)?;
        self.0 = b;
        Some(a)
    }

    // The next field, or None at the end.
    fn field(&mut self) -> Result<Option<(u64, Field<'a>)>, String> {
        if self.0.is_empty() { return Ok(None); }
        let mut read = || {
            let head = self.varint()?;
            let field = match head & 7 {
                0 => Field::Num(self.varint()?),
                1 => Field::Eight(u64::from_le_bytes(self.bytes(8)?.try_into().ok()?)),
                2 => { let n = self.varint()?; Field::Bytes(self.bytes(n)?) }
                5 => Field::Four(u32::from_le_bytes(self.bytes(4)?.try_into().ok()?)),
                _ => return None,
            };
            Some((head >> 3, field))
        };
        read().map(Some).ok_or_else(|| "not a vector tile, or cut short".into())
    }
}
