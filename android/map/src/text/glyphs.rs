// The map's letters: Kav's own glyph files (assets/map/fonts/{font}/{range}.pbf), the ones MapLibre reads, so names look
// as they do today. A file has 256 letters, each a distance field at 24 px: how far a pixel is from the letter's edge.

use super::lock;
use std::collections::HashMap;
use std::sync::{Arc, Mutex};

// A letter's em in its file's pixels; everything a letter measures is in these.
pub const EM: f32 = 24.0;
// The room around a letter in its field.
pub const ROOM: i32 = 3;

// Reads one of the app's map files (assets/map), or one of a folder in tests.
pub type Read = Arc<dyn Fn(&str) -> Option<Vec<u8>> + Send + Sync>;

#[derive(Clone, Debug)]
pub struct Glyph {
    // The letter's own size, without the room around it.
    pub w: u16,
    pub h: u16,
    pub left: i16,
    pub top: i16,
    pub advance: f32,
    // (w + 2 ROOM) x (h + 2 ROOM) bytes, 192 at the edge, 32 a pixel; empty for a space.
    pub field: Arc<[u8]>,
}

pub type FontId = u8;

// A letter of a font, in the atlas and in a shaped name.
#[derive(Copy, Clone, PartialEq, Eq, Hash, Debug)]
pub struct GlyphId {
    pub font: FontId,
    pub ch: char,
}

type Range = Arc<HashMap<char, Glyph>>;

// The glyph files read so far, shared by every thread that shapes names.
pub struct Letters {
    read: Read,
    // The style's address of them, with {fontstack} and {range} in it.
    from: Arc<str>,
    names: Mutex<Vec<Arc<str>>>,
    ranges: Mutex<HashMap<(FontId, u32), Range>>,
}

impl Letters {
    pub fn new(read: Read, from: Arc<str>) -> Self {
        // The first is what a letter its own font lacks is taken from (the italic has no Hebrew marks or Arabic).
        Letters { read, from, names: Mutex::new(vec!["NotoRegular".into()]), ranges: Mutex::default() }
    }

    pub fn font(&self, name: &str) -> FontId {
        let mut names = lock(&self.names);
        let at = names.iter().position(|n| &**n == name).unwrap_or_else(|| {
            names.push(name.into());
            names.len() - 1
        });
        at.min(FontId::MAX as usize) as FontId
    }

    // None for a letter its font lacks: it isn't shown, as in MapLibre. Kav's italic has no Hebrew and no Arabic, so in those languages
    // seas and streams have no name (to give them one: look in font 0, the regular, as well).
    pub fn glyph(&self, font: FontId, ch: char) -> Option<(GlyphId, Glyph)> {
        self.range(font, ch as u32 / 256).get(&ch).map(|g| (GlyphId { font, ch }, g.clone()))
    }

    fn range(&self, font: FontId, range: u32) -> Range {
        if let Some(r) = lock(&self.ranges).get(&(font, range)) {
            return r.clone();
        }
        let name = lock(&self.names).get(font as usize).cloned().unwrap_or_default();
        // Read outside the lock: another thread may read the same file meanwhile, which costs little.
        let name = if self.from.starts_with("http") { name.replace(' ', "%20").into() } else { name };
        let file = self.from.replace("{fontstack}", &name).replace("{range}", &format!("{}-{}", range * 256, range * 256 + 255));
        let r: Range = Arc::new((self.read)(&file).and_then(|b| read(&b)).unwrap_or_default());
        lock(&self.ranges).entry((font, range)).or_insert(r).clone()
    }
}

// A protobuf message's fields: number, and the value of a varint or the bytes of a length-delimited one.
struct Fields<'a>(&'a [u8]);

enum Field<'a> {
    Int(u64),
    Bytes(&'a [u8]),
}

impl<'a> Fields<'a> {
    fn varint(&mut self) -> Option<u64> {
        let mut v = 0u64;
        for i in 0..10 {
            let (&b, rest) = self.0.split_first()?;
            self.0 = rest;
            v |= ((b & 0x7f) as u64) << (7 * i);
            if b < 0x80 {
                return Some(v);
            }
        }
        None
    }

    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        if n > self.0.len() {
            return None;
        }
        let (a, b) = self.0.split_at(n);
        self.0 = b;
        Some(a)
    }
}

impl<'a> Iterator for Fields<'a> {
    type Item = (u32, Field<'a>);

    fn next(&mut self) -> Option<Self::Item> {
        let key = self.varint()?;
        let value = match key & 7 {
            0 => Field::Int(self.varint()?),
            1 => Field::Bytes(self.take(8)?),
            2 => {
                let n = self.varint()? as usize;
                Field::Bytes(self.take(n)?)
            }
            5 => Field::Bytes(self.take(4)?),
            _ => return None,
        };
        Some(((key >> 3) as u32, value))
    }
}

fn zigzag(v: u64) -> i16 {
    ((v >> 1) as i64 ^ -((v & 1) as i64)) as i16
}

fn read(file: &[u8]) -> Option<HashMap<char, Glyph>> {
    let mut out = HashMap::new();
    let stack = Fields(file).find_map(|(n, f)| match f {
        Field::Bytes(b) if n == 1 => Some(b),
        _ => None,
    })?;
    for (n, f) in Fields(stack) {
        let Field::Bytes(b) = f else { continue };
        if n != 3 {
            continue;
        }
        let mut id = 0;
        let mut g = Glyph { w: 0, h: 0, left: 0, top: 0, advance: 0.0, field: Arc::new([]) };
        for (n, f) in Fields(b) {
            match (n, f) {
                (1, Field::Int(v)) => id = v as u32,
                (2, Field::Bytes(b)) => g.field = b.into(),
                (3, Field::Int(v)) => g.w = v as u16,
                (4, Field::Int(v)) => g.h = v as u16,
                (5, Field::Int(v)) => g.left = zigzag(v),
                (6, Field::Int(v)) => g.top = zigzag(v),
                (7, Field::Int(v)) => g.advance = v as f32,
                _ => {}
            }
        }
        let size = (g.w as usize + 2 * ROOM as usize) * (g.h as usize + 2 * ROOM as usize);
        // A letter larger than any Kav has is a broken file.
        if g.w > 200 || g.h > 200 || g.w == 0 || g.h == 0 || g.field.len() != size {
            g.field = Arc::new([]);
        }
        if let Some(ch) = char::from_u32(id) {
            out.insert(ch, g);
        }
    }
    Some(out)
}
