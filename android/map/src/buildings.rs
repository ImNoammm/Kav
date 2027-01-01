// Buildings standing up: a tile's walls and roofs as one mesh, drawn with depth after the flat map and under the names
// (draw/buildings.rs). The look is MapLibre's fill-extrusion: one light from behind the left shoulder, walls a little darker at
// their foot. What doesn't change with the camera is worked out here once, so the GPU has little left to do a corner.
use crate::mesh::area::Cutter;
use crate::mesh::Indices;
use crate::mvt;
use crate::style::expr::Cx;
use crate::style::{Kind, Style};
use crate::types::{TileId, EXTENT};
use std::collections::HashMap;

// Vertex.faces of a roof.
pub const ROOF: u8 = 255;
// Vertex.faces goes around in this many steps.
pub const AROUND: f64 = 252.0;
const SIDE: i32 = EXTENT as i32;

#[repr(C)]
#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct Vertex {
    // Quarters of a tile unit.
    pub pos: [i16; 2],
    // Tenths of a meter over the ground, when it has risen whole.
    pub height: u16,
    // Where a wall's inner side faces (MapLibre's way round), in steps from east by south, or ROOF.
    pub faces: u8,
    // 255: as light as its side is; walls are darker at the foot.
    pub light: u8,
}

#[derive(Clone, Debug, Default)]
pub struct Mesh { pub vertices: Vec<Vertex>, pub indices: Indices }

impl Mesh {
    pub fn bytes(&self) -> usize { std::mem::size_of_val(&*self.vertices) + self.indices.len() * if let Indices::Short(_) = self.indices { 2 } else { 4 } }
}

// How they look at a zoom of the style's.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct Look {
    pub color: [f32; 3],
    // 1 solid; less, and the map shows through (OpenFreeMap's Liberty).
    pub opacity: f32,
    // How far they have risen at this zoom, 0 to 1.
    pub risen: f32,
    // They stand only while the camera leans back. Kav's own styles leave the opacity at 0 for that; the others' always stand.
    pub leans: bool,
}

// None where the style has none. Further out than they stand they have the look they begin with, and no height.
pub fn look(style: &Style, zoom: f32) -> Option<Look> {
    let layer = style.layers.iter().find(|l| l.kind == Kind::Extrusion && !l.hidden)?;
    let risen = layer.risen(zoom);
    let cx = Cx { zoom: zoom.max(layer.minzoom), feature: None };
    let [r, g, b, _] = layer.color("fill-extrusion-color", &cx);
    let opacity = layer.number("fill-extrusion-opacity", &cx);
    Some(Look { color: [r, g, b], opacity: if opacity > 0.0 { opacity.min(1.0) } else { 1.0 }, risen, leans: opacity <= 0.0 })
}

// Seconds from the ground to their whole height, at the fastest.
const RISE: f32 = 0.25;

// How high each tile's buildings stand now: as high as the zoom and the tilt say, but never there at once. A flight crosses the
// zoom they rise in within a frame, where they stood up whole or were gone; now they sink as the map goes on, also those of a level
// that was left, and rise as it comes in. Knows nothing of GL.
#[derive(Default)]
pub struct Stands { pub up: HashMap<TileId, f32>, all: f32, color: [f32; 3], before: Vec<TileId> }

impl Stands {
    pub fn clear(&mut self) { *self = Stands::default(); }

    // right: the tiles the camera needs. there: whether a tile is there with buildings. at_once: nobody has seen the map yet.
    // look: as the zoom has it; its color comes back as it is on the way. True while they move by themselves.
    pub fn step(&mut self, right: &[TileId], there: impl Fn(TileId) -> bool, look: &mut Look, dt: f32, at_once: bool) -> bool {
        let to = look.risen;
        let by = if at_once { 1.0 } else { dt / RISE };
        let toward = |v: f32| v + (to - v).clamp(-by, by);
        let all = toward(self.all);
        // While none stands there's no color to come from.
        if self.up.values().all(|up| *up <= 0.0) { self.color = look.color; }
        // As far along to its new color as they are to their new height.
        let done = if all == to { 1.0 } else { (all - self.all) / (to - self.all) };
        for (c, to) in self.color.iter_mut().zip(look.color) { *c += (to - *c) * done; }
        look.color = self.color;
        self.all = all;
        let over = |a: &TileId, b: &TileId| a.contains(b) || b.contains(a);
        let mut new = Vec::new();
        for t in right.iter().filter(|t| there(**t) && !self.up.contains_key(t)) {
            // In the place of another level's as those stand. One that comes late rises; one that only comes into view stands as all do.
            let old = self.up.iter().filter(|(o, _)| over(o, t)).map(|(_, up)| *up).reduce(f32::max);
            new.push((*t, old.unwrap_or(if self.before.contains(t) && !at_once { 0.0 } else { all })));
        }
        let now: Vec<TileId> = right.iter().copied().filter(|t| there(*t)).collect();
        self.up.retain(|t, up| {
            if now.contains(t) { *up = toward(*up); return true; }
            *up -= by;
            // Another level's stand there now, or it is off the screen.
            *up > 0.0 && there(*t) && !now.iter().any(|n| over(n, t)) && right.iter().any(|r| over(r, t))
        });
        self.up.extend(new);
        self.before = right.to_vec();
        self.up.iter().any(|(t, up)| *up != to || !now.contains(t))
    }
}

pub fn build(id: TileId, tile: &mvt::Tile, style: &Style) -> Mesh {
    let (mut vertices, mut indices, mut cutter) = (Vec::new(), Vec::new(), Cutter::default());
    for p in style.pick(tile, id.z, &[Kind::Extrusion]) {
        let (Some(layer), Some(source)) = (style.layers.get(p.layer), tile.layers.get(p.from)) else { continue };
        for f in &p.features {
            let Some(feature) = source.features.get(f.feature as usize).filter(|f| f.kind == mvt::GeomType::Polygon) else { continue };
            let (foot, top) = layer.heights(source, feature);
            if top <= 0.0 { continue; }
            let mut rest = &feature.parts[..];
            while !rest.is_empty() {
                // An outer ring and the holes after it.
                let n = 1 + rest[1..].iter().take_while(|r| mvt::area(r) <= 0).count();
                stand(&mut vertices, &mut indices, &mut cutter, &rest[..n], foot, top);
                rest = &rest[n..];
            }
        }
    }
    let indices = if vertices.len() <= 1 << 16 { Indices::Short(indices.iter().map(|&i| i as u16).collect()) } else { Indices::Long(indices) };
    vertices.shrink_to_fit();
    Mesh { vertices, indices }
}

fn stand(vertices: &mut Vec<Vertex>, indices: &mut Vec<u32>, cutter: &mut Cutter, rings: &[Vec<[i32; 2]>], foot: f32, top: f32) {
    if rings[0].len() < 3 || rings.iter().flatten().flatten().any(|c| !(-SIDE..2 * SIDE).contains(c)) { return; }
    // The whole of it past one side of the tile: it's in the next one too.
    if (0..2).any(|a| rings[0].iter().all(|p| p[a] < 0) || rings[0].iter().all(|p| p[a] > SIDE)) { return; }
    let corner = |p: [i32; 2], height: f32, faces: u8, light: f32| Vertex {
        pos: p.map(|c| (c * 4) as i16),
        height: (height * 10.0).round() as u16, faces, light: (light * 255.0).round() as u8,
    };
    // MapLibre's own shading of walls: only the lowest and the very tall differ along their height.
    let light = |end: f32| ((end + foot) * (top / 150.0).sqrt()).clamp(0.84, 1.0);

    let first = vertices.len() as u32;
    vertices.extend(rings.iter().flatten().map(|p| corner(*p, top, ROOF, 1.0)));
    let points: Vec<[i32; 2]> = rings.iter().flatten().copied().collect();
    for t in cutter.cut(rings.iter().map(|r| &r[..])).chunks_exact(3) {
        let [a, b, c] = [t[0], t[1], t[2]].map(|i| points[i as usize].map(i64::from));
        // Counterclockwise on the screen, where y goes up.
        let turned = (b[0] - a[0]) * (c[1] - a[1]) > (c[0] - a[0]) * (b[1] - a[1]);
        indices.extend(if turned { [t[0], t[2], t[1]] } else { [t[0], t[1], t[2]] }.map(|i| first + i));
    }
    for r in rings {
        for (i, &a) in r.iter().enumerate() {
            let b = r[(i + 1) % r.len()];
            // Not where the building was only cut off at the tile's border.
            if a == b || (0..2).any(|n| a[n] == b[n] && (a[n] < 0 || a[n] > SIDE)) { continue; }
            let faces = ((b[0] - a[0]) as f64).atan2((a[1] - b[1]) as f64).rem_euclid(std::f64::consts::TAU);
            let faces = ((faces / std::f64::consts::TAU * AROUND).round() % AROUND) as u8;
            let n = vertices.len() as u32;
            vertices.extend([corner(a, foot, faces, light(0.0)), corner(a, top, faces, light(1.0)), corner(b, top, faces, light(1.0)), corner(b, foot, faces, light(0.0))]);
            indices.extend([n, n + 1, n + 2, n, n + 2, n + 3]);
        }
    }
}
