// The app's pictures (stops' marks, vehicles, the pin) on one sheet, so all marks of a group are one draw.
use std::collections::{HashMap, HashSet};

pub struct Image { pub width: u32, pub height: u32, pub rgba: Vec<u8>, /* where on the sheet */ pub at: Option<[u32; 2]> }

pub struct Images {
    all: HashMap<String, Image>,
    pub side: u32, /* the largest sheet the GPU takes */ pub most: u32,
    // Rows of pictures: where one begins, how tall it is, how much of it is taken.
    shelves: Vec<[u32; 3]>,
    // Placed since the GPU was last told; whole: the sheet is another one.
    pub fresh: Vec<String>, pub whole: bool,
    // Some have no room; and the names there was none for at the last try on the largest sheet, with all others that were on the map.
    short: bool, tried: HashSet<String>,
}

const FIRST_SIDE: u32 = 512;

impl Images {
    pub fn new(most: u32) -> Images {
        Images { all: HashMap::new(), side: FIRST_SIDE, most, shelves: Vec::new(), fresh: Vec::new(), whole: true, short: false, tried: HashSet::new() }
    }

    // Its room is taken again when the sheet is full.
    pub fn drop(&mut self, name: &str) { self.all.remove(name); }
    pub fn get(&self, name: &str) -> Option<&Image> { self.all.get(name) }
    pub fn placed(&self) -> impl Iterator<Item = &Image> { self.all.values().filter(|i| i.at.is_some()) }

    // True when it changes one that marks may hold.
    pub fn put(&mut self, name: String, width: u32, height: u32, rgba: Vec<u8>) -> bool {
        if width == 0 || height == 0 || width.max(height) > self.most - 2 || rgba.len() as u64 != width as u64 * height as u64 * 4 { return false; }
        if self.all.get(&name).is_some_and(|i| i.at.is_some() && i.width == width && i.height == height && i.rgba == rgba) { return false; }
        let old = self.all.remove(&name).is_some();
        let at = self.room(width, height);
        self.all.insert(name.clone(), Image { width, height, rgba, at });
        if at.is_some() { self.fresh.push(name); } else { self.short = true; self.tried.clear(); }
        old
    }

    // used: the names the marks on the map have, asked only while some picture has no room. When it is one of those, all of them go on as
    // large a sheet as that takes; where the largest hasn't room for all, those on the map come first. True when the places changed.
    pub fn settle(&mut self, used: impl FnOnce() -> HashSet<String>) -> bool {
        if !self.short { return false; }
        let mut used = used();
        used.retain(|n| self.all.contains_key(n));
        if used.iter().all(|n| self.all[n].at.is_some()) || used == self.tried { return false; }
        self.fresh.clear();
        self.whole = true;
        let mut first = false;
        loop {
            self.shelves.clear();
            let mut names: Vec<_> = self.all.keys().cloned().collect();
            names.sort_by_key(|n| (first && !used.contains(n), std::cmp::Reverse(self.all[n].height), n.clone()));
            let mut fits = true;
            for n in names {
                let (w, h) = (self.all[&n].width, self.all[&n].height);
                let at = self.room(w, h);
                fits &= at.is_some();
                if let Some(i) = self.all.get_mut(&n) { i.at = at; }
            }
            // Room for as much again, or the next new picture would do all this over.
            let taken = self.shelves.last().map_or(0, |s| s[0] + s[1]);
            self.short = !fits;
            if fits && (taken * 2 <= self.side || self.side >= self.most) { break; }
            if self.side < self.most { self.side *= 2; } else if !std::mem::replace(&mut first, true) { continue; } else { break; }
        }
        self.tried = used;
        true
    }

    // A place with a clear pixel around it.
    fn room(&mut self, w: u32, h: u32) -> Option<[u32; 2]> {
        let (w, h) = (w + 2, h + 2);
        let side = self.side;
        if let Some(s) = self.shelves.iter_mut().filter(|s| s[1] >= h && s[1] <= h + h / 4 && s[2] + w <= side).min_by_key(|s| s[1]) {
            s[2] += w;
            return Some([s[2] - w + 1, s[0] + 1]);
        }
        let y = self.shelves.last().map_or(0, |s| s[0] + s[1]);
        (y + h <= side && w <= side).then(|| { self.shelves.push([y, h, w]); [1, y + 1] })
    }
}
