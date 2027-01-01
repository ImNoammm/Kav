// What the base map is painted with: one entry for each different look of a style layer, shared by every tile. A vertex says which is
// its own, so the GPU gets this table once a frame, worked out for the zoom, instead of a draw for each layer.
//
// A feature's look depends on the properties its layer's paint asks for (a street's "min_zoom"), and the table keeps those beside the
// entry. So when only colors, widths or the like change (light to dark, a theme), follow() works every entry out again under its old
// number, and the tiles on the GPU stay as they are. Only a style that tells apart what the old one drew alike needs them made anew.
use super::expr::{Cx, Ease, Expr, Out};
use super::{value, Kind, Layer};
use crate::mvt;
use std::collections::HashMap;
use std::sync::Arc;

// As many as fit the smallest uniform buffer GLES 3 promises (16 KB), three rows each:
//   color x opacity, premultiplied
//   half the outer width, half the gap, dash (below 0: its ends are round), space
//   dash and space of the next whole zoom, how much of those is to be seen, blur
// Lengths are in real pixels. A color of no alpha hides whatever has it.
pub const ROWS: usize = 341;
pub const ROW: usize = 3;

// The entries every table begins with: what is never seen, and the ground.
pub const NOTHING: u16 = 0;
pub const GROUND: u16 = 1;

#[derive(Default)]
pub struct StyleTable {
    layers: Arc<Vec<Layer>>,
    now: Looks,
    // The looks from before follow(), until turn().
    before: Option<Looks>,
    // By the layer, whether it's a fill's own outline, and the feature's answers.
    known: HashMap<Vec<u8>, usize>, classes: Vec<Class>,
    full: bool,
}

// Features that look the same because all their paint asks for is the same.
struct Class { layer: usize, edge: bool, one: mvt::Layer, entry: u16 }

#[derive(Default)]
struct Looks { curves: Vec<Curve>, entries: Vec<Look> }

// The numbers are of the curves.
#[derive(Clone, Debug, PartialEq)]
struct Look { layer: usize, edge: bool, line: bool, color: u16, opacity: u16, width: u16, gap: u16, dash: u16, blur: u16, round: bool, minzoom: f32, maxzoom: f32 }

// A property of the zoom alone: a color, or a number (or a dash and its space) in the first places.
#[derive(Clone, Debug, PartialEq)]
enum Curve { Is([f32; 4]), Stops(Ease, Vec<Stop>), Steps([f32; 4], Vec<(f32, [f32; 4])>), Asked(&'static str, Expr) }

// scale: for a curve that isn't straight, 1 / (base ^ (the way to the next stop) - 1).
#[derive(Clone, Debug, PartialEq)]
struct Stop { at: f32, value: [f32; 4], scale: f32 }

impl StyleTable {
    pub fn new(layers: Arc<Vec<Layer>>) -> StyleTable {
        let mut t = StyleTable { layers: layers.clone(), ..Default::default() };
        t.now.entries.push(Look { layer: usize::MAX, edge: false, line: false, color: 0, opacity: 0, width: 0, gap: 0, dash: 0, blur: 0, round: false, minzoom: 0.0, maxzoom: 0.0 });
        t.now.curve(Curve::Is([0.0; 4]));
        let none = mvt::Layer { features: vec![nobody()], ..Default::default() };
        match layers.iter().position(|l| l.kind == Kind::Background && !l.hidden) {
            Some(i) => { t.add(Vec::new(), i, false, none); }
            None => t.now.entries.push(t.now.entries[0].clone()),
        }
        t
    }

    pub fn len(&self) -> usize { self.now.entries.len() }

    // Whether some looks had to borrow another's entry.
    pub fn is_full(&self) -> bool { self.full }

    // The entry of a feature in a layer; edge: of a fill's outline that has a color of its own.
    pub fn entry(&mut self, layer: usize, edge: bool, from: &mvt::Layer, f: &mvt::Feature) -> u16 {
        let Some(style) = self.layers.get(layer) else { return NOTHING };
        let mut one = mvt::Layer { features: vec![mvt::Feature { kind: f.kind, parts: Vec::new(), tags: Vec::new(), id: 0 }], ..Default::default() };
        let mut key = vec![edge as u8, f.kind as u8];
        key.extend((layer as u32).to_le_bytes());
        for (i, k) in style.asked.keys.iter().enumerate() {
            let Some(v) = from.get(f, k) else { continue };
            key.push(i as u8);
            match v {
                mvt::Value::Null => key.push(0),
                mvt::Value::Bool(b) => key.extend([1, *b as u8]),
                mvt::Value::Num(n) => { key.push(2); key.extend(n.to_bits().to_le_bytes()); }
                mvt::Value::Str(s) => { key.push(3); key.extend((s.len() as u32).to_le_bytes()); key.extend(s.as_bytes()); }
            }
            one.features[0].tags.push((one.keys.len() as u32, one.keys.len() as u32));
            one.keys.push(k.clone());
            one.values.push(v.clone());
        }
        if style.asked.id { key.extend(f.id.to_le_bytes()); one.features[0].id = f.id; }
        match self.known.get(&key) { Some(&c) => self.classes[c].entry, None => self.add(key, layer, edge, one) }
    }

    fn add(&mut self, key: Vec<u8>, layer: usize, edge: bool, one: mvt::Layer) -> u16 {
        let look = self.now.look(&self.layers[layer], layer, edge, &one);
        let entry = match self.now.entries.iter().position(|l| *l == look) {
            Some(i) => i,
            None if self.now.entries.len() < ROWS => {
                // What was never drawn before a change of style has nothing to turn from.
                if let Some(b) = &mut self.before {
                    let look = b.take(&self.now, &look);
                    b.entries.push(look);
                }
                self.now.entries.push(look);
                self.now.entries.len() - 1
            }
            None => {
                if !self.full { crate::log(&format!("style: more than {ROWS} looks, the rest borrow the nearest one's")); }
                self.full = true;
                self.now.nearest(&look)
            }
        } as u16;
        self.known.insert(key, self.classes.len());
        self.classes.push(Class { layer, edge, one, entry });
        entry
    }

    // Paints every entry as the new layers say, under its old number. They are the old ones but for their paint. False, and nothing
    // changed, when they tell features apart that share an entry.
    pub fn follow(&mut self, layers: Arc<Vec<Layer>>) -> bool {
        let mut new = Looks { curves: Vec::new(), entries: vec![self.now.entries[0].clone(); self.now.entries.len()] };
        new.curve(Curve::Is([0.0; 4]));
        let mut set = vec![false; new.entries.len()];
        for c in &self.classes {
            let (at, Some(layer)) = (c.entry as usize, layers.get(c.layer)) else { return false };
            let look = new.look(layer, c.layer, c.edge, &c.one);
            if set[at] && new.entries[at] != look { return false; }
            set[at] = true;
            new.entries[at] = look;
        }
        self.layers = layers;
        let was = std::mem::replace(&mut self.now, new);
        // Two in a row: what's seen is still the first one's.
        self.before.get_or_insert(was);
        true
    }

    // What the last follow() changed is seen from here on.
    pub fn turn(&mut self) { self.before = None; }

    // The ground's color, premultiplied.
    pub fn ground(&self, zoom: f32) -> [f32; 4] {
        self.seen().entries.get(GROUND as usize).map_or([0.0; 4], |l| {
            let at = |i: u16| self.seen().curves[i as usize].at(zoom);
            paint(at(l.color), at(l.opacity)[0])
        })
    }

    fn seen(&self) -> &Looks { self.before.as_ref().unwrap_or(&self.now) }

    // ROW rows for each entry, at a zoom of the style's.
    pub fn write(&self, zoom: f32, density: f32) -> Vec<[f32; 4]> { let mut out = Vec::new(); self.write_to(zoom, density, &mut out); out }

    pub fn write_to(&self, zoom: f32, density: f32, out: &mut Vec<[f32; 4]>) {
        out.clear();
        self.seen().write(zoom, density, out);
    }
}

fn paint([r, g, b, a]: [f32; 4], opacity: f32) -> [f32; 4] { let a = a * opacity.clamp(0.0, 1.0); [r * a, g * a, b * a, a] }

fn nobody() -> mvt::Feature { mvt::Feature { kind: mvt::GeomType::Polygon, parts: Vec::new(), tags: Vec::new(), id: 0 } }

impl Looks {
    fn curve(&mut self, c: Curve) -> u16 {
        if let Some(i) = self.curves.iter().position(|x| *x == c) { return i as u16; }
        self.curves.push(c);
        (self.curves.len() - 1) as u16
    }

    // A look of another table's, with its curves.
    fn take(&mut self, from: &Looks, l: &Look) -> Look {
        let mut get = |i: u16| self.curve(from.curves[i as usize].clone());
        Look { color: get(l.color), opacity: get(l.opacity), width: get(l.width), gap: get(l.gap), dash: get(l.dash), blur: get(l.blur), ..l.clone() }
    }

    fn look(&mut self, l: &Layer, layer: usize, edge: bool, one: &mvt::Layer) -> Look {
        let f = &one.features[0];
        let mut get = |name: &'static str| self.curve(match l.paint.get(name) { Some(e) => Curve::of(name, e.reduce(one, f)), None => Curve::Is(numbers(&value::default(name))) });
        let (color, opacity) = match l.kind {
            Kind::Line => ("line-color", "line-opacity"),
            Kind::Background => ("background-color", "background-opacity"),
            _ => (if edge { "fill-outline-color" } else { "fill-color" }, "fill-opacity"),
        };
        let line = l.kind == Kind::Line;
        let (color, opacity) = (get(color), get(opacity));
        let [width, gap, dash, blur] = if line { ["line-width", "line-gap-width", "line-dasharray", "line-blur"].map(get) } else { [0; 4] };
        let round = line && matches!(l.value("line-cap", &Cx { zoom: 0.0, feature: None }), Out::Str(s) if &*s == "round");
        Look { layer, edge, line, color, opacity, width, gap, dash, blur, round, minzoom: l.minzoom, maxzoom: l.maxzoom }
    }

    fn write(&self, zoom: f32, density: f32, out: &mut Vec<[f32; 4]>) {
        let at: Vec<[f32; 4]> = self.curves.iter().map(|c| c.at(zoom)).collect();
        out.extend(self.entries.iter().flat_map(|l| self.row(l, zoom, density, &at)));
    }

    fn row(&self, l: &Look, zoom: f32, density: f32, at: &[[f32; 4]]) -> [[f32; 4]; ROW] {
        let hidden = [[0.0; 4]; ROW];
        if zoom < l.minzoom || zoom >= l.maxzoom { return hidden; }
        let get = |i: u16| at[i as usize];
        let color = paint(get(l.color), get(l.opacity)[0]);
        // A fill's outline smooths its edge: one real pixel.
        if !l.line { return [color, [0.5, 0.0, 0.0, 0.0], [0.0; 4]]; }
        let (width, gap) = (get(l.width)[0] * density, get(l.gap)[0].max(0.0) * density);
        if width.is_nan() || width <= 0.0 { return hidden; }
        // Dashes are counted in line widths. As MapLibre does, in those of the whole zoom under this one, growing with the ground from
        // there: so they lie still on the street as the map zooms. Near the next whole zoom that one's length comes in over them.
        let [dash, space, ..] = get(l.dash);
        let mut dashes = [[0.0; 2]; 2];
        let mut next = 0.0;
        if dash > 0.0 && space > 0.0 {
            let low = zoom.floor();
            let at = |z: f32| self.curves[l.width as usize].at(z)[0].max(0.0) * density * (zoom - z).exp2();
            let (here, there) = (at(low), at(low + 1.0));
            dashes = [if here > 0.0 { here } else { there }, there].map(|unit| [if l.round { -dash } else { dash } * unit, space * unit]);
            let t = ((zoom - low - 0.75) * 4.0).max(0.0);
            next = t * t * (3.0 - 2.0 * t);
        }
        let [[d0, s0], [d1, s1]] = dashes;
        [color, [gap / 2.0 + if gap > 0.0 { width } else { width / 2.0 }, gap / 2.0, d0, s0], [d1, s1, next, get(l.blur)[0].max(0.0) * density]]
    }

    // The most like it, of its own layer if that has any.
    fn nearest(&self, look: &Look) -> usize {
        let zooms: Vec<_> = (4..20).step_by(2).map(|z| (z as f32, self.curves.iter().map(|c| c.at(z as f32)).collect::<Vec<_>>())).collect();
        let rows = |l: &Look| zooms.iter().flat_map(|(z, at)| self.row(l, *z, 1.0, at)).flatten().collect::<Vec<f32>>();
        let mine = rows(look);
        let far = |l: &Look| rows(l).iter().zip(&mine).map(|(a, b)| (a - b).powi(2)).sum::<f32>();
        let near = |like: &dyn Fn(&Look) -> bool| self.entries.iter().enumerate().skip(2).filter(|l| like(l.1))
            .map(|(i, l)| (i, far(l))).min_by(|a, b| a.1.total_cmp(&b.1)).map(|x| x.0);
        near(&|l| l.layer == look.layer && l.edge == look.edge).or_else(|| near(&|l| l.line == look.line)).unwrap_or(NOTHING as usize)
    }
}

impl Curve {
    fn of(name: &'static str, e: Expr) -> Curve {
        let read = |e: &Expr| if let Expr::Const(o) = e { value::cast(name, o.clone()).map(|o| numbers(&o)) } else { None };
        // One of the stops can't be worked out: then neither can what lies between it and the next, so it's asked anew each time.
        let all = |s: &[(f64, Expr)]| s.iter().map(|(z, e)| Some((*z as f32, read(e)?))).collect::<Option<Vec<_>>>();
        match &e {
            Expr::Const(o) => return Curve::Is(numbers(&value::cast(name, o.clone()).unwrap_or_else(|| value::default(name)))),
            Expr::Ramp(ease, input, s) if **input == Expr::Zoom => if let Some(s) = all(s) {
                let scale = |i: usize| match (ease, s.get(i + 1)) {
                    (Ease::Exp(base), Some(next)) if *base != 1.0 => (1.0 / (base.powf((next.0 - s[i].0) as f64) - 1.0)) as f32,
                    _ => 0.0,
                };
                return Curve::Stops(*ease, s.iter().enumerate().map(|(i, &(at, value))| Stop { at, value, scale: scale(i) }).collect());
            },
            Expr::Step(input, first, s) if **input == Expr::Zoom => if let (Some(first), Some(s)) = (read(first), all(s)) { return Curve::Steps(first, s); },
            _ => {}
        }
        Curve::Asked(name, e)
    }

    fn at(&self, zoom: f32) -> [f32; 4] {
        match self {
            Curve::Is(v) => *v,
            Curve::Steps(first, s) => s.iter().rev().find(|x| x.0 <= zoom).map_or(*first, |x| x.1),
            Curve::Stops(ease, s) => {
                let i = s.iter().take_while(|x| x.at <= zoom).count();
                let (Some(low), high) = (s.get(i.saturating_sub(1)), s.get(i)) else { return [0.0; 4] };
                let Some(high) = high.filter(|_| i > 0) else { return low.value };
                let t = match ease {
                    Ease::Exp(base) if *base == 1.0 => (zoom - low.at) / (high.at - low.at),
                    Ease::Exp(base) => ((*base as f32).powf(zoom - low.at) - 1.0) * low.scale,
                    e => e.at(zoom as f64, low.at as f64, high.at as f64) as f32,
                };
                std::array::from_fn(|k| low.value[k] + (high.value[k] - low.value[k]) * t)
            }
            Curve::Asked(name, e) => numbers(&value::cast(name, e.eval(&Cx { zoom, feature: None })).unwrap_or_else(|| value::default(name))),
        }
    }
}

fn numbers(o: &Out) -> [f32; 4] {
    let mut v = [0.0; 4];
    match o {
        Out::Color(c) => v = *c,
        Out::Num(n) => v[0] = *n as f32,
        Out::List(l) => for (v, o) in v.iter_mut().zip(l) { if let Out::Num(n) = o { *v = *n as f32; } },
        _ => {}
    }
    v
}
