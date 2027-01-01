// Which features of a tile each style layer draws, and as what. A tile has thousands of features, but only a few dozen that differ
// in what the filters and the paint ask for: each of those is asked once, for all the layers, and the rest are counted in with it.
use super::expr::{Cx, Needs};
use super::table::NOTHING;
use super::{Kind, Style};
use crate::mvt;
use std::collections::HashMap;
use std::hash::{BuildHasherDefault, Hasher};

// One style layer's part of a tile. layer: in Style.layers; from: in Tile.layers.
#[derive(Clone, Debug, PartialEq)]
pub struct Pick { pub layer: usize, pub from: usize, pub features: Vec<Picked> }

// feature: in its layer's features. entry: in the style's table (fills and lines; NOTHING for the others). edge: the same for a
// fill's outline, NOTHING where it shouldn't have one.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct Picked { pub feature: u32, pub entry: u16, pub edge: u16 }

impl Style {
    // In the order they are painted: the layers of these kinds that a tile of zoom z has something for.
    pub fn pick(&self, tile: &mvt::Tile, z: u8, kinds: &[Kind]) -> Vec<Pick> {
        // The style zooms a tile is made for, as MapLibre counts them: its own level, and every one after the deepest.
        let (low, high) = (z as f32, if z >= self.deepest { f32::INFINITY } else { z as f32 + 1.0 });
        let mut out: Vec<Pick> = Vec::new();
        for (from, l) in tile.layers.iter().enumerate() {
            let layers: Vec<usize> = (0..self.layers.len()).filter(|&i| {
                let s = &self.layers[i];
                kinds.contains(&s.kind) && !s.hidden && s.source_layer == l.name && s.minzoom < high && s.maxzoom > low
            }).collect();
            if layers.is_empty() { continue; }
            let mut needs = Needs::default();
            for &i in &layers {
                if let Some(f) = &self.layers[i].filter { f.needs(&mut needs); }
                needs.id |= self.layers[i].asked.id;
                for k in &self.layers[i].asked.keys { if !needs.keys.contains(k) { needs.keys.push(k.clone()); } }
            }
            // The place in a row of answers of each of the tile's keys that matter.
            let mut places = vec![usize::MAX; l.keys.len()];
            for (at, k) in l.keys.iter().enumerate() { if let Some(n) = needs.keys.iter().position(|n| n == k) { places[at] = n; } }
            let first = out.len();
            out.extend(layers.iter().map(|&layer| Pick { layer, from, features: Vec::new() }));
            let mut known: HashMap<Vec<u32>, usize, BuildHasherDefault<Quick>> = HashMap::default();
            let mut classes: Vec<Vec<(usize, u16, u16)>> = Vec::new();
            let mut row = vec![0u32; needs.keys.len() + 3];
            for (n, f) in l.features.iter().enumerate() {
                row.fill(0);
                // The first of two tags with one key, as Layer::get reads it.
                for (k, v) in &f.tags { if let Some(p) = places.get(*k as usize).and_then(|p| row[..needs.keys.len()].get_mut(*p)) { if *p == 0 { *p = v.wrapping_add(1); } } }
                let end = needs.keys.len();
                row[end] = f.kind as u32;
                if needs.id { row[end + 1] = f.id as u32; row[end + 2] = (f.id >> 32) as u32; }
                let c = match known.get(&row) {
                    Some(&c) => c,
                    None => {
                        let cx = Cx { zoom: z as f32, feature: Some((l, f)) };
                        classes.push(layers.iter().enumerate().filter(|(_, &i)| self.layers[i].filter.as_ref().is_none_or(|e| e.holds(&cx)))
                            .map(|(at, &i)| { let (entry, edge) = self.entries(i, l, f); (first + at, entry, edge) }).collect());
                        known.insert(row.clone(), classes.len() - 1);
                        classes.len() - 1
                    }
                };
                for &(at, entry, edge) in &classes[c] { out[at].features.push(Picked { feature: n as u32, entry, edge }); }
            }
        }
        out.retain(|p| !p.features.is_empty());
        out.sort_by_key(|p| p.layer);
        out
    }

    fn entries(&self, layer: usize, l: &mvt::Layer, f: &mvt::Feature) -> (u16, u16) {
        let style = &self.layers[layer];
        if !matches!(style.kind, Kind::Fill | Kind::Line) { return (NOTHING, NOTHING); }
        let mut table = self.lock();
        let entry = table.entry(layer, false, l, f);
        let edge = if style.kind == Kind::Line || !style.smooth { NOTHING }
            else if style.paint.contains_key("fill-outline-color") { table.entry(layer, true, l, f) } else { entry };
        (entry, edge)
    }
}

// Small numbers in a row need no careful hash.
#[derive(Default)]
struct Quick(u64);

impl Hasher for Quick {
    fn write(&mut self, bytes: &[u8]) {
        for c in bytes.chunks(8) {
            let mut b = [0; 8];
            b[..c.len()].copy_from_slice(c);
            self.write_u64(u64::from_le_bytes(b));
        }
    }
    fn write_u64(&mut self, n: u64) { self.0 = (self.0.rotate_left(5) ^ n).wrapping_mul(0x517c_c1b7_2722_0a95); }
    fn write_usize(&mut self, n: usize) { self.write_u64(n as u64); }
    fn finish(&self) -> u64 { self.0 ^ self.0 >> 29 }
}
