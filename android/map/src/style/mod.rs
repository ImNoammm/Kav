// A MapLibre style JSON: its layers, with their filters, paint and layout as expressions (expr, value), which features of a tile each
// draws (pick), and the table of what the base map is painted with (table).
pub mod color;
pub mod expr;
pub mod pick;
pub mod table;
pub mod value;

use crate::mvt;
use expr::{Cx, Expr, Needs, Out};
use serde_json::Value as Json;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard};
use table::StyleTable;
use value::Want;

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum Kind { Background, Fill, Line, Symbol, Extrusion, Circle, Raster }

#[derive(Debug)]
pub struct Layer {
    pub id: String, pub kind: Kind, pub source: String, pub source_layer: String,
    // In the style's zooms (Camera::style_zoom).
    pub minzoom: f32, pub maxzoom: f32,
    pub filter: Option<Expr>, pub paint: HashMap<String, Expr>, pub layout: HashMap<String, Expr>,
    // Not drawn at all: "visibility": "none", or something in it this map can't draw.
    pub hidden: bool,
    // Fills: smoothed at the edge ("fill-antialias").
    pub smooth: bool,
    // What the paint of a fill or a line asks of a feature.
    pub asked: Needs,
}

#[derive(Clone)]
pub struct Style {
    // In the order they are painted.
    pub layers: Arc<Vec<Layer>>,
    // Filled while tiles are made, on any thread; an entry never moves or goes while the style lives, nor in one that follows it.
    pub table: Arc<Mutex<StyleTable>>,
    // The last zoom the tiles go to: those show at every zoom after it as well.
    pub deepest: u8,
    // The rest of the JSON: where tiles, letters and pictures come from ("sources", "glyphs", "sprite"), and of its layers the picture
    // ones (raster.rs reads those).
    pub rest: Arc<Json>,
    // What of it isn't drawn, or not as it says, a line each; the log has them too.
    pub notes: Vec<String>,
}

// What a new style changes on a map that shows another.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum Change {
    // Colors, widths, opacities of areas and lines: the table is the old one, painted anew. Tiles and names stay.
    Paint,
    // The same, and names have to be collected again: another language, or other colors, which names carry themselves (light to dark).
    Names,
    // Every tile has to be made again.
    Tiles,
}

impl Style {
    pub fn parse(json: &str) -> Result<Style, String> {
        let (layers, deepest, rest, notes) = read(json)?;
        let layers = Arc::new(layers);
        Ok(Style { table: Arc::new(Mutex::new(StyleTable::new(layers.clone()))), layers, deepest, rest: Arc::new(rest), notes })
    }

    // The style that a map showing `old` goes on with, and what that changes. Unless the answer is Tiles, the two share one table,
    // already in the new colors: tiles still being made with the old style come out right too, and StyleTable::turn lets the change
    // be seen come. Quick enough for the draw thread.
    pub fn after(&self, old: &Style) -> (Style, Change) {
        let mut next = self.clone();
        let mut change = if self.deepest == old.deepest { change(&old.layers, &self.layers) } else { Change::Tiles };
        if change != Change::Tiles {
            if old.lock().follow(self.layers.clone()) { next.table = old.table.clone(); } else { change = Change::Tiles; }
        }
        (next, change)
    }

    // A thread that died with it leaves the table as good as it was.
    pub fn lock(&self) -> MutexGuard<'_, StyleTable> { self.table.lock().unwrap_or_else(|e| e.into_inner()) }

    // The table for a frame, for the draw thread: it never waits. False when a worker has the table just now: the rows stay last frame's.
    pub fn rows(&self, zoom: f32, density: f32, out: &mut Vec<[f32; 4]>) -> bool {
        let table = match self.table.try_lock() { Ok(t) => t, Err(std::sync::TryLockError::Poisoned(e)) => e.into_inner(), _ => return false };
        table.write_to(zoom, density, out);
        true
    }

    // The ground's color at a zoom, premultiplied. It's also in the first row of the table's entry GROUND.
    pub fn background(&self, zoom: f32) -> [f32; 4] { self.lock().ground(zoom) }
}

impl Layer {
    // A property of its paint or layout for a feature (or of the zoom alone, without one): as its kind says, or its default.
    pub fn value(&self, name: &str, cx: &Cx) -> Out {
        let e = self.paint.get(name).or_else(|| self.layout.get(name));
        e.and_then(|e| value::cast(name, e.eval(cx))).unwrap_or_else(|| value::default(name))
    }

    pub fn number(&self, name: &str, cx: &Cx) -> f32 { if let Out::Num(n) = self.value(name, cx) { n as f32 } else { 0.0 } }

    // Premultiplied, without the opacity.
    pub fn color(&self, name: &str, cx: &Cx) -> [f32; 4] {
        if let Out::Color([r, g, b, a]) = self.value(name, cx) { [r * a, g * a, b * a, a] } else { [0.0; 4] }
    }

    // A standing building's foot and top in meters, when it has risen whole.
    pub fn heights(&self, l: &mvt::Layer, f: &mvt::Feature) -> (f32, f32) {
        let cx = Cx { zoom: WHOLE, feature: Some((l, f)) };
        (self.number("fill-extrusion-base", &cx).max(0.0), self.number("fill-extrusion-height", &cx).max(0.0))
    }

    // How much of their height standing buildings have at a zoom, 0 to 1: Kav's rise from the ground as the map comes in.
    pub fn risen(&self, zoom: f32) -> f32 {
        if zoom < self.minzoom || zoom >= self.maxzoom { return 0.0; }
        let Some(e) = self.paint.get("fill-extrusion-height") else { return 0.0 };
        // They all rise alike, so any height tells.
        let mut needs = Needs::default();
        e.needs(&mut needs);
        let tags = (0..needs.keys.len() as u32).map(|i| (i, 0)).collect();
        let f = mvt::Feature { kind: mvt::GeomType::Polygon, parts: Vec::new(), tags, id: 0 };
        let l = mvt::Layer { keys: needs.keys, values: vec![mvt::Value::Num(100.0)], ..Default::default() };
        let at = |zoom| self.number("fill-extrusion-height", &Cx { zoom, feature: Some((&l, &f)) });
        let whole = at(WHOLE);
        if whole > 0.0 { (at(zoom) / whole).clamp(0.0, 1.0) } else { 0.0 }
    }
}

// Past every stop of a style.
const WHOLE: f32 = 30.0;

// What a style can say about a fill or a line that isn't drawn. Few of OpenFreeMap's do, and none of Kav's.
const UNDRAWN: [&str; 8] = ["fill-translate", "fill-translate-anchor", "line-translate", "line-translate-anchor", "line-offset",
    "line-gradient", "raster-fade-duration", "fill-extrusion-vertical-gradient"];

fn read(json: &str) -> Result<(Vec<Layer>, u8, Json, Vec<String>), String> {
    let mut json: Json = serde_json::from_str(json).map_err(|e| format!("style: {e}"))?;
    let mut notes = Vec::new();
    let mut say = |s: String| if !notes.contains(&s) { crate::log(&format!("style: {s}")); notes.push(s); };
    let all = json.get("layers").and_then(Json::as_array).ok_or("style: no layers")?;
    // MapLibre's own way past the edge of the map file (Kav's MapFile.pastTheFile); here tiles::make does it.
    let far = |l: &&Json| l["source"].as_str().is_some_and(|s| s.starts_with("far"));
    let layers = all.iter().filter(|l| !far(l)).filter_map(|l| layer(l, &mut say)).collect();
    // OpenMapTiles' tiles end at 14, Protomaps' (Kav's own file) at 15.
    let deepest = if json.get("sources").and_then(|s| s.get("openmaptiles")).is_some() { 14 } else { 15 };
    if let Some(l) = json.get_mut("layers").and_then(Json::as_array_mut) { l.retain(|l| l["type"] == "raster"); }
    Ok((layers, deepest, json, notes))
}

fn layer(l: &Json, say: &mut dyn FnMut(String)) -> Option<Layer> {
    let text = |k: &str| l.get(k).and_then(Json::as_str).unwrap_or_default().to_string();
    let id = text("id");
    let kind = match text("type").as_str() {
        "background" => Kind::Background, "fill" => Kind::Fill, "line" => Kind::Line, "symbol" => Kind::Symbol,
        "fill-extrusion" => Kind::Extrusion, "circle" => Kind::Circle, "raster" => Kind::Raster,
        t => { say(format!("{id}: a \"{t}\" layer isn't drawn")); return None; }
    };
    let mut hidden = false;
    let filter = l.get("filter").filter(|f| !f.is_null()).and_then(|f| Expr::parse_filter(f).map_err(|e| {
        // Everything of the source would be drawn otherwise.
        say(format!("{id} isn't drawn, its filter has {e}"));
        hidden = true;
    }).ok());
    let mut read = |part: &str| {
        let mut out = HashMap::new();
        for (name, v) in l.get(part).and_then(Json::as_object).into_iter().flatten() {
            if matches!(name.as_str(), "fill-pattern" | "line-pattern" | "background-pattern" | "fill-extrusion-pattern") {
                say(format!("{id} isn't drawn, it has a {name}"));
                hidden = true;
                continue;
            }
            if UNDRAWN.contains(&name.as_str()) { say(format!("{id}: {name} isn't drawn")); continue; }
            match property(name, v) {
                Ok(e) => { out.insert(name.clone(), e); }
                Err(e) => say(format!("{id}: {name} is left at its default, it has {e}")),
            }
        }
        out
    };
    let (paint, layout) = (read("paint"), read("layout"));
    let mut asked = Needs::default();
    if matches!(kind, Kind::Fill | Kind::Line) { paint.values().for_each(|e| e.needs(&mut asked)); }
    // The paint has no order of its own, and the table counts on one.
    asked.keys.sort();
    let zoom = |k: &str, or: f64| l.get(k).and_then(Json::as_f64).unwrap_or(or) as f32;
    let mut out = Layer {
        id, kind, source: text("source"), source_layer: text("source-layer"), minzoom: zoom("minzoom", 0.0), maxzoom: zoom("maxzoom", f64::INFINITY),
        filter, paint, layout, hidden, smooth: true, asked,
    };
    let cx = Cx { zoom: 0.0, feature: None };
    out.hidden |= out.value("visibility", &cx) == Out::Str("none".into());
    out.smooth = out.value("fill-antialias", &cx) != Out::Bool(false);
    Some(out)
}

fn property(name: &str, v: &Json) -> Result<Expr, String> {
    let (want, _) = value::known(name).ok_or("a name this map doesn't know")?;
    let one = |v: &Json| -> Result<Expr, String> {
        match v {
            // Older styles write a feature's own words into a text as "{name}".
            Json::String(s) if matches!(name, "text-field" | "icon-image") => Ok(expr::tokens(s)),
            // A plain list: ["NotoRegular"], [3, 2].
            Json::Array(l) if matches!(want, Want::List | Want::Padding) && !l.first().and_then(Json::as_str).is_some_and(expr::is_op) => Ok(Expr::Const(v.into())),
            _ => Expr::parse(v),
        }
    };
    let e = match v {
        Json::Object(o) => expr::zoom_function(o, matches!(want, Want::Color | Want::Num), &one)?,
        _ => one(v)?,
    };
    // A plain value of the wrong kind is known to be wrong here already.
    if let Expr::Const(o) = &e { if !matches!(o, Out::Null) && value::cast(name, o.clone()).is_none() { return Err(format!("a wrong value, {v}")); } }
    Ok(e)
}

fn change(old: &[Layer], new: &[Layer]) -> Change {
    if old.len() != new.len() { return Change::Tiles; }
    let mut names = false;
    for (a, b) in old.iter().zip(new) {
        let same = a.id == b.id && a.kind == b.kind && a.source == b.source && a.source_layer == b.source_layer && a.hidden == b.hidden
            && a.smooth == b.smooth && a.minzoom == b.minzoom && a.maxzoom == b.maxzoom && a.filter == b.filter && a.layout == b.layout;
        // The table keeps of a feature only what the old paint asked for. A fill with an outline of its own has another entry for it,
        // and standing buildings have their heights in their corners.
        let shape = a.asked == b.asked && ["fill-extrusion-height", "fill-extrusion-base"].iter().all(|k| a.paint.get(*k) == b.paint.get(*k))
            && a.paint.contains_key("fill-outline-color") == b.paint.contains_key("fill-outline-color");
        let alike = a.id == b.id && a.kind == b.kind && a.kind == Kind::Symbol;
        // A name keeps its colors with itself, not in the table.
        if alike && (!same || a.paint != b.paint) { names = true; } else if !same || !shape { return Change::Tiles; }
    }
    if names { Change::Names } else { Change::Paint }
}
