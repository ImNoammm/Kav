// What names are drawn with besides the style: the letters, the style's small pictures (its sprite) and the ones the app gives, and
// the road signs' places. From the app's assets/map or where the style says, each read when it's first asked for.
use super::glyphs::{Letters, Read};
use super::look::Rules;
use super::lock;
use crate::geo;
use crate::mvt::{Feature, GeomType, Layer, Value};
use crate::types::{TileId, EXTENT};
use std::collections::HashMap;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

// Premultiplied, density pixels to a dp.
pub struct Picture { pub w: u32, pub h: u32, pub density: f32, pub rgba: Vec<u8> }

struct Sign { x: f64, y: f64, road: Arc<str>, kind: Arc<str>, from: f64 }

pub struct Assets {
    read: Read,
    from: From,
    // The app's own pictures: they go along to another style.
    given: Mutex<Vec<(Arc<str>, Arc<Picture>)>>,
    pub letters: Letters,
    pictures: OnceLock<Mutex<HashMap<Arc<str>, Arc<Picture>>>>,
    signs: OnceLock<Vec<Sign>>,
    // Each different set of rules once, so a frame works out the size and colors of a kind of name once, not once a name.
    rules: Mutex<Vec<Arc<Rules>>>,
    // Goes up with each new picture.
    pub news: AtomicU32,
}

impl Assets {
    // read: a file of assets/map by its path there ("fonts/NotoRegular/0-255.pbf"), of the phone by its whole path, or over the network by its address.
    pub fn new(read: Read) -> Arc<Assets> { Assets::with(read, From::of(&serde_json::Value::Null), Vec::new()) }

    // Those of a style that keeps its letters or pictures elsewhere (its JSON's rest); None when it's the same place.
    pub fn next(&self, rest: &serde_json::Value) -> Option<Arc<Assets>> {
        let from = From::of(rest);
        (from != self.from).then(|| Assets::with(self.read.clone(), from, lock(&self.given).clone()))
    }

    fn with(read: Read, from: From, given: Vec<(Arc<str>, Arc<Picture>)>) -> Arc<Assets> {
        Arc::new(Assets {
            letters: Letters::new(read.clone(), from.glyphs.clone()), read, from, given: Mutex::new(given), pictures: OnceLock::new(), signs: OnceLock::new(), rules: Mutex::default(), news: AtomicU32::new(0),
        })
    }

    fn pictures(&self) -> &Mutex<HashMap<Arc<str>, Arc<Picture>>> {
        self.pictures.get_or_init(|| {
            let mut all = sprite(&self.read, &self.from.sprite).unwrap_or_default();
            all.extend(lock(&self.given).iter().cloned());
            Mutex::new(all)
        })
    }

    // A picture of the app's (a road sign's plate), its colors premultiplied.
    pub fn image(&self, name: &str, w: u32, h: u32, density: f32, rgba: Vec<u8>) {
        if w == 0 || h == 0 || w > 512 || h > 512 || rgba.len() != w as usize * h as usize * 4 || !(density > 0.0) { return; }
        let (name, picture): (Arc<str>, _) = (name.into(), Arc::new(Picture { w, h, density, rgba }));
        lock(self.pictures()).insert(name.clone(), picture.clone());
        let mut given = lock(&self.given);
        given.retain(|(n, _)| *n != name);
        given.push((name, picture));
        drop(given);
        self.news.fetch_add(1, Ordering::Relaxed);
    }

    pub fn picture(&self, name: &str) -> Option<Arc<Picture>> { lock(self.pictures()).get(name).cloned() }

    pub fn rules(&self, r: Rules) -> Arc<Rules> {
        let mut all = lock(&self.rules);
        if let Some(a) = all.iter().find(|a| ***a == r) { return a.clone(); }
        let r = Arc::new(r);
        all.push(r.clone());
        r
    }

    pub fn forget_rules(&self) { lock(&self.rules).clear(); }

    // The signs that stand in a tile, as a layer of it like any other: "ref", "kind" and "z", the zoom each shows from.
    pub fn signs(&self, id: TileId) -> Layer {
        let all = self.signs.get_or_init(|| (self.read)("shields.geojson").and_then(|b| signs(&b)).unwrap_or_default());
        let (x, y, side) = id.place();
        let mut out = Layer { keys: vec!["ref".into(), "kind".into(), "z".into()], ..Layer::default() };
        for s in all.iter().filter(|s| s.x >= x && s.y >= y && s.x < x + side && s.y < y + side) {
            let at = [((s.x - x) / side * EXTENT) as i32, ((s.y - y) / side * EXTENT) as i32];
            let n = out.values.len() as u32;
            out.values.extend([Value::Str(s.road.clone()), Value::Str(s.kind.clone()), Value::Num(s.from)]);
            out.features.push(Feature { kind: GeomType::Point, parts: vec![vec![at]], tags: vec![(0, n), (1, n + 1), (2, n + 2)], id: 0 });
        }
        out
    }
}

// Where a style keeps its letters and its sprite, as the reader takes it.
#[derive(Clone, PartialEq)]
struct From { glyphs: Arc<str>, sprite: Arc<str> }

impl From {
    fn of(rest: &serde_json::Value) -> From {
        let at = |key: &str, or: &str| -> Arc<str> {
            let s = rest[key].as_str().unwrap_or(or);
            s.strip_prefix("asset://map/").or(s.strip_prefix("file://")).unwrap_or(s).into()
        };
        From { glyphs: at("glyphs", "fonts/{fontstack}/{range}.pbf"), sprite: at("sprite", "sprites/black") }
    }
}

fn signs(file: &[u8]) -> Option<Vec<Sign>> {
    let json: serde_json::Value = serde_json::from_slice(file).ok()?;
    let one = |f: &serde_json::Value| {
        let (at, p) = (&f["geometry"]["coordinates"], &f["properties"]);
        Some(Sign { x: geo::x(at[0].as_f64()?), y: geo::y(at[1].as_f64()?), road: p["ref"].as_str()?.into(), kind: p["kind"].as_str()?.into(), from: p["z"].as_f64()? })
    };
    Some(json["features"].as_array()?.iter().filter_map(one).collect())
}

// The style's sprite: one picture and where in it each small one is.
fn sprite(read: &Read, at: &str) -> Option<HashMap<Arc<str>, Arc<Picture>>> {
    let json: serde_json::Value = serde_json::from_slice(&read(&format!("{at}@2x.json"))?).ok()?;
    let (w, h, all) = png(&read(&format!("{at}@2x.png"))?)?;
    let mut out = HashMap::new();
    for (name, at) in json.as_object()? {
        let n = |k: &str| at[k].as_u64().map(|v| v.min(1 << 16) as usize);
        let (Some(x), Some(y), Some(pw), Some(ph)) = (n("x"), n("y"), n("width"), n("height")) else { continue };
        if pw == 0 || ph == 0 || x + pw > w || y + ph > h { continue; }
        let rgba = (y..y + ph).flat_map(|row| all[(row * w + x) * 4..(row * w + x + pw) * 4].iter().copied()).collect();
        out.insert(name.as_str().into(), Arc::new(Picture { w: pw as u32, h: ph as u32, density: at["pixelRatio"].as_f64().unwrap_or(1.0) as f32, rgba }));
    }
    Some(out)
}

// A PNG of 8 bits a channel, in colors or with a palette and not interlaced, as sprites are: width, height, premultiplied RGBA.
fn png(file: &[u8]) -> Option<(usize, usize, Vec<u8>)> {
    let mut rest = file.strip_prefix(b"\x89PNG\r\n\x1a\n")?;
    let (mut w, mut h, mut kind) = (0usize, 0usize, 0u8);
    let (mut palette, mut clear, mut packed): (&[u8], &[u8], Vec<u8>) = (&[], &[], Vec::new());
    while rest.len() >= 12 {
        let n = u32::from_be_bytes(rest[..4].try_into().ok()?) as usize;
        let (name, body) = (&rest[4..8], rest.get(8..8usize.checked_add(n)?)?);
        match name {
            b"IHDR" if n == 13 => {
                w = u32::from_be_bytes(body[..4].try_into().ok()?) as usize;
                h = u32::from_be_bytes(body[4..8].try_into().ok()?) as usize;
                kind = body[9];
                if body[8] != 8 || body[12] != 0 { return None; }
            }
            b"PLTE" => palette = body,
            b"tRNS" => clear = body,
            b"IDAT" => packed.extend(body),
            _ => {}
        }
        rest = rest.get(n + 12..)?;
    }
    let each = match kind { 0 | 3 => 1, 2 => 3, 4 => 2, 6 => 4, _ => return None };
    if w == 0 || h == 0 || w > 4096 || h > 4096 { return None; }
    let long = w * each;
    let mut raw = vec![0; (long + 1) * h];
    std::io::Read::read_exact(&mut flate2::read::ZlibDecoder::new(&packed[..]), &mut raw).ok()?;
    let mut out = Vec::with_capacity(w * h * 4);
    let mut above = vec![0u8; long];
    for row in raw.chunks_mut(long + 1) {
        let (how, row) = row.split_first_mut()?;
        for i in 0..long {
            let (a, b, c) = if i >= each { (row[i - each] as i32, above[i] as i32, above[i - each] as i32) } else { (0, above[i] as i32, 0) };
            let guess = match how {
                1 => a, 2 => b, 3 => (a + b) / 2,
                4 => { let p = a + b - c; let d = [(p - a).abs(), (p - b).abs(), (p - c).abs()]; if d[0] <= d[1] && d[0] <= d[2] { a } else if d[1] <= d[2] { b } else { c } }
                _ => 0,
            };
            row[i] = row[i].wrapping_add(guess as u8);
        }
        for p in row.chunks(each) {
            let [r, g, b, a] = match kind {
                0 => [p[0], p[0], p[0], 255], 2 => [p[0], p[1], p[2], 255], 4 => [p[0], p[0], p[0], p[1]], 6 => [p[0], p[1], p[2], p[3]],
                _ => {
                    let c = palette.get(p[0] as usize * 3..p[0] as usize * 3 + 3).unwrap_or(&[0; 3]);
                    [c[0], c[1], c[2], *clear.get(p[0] as usize).unwrap_or(&255)]
                }
            };
            out.extend([r, g, b].map(|v| (v as u32 * a as u32 / 255) as u8));
            out.push(a);
        }
        above.copy_from_slice(row);
    }
    Some((w, h, out))
}
