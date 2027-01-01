// A tile's fills and lines as triangles, all in one buffer in the order they are painted (style layers, then features), so that
// the GPU draws the tile at one go. No vertex knows a color or a width: it says which entry of the style's table is its own.
//
// Every point of the tile is drawn. Kav's archive is thinned out already: leaving out what lies nearer than half a tile unit to the
// line without it saved 3 in 100 vertices for a third more time, and joining roads end to end saved none.
pub mod area;
pub mod clip;
pub mod line;

use crate::mvt::{self, GeomType};
use crate::style::expr::{Cx, Out};
use crate::style::pick::Picked;
use crate::style::table::NOTHING;
use crate::style::{Kind, Style};
use crate::types::TileId;
use area::Cutter;
use clip::P;
use line::{Cap, Join, Pen};

// In Vertex.style, over the table's number: what the vertex is. None of them: the inside of an area.
pub const LEFT: u16 = 1 << 12;
pub const RIGHT: u16 = 2 << 12;
// The outer side of the rim that smooths an area's edge.
pub const RIM: u16 = 3 << 12;
// The far corners of a round cap.
pub const ROUND: u16 = 1 << 14;
// A line one real pixel wide whatever the zoom: an area's outline in a color of its own.
pub const HAIR: u16 = 1 << 15;
// Dashed lines, at a corner: the vertex lies ahead of its place along the line, or behind it, by as much as its way out is longer
// than one. The dashes would lie aslant without it.
pub const AHEAD: u16 = 1 << 10;
pub const BEHIND: u16 = 1 << 11;
pub const STYLE: u16 = 0x3ff;

// A tile's side in the units of Vertex.pos.
pub const SIDE: i32 = 16384;
// How far past the tile's edge things go on: areas as far as a tile's square reaches over its edge where it stands in three levels too
// fine (draw/base.rs: half a pixel, 32 units there), lines half the widest road.
const AREA_PAST: i32 = 64 * 4;
const LINE_PAST: i32 = 64 * 4;
// An edge this far outside is never seen.
const RIM_PAST: i32 = 8 * 4;

#[repr(C)]
#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct Vertex {
    // Quarters of a tile unit (16384 to a side).
    pub pos: [i16; 2],
    // The way out, 4096 for one: half widths of a line, pixels of an area's rim; longer at a corner. Inside an area: 0, 0.
    pub normal: [i16; 2],
    // Dashed lines: how far along, in halves of a tile unit.
    pub along: u16,
    // The table's entry, and what this vertex is.
    pub style: u16,
}

// 16 bits do for nearly every tile, and take half the memory.
#[derive(Clone, Debug)]
pub enum Indices { Short(Vec<u16>), Long(Vec<u32>) }

impl Default for Indices { fn default() -> Self { Indices::Short(Vec::new()) } }

impl Indices {
    pub fn len(&self) -> usize { match self { Indices::Short(i) => i.len(), Indices::Long(i) => i.len() } }
    pub fn is_empty(&self) -> bool { self.len() == 0 }
}

#[derive(Clone, Debug, Default)]
pub struct Mesh { pub vertices: Vec<Vertex>, pub indices: Indices }

impl Mesh {
    pub fn bytes(&self) -> usize { std::mem::size_of_val(&*self.vertices) + self.indices.len() * if let Indices::Short(_) = self.indices { 2 } else { 4 } }
}

// A mesh in the making.
#[derive(Default)]
pub struct Raw { pub vertices: Vec<Vertex>, pub indices: Vec<u32> }

impl Raw {
    pub fn push(&mut self, v: Vertex) -> u32 { self.vertices.push(v); self.vertices.len() as u32 - 1 }

    pub fn done(mut self) -> Mesh {
        self.vertices.shrink_to_fit();
        let indices = if self.vertices.len() <= 1 << 16 { Indices::Short(self.indices.iter().map(|&i| i as u16).collect()) } else { self.indices.shrink_to_fit(); Indices::Long(self.indices) };
        Mesh { vertices: self.vertices, indices }
    }
}

pub fn build(id: TileId, tile: &mvt::Tile, style: &Style) -> Mesh { build_telling(id, tile, style, |_, _| {}) }

// after: told of each style layer once it is in.
pub fn build_telling(id: TileId, tile: &mvt::Tile, style: &Style, mut after: impl FnMut(usize, &Raw)) -> Mesh {
    let mut out = Raw::default();
    let mut work = Work::default();
    let zoom = Cx { zoom: id.z as f32, feature: None };
    for p in style.pick(tile, id.z, &[Kind::Fill, Kind::Line]) {
        let (Some(layer), Some(source)) = (style.layers.get(p.layer), tile.layers.get(p.from)) else { continue };
        let is = |name: &str, what: &str| matches!(layer.value(name, &zoom), Out::Str(s) if &*s == what);
        let mut pen = Pen {
            join: if is("line-join", "round") { Join::Round } else if is("line-join", "bevel") { Join::Bevel } else { Join::Miter },
            cap: if is("line-cap", "round") { Cap::Round } else if is("line-cap", "square") { Cap::Square } else { Cap::Butt },
            miter: layer.number("line-miter-limit", &zoom) as f64, style: 0, dashed: layer.paint.contains_key("line-dasharray"),
        };
        // Outlines of a color of their own lie over all the areas of their layer, neighbors too.
        let outlined = p.features.iter().any(|f| f.edge != f.entry && f.edge != NOTHING);
        for (f, outline) in p.features.iter().map(|f| (f, false)).chain(p.features.iter().filter(|_| outlined).map(|f| (f, true))) {
            let Some(feature) = source.features.get(f.feature as usize) else { continue };
            match (layer.kind, feature.kind) {
                (_, GeomType::Point) | (Kind::Fill, GeomType::Line) => {}
                (Kind::Fill, _) => areas(&mut out, &mut work, feature, f, outline),
                _ => { pen.style = f.entry; lines(&mut out, &mut work, feature, &pen); }
            }
        }
        after(p.layer, &out);
    }
    out.done()
}

#[derive(Default)]
struct Work { cutter: Cutter, points: Vec<P>, spare: Vec<P>, rings: Vec<Vec<P>> }

// The triangles of one polygon, an outer ring and its holes, as numbers of their points in a row.
pub fn triangles(rings: &[Vec<[i32; 2]>]) -> Vec<u32> { Cutter::default().cut(rings.iter().map(|r| &r[..])).to_vec() }

// The land and the sea of a coarser tile, as they are in one inside it, and nothing else of it.
pub fn ground(tile: &mut mvt::Tile, from: TileId, id: TileId) {
    let n = id.z - from.z;
    let at = [id.x, id.y].map(|v| (v as i64 & ((1 << n) - 1)) * 4096);
    // Well past where a tile's own shapes are cut, and within what cutting counts in.
    let (past, most) = (256, 1 << 29);
    let mut spare = Vec::new();
    tile.layers.retain(|l| ["earth", "water"].contains(&&*l.name));
    for l in &mut tile.layers {
        l.features.retain_mut(|f| {
            // A ring that isn't in it takes its holes with it.
            let mut stays = false;
            f.parts.retain_mut(|r| {
                let outer = clockwise(r);
                if !outer && !stays { return false; }
                for p in r.iter_mut() { for i in 0..2 { p[i] = (((p[i] as i64) << n) - at[i]).clamp(-most, most) as i32; } }
                clip::ring(r, -past, 4096 + past, &mut spare);
                if outer { stays = !r.is_empty(); }
                !r.is_empty()
            });
            f.kind == GeomType::Polygon && !f.parts.is_empty()
        });
    }
}

fn quarters(part: &[[i32; 2]], into: &mut Vec<P>) {
    into.clear();
    into.extend(part.iter().map(|p| p.map(|c| c.clamp(-(1 << 18), 1 << 18) * 4)));
    into.dedup();
}

fn areas(out: &mut Raw, work: &mut Work, f: &mvt::Feature, look: &Picked, outline: bool) {
    if outline && (look.edge == look.entry || look.edge == NOTHING) { return; }
    let mut i = 0;
    while i < f.parts.len() {
        // An outer ring and the holes after it.
        let mut n = 0;
        let outer = i;
        while i < f.parts.len() && (i == outer || !clockwise(&f.parts[i])) {
            if work.rings.len() == n { work.rings.push(Vec::new()); }
            let r = &mut work.rings[n];
            quarters(&f.parts[i], r);
            clip::ring(r, -AREA_PAST, SIDE + AREA_PAST, &mut work.spare);
            if r.len() >= 3 { n += 1; } else if i == outer {
                // Nothing of it in the tile, so nothing of its holes.
                i += 1;
                while i < f.parts.len() && !clockwise(&f.parts[i]) { i += 1; }
                break;
            }
            i += 1;
        }
        if n == 0 { continue; }
        if !outline { area::fill(out, &mut work.cutter, &work.rings[..n], look.entry, (look.edge == look.entry).then_some(RIM_PAST)); } else {
            let pen = Pen { join: Join::Miter, cap: Cap::Butt, miter: 2.0, style: look.edge | HAIR, dashed: false };
            for r in &work.rings[..n] { line::stroke(out, r, true, 0.0, &pen); }
        }
    }
}

// Whether a ring is an outer one: its area is positive with y down.
fn clockwise(r: &[[i32; 2]]) -> bool {
    let Some(mut a) = r.last().copied() else { return false };
    let mut sum = 0.0;
    for &b in r { sum += a[0] as f64 * b[1] as f64 - b[0] as f64 * a[1] as f64; a = b; }
    sum > 0.0
}

fn lines(out: &mut Raw, work: &mut Work, f: &mvt::Feature, pen: &Pen) {
    let Work { points, spare, .. } = work;
    // The outline of an area is a line that goes around.
    let closed = f.kind == GeomType::Polygon;
    for part in &f.parts {
        quarters(part, points);
        let (lo, hi) = (-LINE_PAST, SIDE + LINE_PAST);
        if closed && clip::inside(points, lo, hi) { line::stroke(out, points, true, 0.0, pen); continue; }
        if closed { if let Some(p) = points.first().copied() { points.push(p); } }
        clip::line(points, lo, hi, spare, |piece, from| line::stroke(out, piece, false, from, pen));
    }
}
