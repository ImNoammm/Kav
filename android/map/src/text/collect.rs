// What a tile has to say: its names, signs and arrows, measured and with the roads they are written along, in the style's order.
// Made once a tile, on a worker thread.
use super::assets::Assets;
use super::glyphs::FontId;
use super::look::Rules;
use super::road::{join, Road};
use super::shape::{shape, Shape, Shaped};
use crate::mvt::{self, GeomType};
use crate::style::expr::{Cx, Expr, Out};
use crate::style::{Kind, Layer, Style};
use crate::types::{TileId, EXTENT};
use std::collections::HashMap;
use std::hash::{DefaultHasher, Hash, Hasher};
use std::sync::Arc;

// The source of the road signs' layer (MapShields.kt), whose points aren't in the tiles.
const SIGNS: &str = "kav_shields";

#[derive(Default)]
pub struct TileText { pub id: Option<TileId>, pub labels: Vec<Arc<Label>> }

pub enum Spot { Point([f64; 2]), Road(Road) }

pub struct Icon { pub name: Arc<str>, pub turn: f32 }

// A name beside its place: how far to move it, in glyph pixels, and which way it lies from there (-1, 0, 1 each way), as it keeps
// the style's padding from the place too.
#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct Side { by: [f32; 2], way: [f32; 2] }

impl Side {
    // In screen pixels, k of them to a glyph's pixel.
    pub fn off(&self, k: f32, pad: f32) -> [f32; 2] { [self.by[0] * k + self.way[0] * pad, self.by[1] * k + self.way[1] * pad] }
    // A line shorter than the longest stands at the place's side, not in the middle.
    pub fn line(&self, free: f32) -> f32 { self.way[0] * free / -2.0 }
}

pub struct Label {
    // The style's layer, and its place in it: the style's sort key, then the zoom the map file gives a name to show from, which says how
    // important it is beside those of other tiles, then tile by tile (west to east, north to south, as MapLibre goes) in the tile's order.
    pub layer: u16, pub sort: (f32, f32, u64),
    pub minzoom: f32, pub maxzoom: f32,
    // The same for the same name in every tile of a style.
    pub key: u64,
    pub text: Option<Shaped>, pub icon: Option<Icon>,
    pub spot: Spot,
    // Lying on the ground along its road; or upright on the screen.
    pub flat: bool,
    // Between a name and the next one on its road, dp at least; and what the road may turn under a letter, radians.
    pub apart: f32, pub bend: f64,
    // Where the text may go beside its place, the best first. One of nothing for most.
    pub sides: Vec<Side>,
    pub rules: Arc<Rules>,
}

impl Label {
    pub fn shows_at(&self, zoom: f32) -> bool { zoom >= self.minzoom && zoom < self.maxzoom }

    pub fn place(&self, at: f64) -> [f64; 2] { match &self.spot { Spot::Point(p) => *p, Spot::Road(r) => r.at(at).0 } }
}

// A layer's layout for one feature, at the tile's own zoom.
struct Ask<'a> { layer: &'a Layer, cx: Cx<'a> }

impl Ask<'_> {
    fn get(&self, name: &str) -> Option<Out> { self.layer.layout.get(name).map(|e: &Expr| e.eval(&self.cx)).filter(|o| *o != Out::Null) }
    fn num(&self, name: &str, or: f32) -> f32 { match self.get(name) { Some(Out::Num(n)) if n.is_finite() => n as f32, _ => or } }
    fn word(&self, name: &str) -> Arc<str> { self.get(name).map_or_else(|| "".into(), |o| o.text()) }
    fn pair(&self, name: &str) -> [f32; 2] {
        match self.get(name) { Some(Out::List(l)) => match l[..] { [Out::Num(x), Out::Num(y)] => [x as f32, y as f32], _ => [0.0; 2] }, _ => [0.0; 2] }
    }

    fn icon(&self) -> Option<Icon> {
        let name = self.word("icon-image");
        (!name.is_empty()).then(|| Icon { name, turn: self.num("icon-rotate", 0.0) })
    }

    // The name's parts, each in its font.
    fn text(&self, assets: &Assets) -> Vec<(String, FontId)> {
        let own = match self.get("text-font") { Some(Out::List(l)) => l.first().map(|f| f.text()), Some(o) => Some(o.text()), None => None };
        let own = assets.letters.font(own.as_deref().unwrap_or("NotoRegular"));
        let how = self.word("text-transform");
        let cased = |t: &str| match &*how { "uppercase" => t.to_uppercase(), "lowercase" => t.to_lowercase(), _ => t.to_string() };
        match self.get("text-field") {
            Some(Out::Format(parts)) => parts.iter().map(|p| (cased(&p.text), p.font.as_deref().map_or(own, |f| assets.letters.font(f)))).collect(),
            Some(o) => vec![(cased(&o.text()), own)],
            None => Vec::new(),
        }
    }

    fn shape(&self, along: bool) -> Shape {
        let anchor = if along { [0.5; 2] } else { anchor(&self.word("text-anchor")) };
        let justify = match &*self.word("text-justify") { "left" => 0.0, "right" => 1.0, "auto" => anchor[0], _ => 0.5 };
        Shape {
            spacing: self.num("text-letter-spacing", 0.0),
            max_width: if along { f32::INFINITY } else { self.num("text-max-width", 10.0).max(1.0) },
            anchor, justify, line: self.num("text-line-height", 1.2), offset: self.pair("text-offset"),
        }
    }

    // The sides a name may stand on (text-variable-anchor), for a text shaped about its middle.
    fn sides(&self, text: &Shaped) -> Vec<Side> {
        let Some(Out::List(all)) = self.get("text-variable-anchor") else { return Vec::new() };
        let away = self.num("text-radial-offset", 0.0) * super::glyphs::EM;
        let (w, h) = ((text.bounds[2] - text.bounds[0]) / 2.0, (text.bounds[3] - text.bounds[1]) / 2.0);
        // A line's letters leave some of its height free over and under them (MapLibre's number).
        let up = away - 7.0;
        all.iter().map(|a| {
            let way = match &*a.text() { "bottom" => [0.0, -1.0], "top" => [0.0, 1.0], "left" => [1.0, 0.0], "right" => [-1.0, 0.0], _ => [0.0; 2] };
            Side { by: [way[0] * (w + away), way[1] * (h + up)], way }
        }).collect()
    }
}

fn anchor(name: &str) -> [f32; 2] {
    let x = if name.ends_with("left") { 0.0 } else if name.ends_with("right") { 1.0 } else { 0.5 };
    [x, if name.starts_with("top") { 0.0 } else if name.starts_with("bottom") { 1.0 } else { 0.5 }]
}

// Whether a layer's names go along a line's way unless it says otherwise.
fn flat(ask: &Ask, name: &str, along: bool) -> bool { match &*ask.word(name) { "map" => along, "viewport" | "viewport-glyph" => false, _ => along } }

pub fn collect(id: TileId, tile: &mvt::Tile, style: &Style, assets: &Assets) -> TileText {
    let mut out = Vec::new();
    let (low, high) = (id.z as f32, if id.z >= style.deepest { f32::INFINITY } else { id.z as f32 + 1.0 });
    let mut picks = style.pick(tile, id.z, &[Kind::Symbol]).into_iter().peekable();
    for (n, layer) in style.layers.iter().enumerate() {
        let mut one = One { id, n: n as u16, layer, style, assets, out: &mut out };
        while let Some(p) = picks.next_if(|p| p.layer == n) {
            let data = &tile.layers[p.from];
            one.all(data, p.features.iter().map(|f| f.feature as usize));
        }
        if layer.kind == Kind::Symbol && !layer.hidden && layer.source == SIGNS && layer.minzoom < high && layer.maxzoom > low {
            let signs = assets.signs(id);
            let shows = |i: &usize| layer.filter.as_ref().is_none_or(|e| e.holds(&Cx { zoom: low, feature: Some((&signs, &signs.features[*i])) }));
            one.all(&signs, (0..signs.features.len()).filter(shows));
        }
    }
    TileText { id: Some(id), labels: out }
}

// One layer of the style over one tile.
struct One<'a> { id: TileId, n: u16, layer: &'a Layer, style: &'a Style, assets: &'a Assets, out: &'a mut Vec<Arc<Label>> }

// The pieces of road of one name, with what the first of them said.
struct Named { feature: usize, text: String, parts: Vec<(String, FontId)>, rules: Arc<Rules>, pieces: Vec<Vec<[f64; 2]>> }

impl One<'_> {
    fn add(&mut self, i: usize, ask: &Ask, name: &str, text: Option<Shaped>, spot: Spot, rules: &Arc<Rules>) {
        let along = matches!(spot, Spot::Road(_));
        let icon = ask.icon();
        // The tile's corner in steps of a tile of level 20, over its order in it.
        let up = 20u32.saturating_sub(self.id.z as u32);
        let place = ((self.id.x as u64) << up << 42) | ((self.id.y as u64) << up << 21) | (i as u64).min((1 << 21) - 1);
        let from = ask.cx.feature.and_then(|(l, f)| l.get(f, "min_zoom")).map_or(0.0, |v| if let mvt::Value::Num(n) = v { *n as f32 } else { 0.0 });
        let mut key = DefaultHasher::new();
        // Of another style it is another name: the one fades into the other.
        (Arc::as_ptr(&self.style.layers) as usize, self.n, name, icon.as_ref().map(|i| &i.name)).hash(&mut key);
        // Pictures alone are all alike: each is the one of its own road.
        if let (None, Spot::Road(r)) = (&text, &spot) { r.points[0].map(f64::to_bits).hash(&mut key); }
        self.out.push(Arc::new(Label {
            layer: self.n, sort: (ask.num("symbol-sort-key", 0.0), from, place), minzoom: self.layer.minzoom, maxzoom: self.layer.maxzoom, key: key.finish(),
            sides: text.as_ref().map(|t| ask.sides(t)).filter(|s| !s.is_empty()).unwrap_or_else(|| vec![Side::default()]),
            flat: flat(ask, if text.is_some() { "text-rotation-alignment" } else { "icon-rotation-alignment" }, along),
            apart: ask.num("symbol-spacing", 250.0).max(1.0), bend: (ask.num("text-max-angle", 45.0) as f64).to_radians(),
            text, icon, spot, rules: rules.clone(),
        }));
    }

    fn all(&mut self, data: &mvt::Layer, features: impl Iterator<Item = usize>) {
        let (x0, y0, side) = self.id.place();
        let unit = side / EXTENT;
        let world = |p: &[i32; 2]| [x0 + p[0] as f64 * unit, y0 + p[1] as f64 * unit];
        let inside = |p: &[i32; 2]| p.iter().all(|v| (0..EXTENT as i32).contains(v));
        let (layer, assets, zoom) = (self.layer, self.assets, self.id.z as f32);
        let ask = |i: usize| Ask { layer, cx: Cx { zoom, feature: Some((data, &data.features[i])) } };
        let mut named: Vec<Named> = Vec::new();
        let mut by: HashMap<(String, *const Rules), usize> = HashMap::new();
        for i in features {
            let (f, a) = (&data.features[i], ask(i));
            let along = matches!(&*a.word("symbol-placement"), "line" | "line-center");
            let parts = a.text(assets);
            let text: String = parts.iter().map(|p| &*p.0).collect();
            if (text.trim().is_empty() && a.icon().is_none()) || (along && f.kind == GeomType::Point) { continue; }
            let rules = assets.rules(Rules::new(layer, data, f));
            if !along {
                // A name in the middle of an area would need the middle worked out; Kav's map file has a point for each instead.
                if f.kind == GeomType::Polygon { continue; }
                let shaped = shape(&assets.letters, &parts, &a.shape(false));
                if shaped.is_none() && a.icon().is_none() { continue; }
                for p in f.parts.iter().filter_map(|p| p.first()).filter(|p| inside(p)) { self.add(i, &a, &text, shaped.clone(), Spot::Point(world(p)), &rules); }
            } else if text.trim().is_empty() {
                for road in f.parts.iter().filter_map(|p| Road::new(p.iter().map(world).collect())) { self.add(i, &a, "", None, Spot::Road(road), &rules); }
            } else {
                let at = *by.entry((text.clone(), Arc::as_ptr(&rules))).or_insert_with(|| {
                    named.push(Named { feature: i, text, parts, rules, pieces: Vec::new() });
                    named.len() - 1
                });
                named[at].pieces.extend(f.parts.iter().map(|p| p.iter().map(world).collect()));
            }
        }
        for name in named {
            let a = ask(name.feature);
            let Some(shaped) = shape(&assets.letters, &name.parts, &a.shape(true)) else { continue };
            for road in join(name.pieces, unit * 0.5).into_iter().filter_map(Road::new) {
                self.add(name.feature, &a, &name.text, Some(shaped.clone()), Spot::Road(road), &name.rules);
            }
        }
    }
}
