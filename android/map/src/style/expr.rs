// MapLibre's expressions and its older filters: read once, asked many times. What they mean is the style spec's
// (maplibre.org/maplibre-style-spec/expressions). What the spec knows and this doesn't is an error of parse, which names it.
use super::color;
use crate::mvt::{Feature, GeomType, Layer, Value};
use serde_json::Value as Json;
use std::sync::Arc;

#[derive(Clone, Debug, PartialEq)]
pub enum Out {
    Null, Bool(bool), Num(f64), Str(Arc<str>),
    // Red, green, blue, alpha, 0..1, not premultiplied (colors are mixed so).
    Color([f32; 4]),
    List(Vec<Out>), Format(Vec<Section>),
    // It couldn't be worked out (a number asked of a name): the property's default stands, a filter doesn't hold.
    Bad,
}

// A piece of a "format": what isn't given is the layer's own.
#[derive(Clone, Debug, PartialEq)]
pub struct Section { pub text: Arc<str>, pub scale: Option<f32>, pub font: Option<Arc<str>>, pub color: Option<[f32; 4]> }

// What an expression is asked about.
#[derive(Copy, Clone)]
pub struct Cx<'a> { pub zoom: f32, pub feature: Option<(&'a Layer, &'a Feature)> }

#[derive(Copy, Clone, Debug, PartialEq)]
pub enum Ease { Exp(f64), Bezier([f64; 4]) }

#[derive(Copy, Clone, Debug, PartialEq)]
pub enum Op {
    Eq, Ne, Lt, Gt, Le, Ge, Not, In, Length, Concat, Upcase, Downcase, Script, Typeof,
    ToString, ToNumber, ToBool, ToColor, Number, Text, Bool, Rgba,
    Add, Sub, Mul, Div, Mod, Pow, Min, Max, Abs, Floor, Ceil, Round, Sqrt,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Expr {
    Const(Out), Zoom, Id, Geometry, Get(Arc<str>), Has(Arc<str>),
    // An older filter's one test: ["in", "kind", "river", "stream"].
    Old { op: Old, key: Arc<str>, values: Vec<Out> },
    Call(Op, Vec<Expr>),
    // Whether all have to hold, or any.
    Both(bool, Vec<Expr>),
    Case(Vec<(Expr, Expr)>, Box<Expr>),
    Match(Box<Expr>, Vec<(Vec<Out>, Expr)>, Box<Expr>),
    Coalesce(Vec<Expr>),
    Step(Box<Expr>, Box<Expr>, Vec<(f64, Expr)>),
    Ramp(Ease, Box<Expr>, Vec<(f64, Expr)>),
    // Text, font-scale, text-font, text-color.
    Format(Vec<[Option<Expr>; 4]>),
}

#[derive(Copy, Clone, Debug, PartialEq)]
pub enum Old { In, NotIn, Has, HasNot, Lt, Gt, Le, Ge }

// What of a feature an expression asks for, beside its kind of geometry.
#[derive(Default, Debug, PartialEq)]
pub struct Needs { pub keys: Vec<Arc<str>>, pub id: bool }

// Name, what it does, the fewest and the most arguments.
const OPS: &[(&str, Op, usize, usize)] = &[
    ("==", Op::Eq, 2, 2), ("!=", Op::Ne, 2, 2), ("<", Op::Lt, 2, 2), (">", Op::Gt, 2, 2), ("<=", Op::Le, 2, 2), (">=", Op::Ge, 2, 2),
    ("!", Op::Not, 1, 1), ("in", Op::In, 2, 2), ("length", Op::Length, 1, 1), ("concat", Op::Concat, 0, MANY),
    ("upcase", Op::Upcase, 1, 1), ("downcase", Op::Downcase, 1, 1), ("is-supported-script", Op::Script, 1, 1),
    ("typeof", Op::Typeof, 1, 1), ("to-string", Op::ToString, 1, 1), ("to-number", Op::ToNumber, 1, MANY),
    ("to-boolean", Op::ToBool, 1, 1), ("to-color", Op::ToColor, 1, MANY), ("number", Op::Number, 1, MANY),
    ("string", Op::Text, 1, MANY), ("boolean", Op::Bool, 1, MANY), ("rgb", Op::Rgba, 3, 3), ("rgba", Op::Rgba, 4, 4),
    ("+", Op::Add, 0, MANY), ("*", Op::Mul, 0, MANY), ("-", Op::Sub, 1, 2), ("/", Op::Div, 2, 2), ("%", Op::Mod, 2, 2),
    ("^", Op::Pow, 2, 2), ("min", Op::Min, 0, MANY), ("max", Op::Max, 0, MANY), ("abs", Op::Abs, 1, 1), ("floor", Op::Floor, 1, 1),
    ("ceil", Op::Ceil, 1, 1), ("round", Op::Round, 1, 1), ("sqrt", Op::Sqrt, 1, 1),
];
const MANY: usize = usize::MAX;
// Those build reads each in its own way.
const SHAPES: &[&str] = &["literal", "get", "has", "zoom", "id", "geometry-type", "all", "any", "case", "match", "coalesce", "step", "interpolate", "format"];

// Whether a list in a style is an expression rather than a plain list of words (["NotoRegular"]).
pub fn is_op(name: &str) -> bool { SHAPES.contains(&name) || OPS.iter().any(|o| o.0 == name) }

impl Expr {
    pub fn parse(json: &Json) -> Result<Expr, String> { Ok(build(json)?.reduced(None)) }

    // A layer's "filter": an expression, or the older kind (["in", "kind", ...], "$type", "!has"). The spec forbids the two in one
    // filter; here each part is read as what it is.
    pub fn parse_filter(json: &Json) -> Result<Expr, String> { Ok(filter(json)?.reduced(None)) }

    pub fn eval(&self, cx: &Cx) -> Out {
        match self {
            Expr::Const(o) => o.clone(),
            Expr::Zoom => Out::Num(cx.zoom as f64),
            Expr::Id => match cx.feature { Some((_, f)) if f.id != 0 => Out::Num(f.id as f64), _ => Out::Null },
            Expr::Geometry => cx.feature.map_or(Out::Null, |(_, f)| Out::Str(geometry(f.kind).into())),
            Expr::Get(key) => cx.get(key).map_or(Out::Null, Out::from),
            Expr::Has(key) => Out::Bool(cx.get(key).is_some()),
            Expr::Old { op, key, values } => Out::Bool(old(*op, key, values, cx)),
            Expr::Call(op, args) => {
                let mut v = Vec::with_capacity(args.len());
                for a in args { match a.eval(cx) { Out::Bad => return Out::Bad, o => v.push(o) } }
                run(*op, &v)
            }
            Expr::Both(all, args) => {
                for a in args { match a.eval(cx) { Out::Bool(b) if b == *all => {}, Out::Bool(b) => return Out::Bool(b), _ => return Out::Bad } }
                Out::Bool(*all)
            }
            Expr::Case(arms, other) => {
                for (when, then) in arms { match when.eval(cx) { Out::Bool(true) => return then.eval(cx), Out::Bool(false) => {}, _ => return Out::Bad } }
                other.eval(cx)
            }
            Expr::Match(input, arms, other) => match input.eval(cx) { Out::Bad => Out::Bad, at => arm(&at, arms, other).eval(cx) },
            Expr::Coalesce(args) => args.iter().map(|a| a.eval(cx)).find(|o| *o != Out::Null).unwrap_or(Out::Null),
            Expr::Step(input, first, stops) => match input.eval(cx) {
                Out::Num(at) => stops.iter().rev().find(|s| s.0 <= at).map_or(&**first, |s| &s.1).eval(cx),
                _ => Out::Bad,
            },
            Expr::Ramp(ease, input, stops) => {
                let (Out::Num(at), Some(first), Some(last)) = (input.eval(cx), stops.first(), stops.last()) else { return Out::Bad };
                // A lone stop, or past either end; no number (NaN) is past the end.
                if at <= first.0 { return first.1.eval(cx); }
                let Some(pair) = stops.windows(2).find(|w| at < w[1].0) else { return last.1.eval(cx) };
                mix(&pair[0].1.eval(cx), &pair[1].1.eval(cx), ease.at(at, pair[0].0, pair[1].0))
            }
            Expr::Format(parts) => {
                let mut out = Vec::with_capacity(parts.len());
                for [text, scale, font, color] in parts {
                    let ask = |e: &Option<Expr>| e.as_ref().map_or(Out::Null, |e| e.eval(cx));
                    let (text, scale, font, color) = (ask(text), ask(scale), ask(font), ask(color));
                    if [&text, &scale, &font, &color].contains(&&Out::Bad) { return Out::Bad; }
                    out.push(Section {
                        text: text.text(),
                        scale: if let Out::Num(n) = scale { Some(n as f32) } else { None },
                        font: match font { Out::List(l) => l.first().map(Out::text), Out::Str(s) => Some(s), _ => None },
                        color: color.color(),
                    });
                }
                Out::Format(out)
            }
        }
    }

    // The same with everything that asks about the feature answered: what is left depends on the zoom alone.
    pub fn reduce(&self, layer: &Layer, feature: &Feature) -> Expr { self.reduced(Some((layer, feature))) }

    // What can be answered without a zoom, and without a feature if there is none.
    fn reduced(&self, f: Option<(&Layer, &Feature)>) -> Expr {
        let known = |e: Expr| Expr::Const(e.eval(&Cx { zoom: 0.0, feature: f }));
        let is_const = |e: &Expr| matches!(e, Expr::Const(_));
        let stops = |s: &[(f64, Expr)]| s.iter().map(|(z, e)| (*z, e.reduced(f))).collect::<Vec<_>>();
        match self {
            Expr::Const(_) | Expr::Zoom => self.clone(),
            Expr::Id | Expr::Geometry | Expr::Get(_) | Expr::Has(_) | Expr::Old { .. } => if f.is_some() { known(self.clone()) } else { self.clone() },
            Expr::Call(op, args) => {
                let args: Vec<_> = args.iter().map(|a| a.reduced(f)).collect();
                let all = args.iter().all(is_const);
                let e = Expr::Call(*op, args);
                if all { known(e) } else { e }
            }
            Expr::Both(all, args) => {
                let mut left = Vec::new();
                for a in args {
                    match a.reduced(f) {
                        Expr::Const(Out::Bool(b)) if b == *all => {}
                        // Nothing after it is asked.
                        Expr::Const(o) => {
                            let o = Expr::Const(if matches!(o, Out::Bool(_)) { o } else { Out::Bad });
                            if left.is_empty() { return o; }
                            left.push(o);
                            break;
                        }
                        e => left.push(e),
                    }
                }
                if left.is_empty() { Expr::Const(Out::Bool(*all)) } else { Expr::Both(*all, left) }
            }
            Expr::Case(arms, other) => {
                let mut left = Vec::new();
                let mut last = None;
                for (when, then) in arms {
                    match when.reduced(f) {
                        Expr::Const(Out::Bool(false)) => {}
                        Expr::Const(o) => { last = Some(if o == Out::Bool(true) { then.reduced(f) } else { Expr::Const(Out::Bad) }); break; }
                        e => left.push((e, then.reduced(f))),
                    }
                }
                let last = last.unwrap_or_else(|| other.reduced(f));
                if left.is_empty() { last } else { Expr::Case(left, Box::new(last)) }
            }
            Expr::Match(input, arms, other) => match input.reduced(f) {
                Expr::Const(Out::Bad) => Expr::Const(Out::Bad),
                Expr::Const(at) => arm(&at, arms, other).reduced(f),
                e => Expr::Match(Box::new(e), arms.iter().map(|(l, e)| (l.clone(), e.reduced(f))).collect(), Box::new(other.reduced(f))),
            },
            Expr::Coalesce(args) => {
                let mut left = Vec::new();
                for a in args {
                    match a.reduced(f) {
                        Expr::Const(Out::Null) => {}
                        e if is_const(&e) => { left.push(e); break; }
                        e => left.push(e),
                    }
                }
                match left.len() { 0 => Expr::Const(Out::Null), 1 => left.remove(0), _ => Expr::Coalesce(left) }
            }
            Expr::Step(input, first, s) => {
                let (input, first, s) = (input.reduced(f), first.reduced(f), stops(s));
                let same = input == Expr::Zoom && is_const(&first) && s.iter().all(|x| x.1 == first);
                if same { return first; }
                let all = is_const(&input) && is_const(&first) && s.iter().all(|x| is_const(&x.1));
                let e = Expr::Step(Box::new(input), Box::new(first), s);
                if all { known(e) } else { e }
            }
            Expr::Ramp(ease, input, s) => {
                let (input, s) = (input.reduced(f), stops(s));
                let same = input == Expr::Zoom && s.first().is_some_and(|a| is_const(&a.1) && s.iter().all(|x| x.1 == a.1));
                if same { return s[0].1.clone(); }
                let all = is_const(&input) && s.iter().all(|x| is_const(&x.1));
                let e = Expr::Ramp(*ease, Box::new(input), s);
                if all { known(e) } else { e }
            }
            Expr::Format(parts) => {
                let parts: Vec<[Option<Expr>; 4]> = parts.iter().map(|p| std::array::from_fn(|i| p[i].as_ref().map(|e| e.reduced(f)))).collect();
                let all = parts.iter().flatten().flatten().all(is_const);
                let e = Expr::Format(parts);
                if all { known(e) } else { e }
            }
        }
    }

    pub fn holds(&self, cx: &Cx) -> bool { self.eval(cx) == Out::Bool(true) }

    pub fn needs(&self, out: &mut Needs) {
        match self {
            Expr::Const(_) | Expr::Zoom | Expr::Geometry => {}
            Expr::Id => out.id = true,
            Expr::Old { key, .. } if &**key == "$id" => out.id = true,
            Expr::Get(k) | Expr::Has(k) | Expr::Old { key: k, .. } => if !out.keys.contains(k) { out.keys.push(k.clone()) },
            Expr::Call(_, a) | Expr::Both(_, a) | Expr::Coalesce(a) => a.iter().for_each(|e| e.needs(out)),
            Expr::Case(arms, other) => { for (a, b) in arms { a.needs(out); b.needs(out); } other.needs(out) }
            Expr::Match(input, arms, other) => { input.needs(out); for (_, e) in arms { e.needs(out); } other.needs(out) }
            Expr::Step(input, first, s) => { input.needs(out); first.needs(out); s.iter().for_each(|x| x.1.needs(out)) }
            Expr::Ramp(_, input, s) => { input.needs(out); s.iter().for_each(|x| x.1.needs(out)) }
            Expr::Format(p) => p.iter().flatten().flatten().for_each(|e| e.needs(out)),
        }
    }
}

impl<'a> Cx<'a> {
    fn get(&self, key: &str) -> Option<&'a Value> { self.feature.and_then(|(l, f)| l.get(f, key)) }
}

impl From<&Value> for Out {
    fn from(v: &Value) -> Out {
        match v { Value::Null => Out::Null, Value::Bool(b) => Out::Bool(*b), Value::Num(n) => Out::Num(*n), Value::Str(s) => Out::Str(s.clone()) }
    }
}

impl From<&Json> for Out {
    fn from(j: &Json) -> Out {
        match j {
            Json::Bool(b) => Out::Bool(*b),
            Json::Number(n) => n.as_f64().map_or(Out::Null, Out::Num),
            Json::String(s) => Out::Str(s.as_str().into()),
            Json::Array(a) => Out::List(a.iter().map(Out::from).collect()),
            Json::Null | Json::Object(_) => Out::Null,
        }
    }
}

impl Out {
    // As "to-string" and "concat" write it.
    pub fn text(&self) -> Arc<str> {
        match self {
            Out::Null | Out::Bad => "".into(),
            Out::Str(s) => s.clone(),
            Out::Bool(b) => if *b { "true".into() } else { "false".into() },
            Out::Num(n) => number(*n).into(),
            Out::Color([r, g, b, a]) => {
                let [r, g, b] = [r, g, b].map(|c| (c * 255.0).round());
                format!("rgba({r},{g},{b},{a})").into()
            }
            Out::List(l) => format!("[{}]", l.iter().map(|o| if let Out::Str(s) = o { format!("{s:?}") } else { o.text().to_string() })
                .collect::<Vec<_>>().join(",")).into(),
            Out::Format(p) => p.iter().map(|s| &*s.text).collect::<String>().into(),
        }
    }

    // As a color, or none.
    pub fn color(&self) -> Option<[f32; 4]> { match self { Out::Color(c) => Some(*c), Out::Str(s) => color::parse(s), _ => None } }

    fn type_name(&self) -> String {
        match self {
            Out::Null | Out::Bad => "null".into(), Out::Bool(_) => "boolean".into(), Out::Num(_) => "number".into(), Out::Str(_) => "string".into(),
            Out::Color(_) => "color".into(), Out::Format(_) => "formatted".into(),
            Out::List(l) => {
                let one = l.first().map(Out::type_name).filter(|t| l.iter().all(|o| o.type_name() == *t)).unwrap_or("value".into());
                format!("array<{one}, {}>", l.len())
            }
        }
    }
}

impl Ease {
    // How far between two stops.
    pub fn at(&self, at: f64, low: f64, high: f64) -> f64 {
        let (part, whole) = (at - low, high - low);
        if whole <= 0.0 { return 0.0; }
        match self {
            Ease::Exp(base) if *base == 1.0 => part / whole,
            Ease::Exp(base) => (base.powf(part) - 1.0) / (base.powf(whole) - 1.0),
            Ease::Bezier([x1, y1, x2, y2]) => {
                let curve = |a: f64, b: f64, t: f64| { let u = 1.0 - t; 3.0 * u * u * t * a + 3.0 * u * t * t * b + t * t * t };
                let x = part / whole;
                // Its x only grows with t, so halving finds the t of any x.
                let (mut a, mut b) = (0.0, 1.0);
                for _ in 0..40 { let t = (a + b) / 2.0; if curve(*x1, *x2, t) < x { a = t } else { b = t } }
                curve(*y1, *y2, (a + b) / 2.0)
            }
        }
    }
}

pub fn mix(a: &Out, b: &Out, t: f64) -> Out {
    let num = |a: f64, b: f64| a * (1.0 - t) + b * t;
    match (a, b) {
        (Out::Num(a), Out::Num(b)) => Out::Num(num(*a, *b)),
        (Out::List(a), Out::List(b)) if a.len() == b.len() => {
            let l: Vec<_> = a.iter().zip(b).map(|(a, b)| if let (Out::Num(a), Out::Num(b)) = (a, b) { Out::Num(num(*a, *b)) } else { Out::Bad }).collect();
            if l.contains(&Out::Bad) { Out::Bad } else { Out::List(l) }
        }
        _ => match (a.color(), b.color()) {
            (Some(a), Some(b)) => Out::Color(std::array::from_fn(|i| num(a[i] as f64, b[i] as f64) as f32)),
            _ => Out::Bad,
        },
    }
}

fn geometry(k: GeomType) -> &'static str { match k { GeomType::Point => "Point", GeomType::Line => "LineString", GeomType::Polygon => "Polygon" } }

fn number(n: f64) -> String {
    if n.is_nan() { "NaN".into() } else if n.is_infinite() { if n > 0.0 { "Infinity".into() } else { "-Infinity".into() } }
    // Zero has no sign there.
    else { format!("{}", n + 0.0) }
}

fn arm<'a>(at: &Out, arms: &'a [(Vec<Out>, Expr)], other: &'a Expr) -> &'a Expr {
    arms.iter().find(|(labels, _)| labels.contains(at)).map_or(other, |(_, e)| e)
}

fn old(op: Old, key: &str, values: &[Out], cx: &Cx) -> bool {
    let at = match key {
        "$type" => cx.feature.map(|_| Expr::Geometry.eval(cx)),
        "$id" => Some(Expr::Id.eval(cx)).filter(|o| *o != Out::Null),
        _ => cx.get(key).map(Out::from),
    };
    let order = || at.as_ref().zip(values.first()).and_then(|(a, b)| compare(a, b));
    match op {
        Old::In => at.is_some_and(|o| values.contains(&o)),
        Old::NotIn => !at.is_some_and(|o| values.contains(&o)),
        Old::Has => at.is_some(),
        Old::HasNot => at.is_none(),
        Old::Lt => order().is_some_and(|o| o.is_lt()),
        Old::Gt => order().is_some_and(|o| o.is_gt()),
        Old::Le => order().is_some_and(|o| o.is_le()),
        Old::Ge => order().is_some_and(|o| o.is_ge()),
    }
}

fn compare(a: &Out, b: &Out) -> Option<std::cmp::Ordering> {
    match (a, b) { (Out::Num(a), Out::Num(b)) => a.partial_cmp(b), (Out::Str(a), Out::Str(b)) => Some(a.cmp(b)), _ => None }
}

// None of the arguments is Bad.
fn run(op: Op, a: &[Out]) -> Out {
    use Out::*;
    let one = a.first().unwrap_or(&Null);
    let order = |f: fn(std::cmp::Ordering) -> bool| a.get(1).and_then(|b| compare(one, b)).map_or(Bad, |o| Bool(f(o)));
    let num = |f: &dyn Fn(f64) -> f64| if let Num(n) = one { Num(f(*n)) } else { Bad };
    let two = |f: &dyn Fn(f64, f64) -> f64| if let [Num(a), Num(b)] = a { Num(f(*a, *b)) } else { Bad };
    let fold = |from: f64, f: &dyn Fn(f64, f64) -> f64| a.iter().try_fold(from, |s, o| if let Num(n) = o { Some(f(s, *n)) } else { None }).map_or(Bad, Num);
    match op {
        Op::Eq => Bool(Some(one) == a.get(1)),
        Op::Ne => Bool(Some(one) != a.get(1)),
        Op::Lt => order(|o| o.is_lt()), Op::Gt => order(|o| o.is_gt()), Op::Le => order(|o| o.is_le()), Op::Ge => order(|o| o.is_ge()),
        Op::Not => if let Bool(b) = one { Bool(!b) } else { Bad },
        Op::In => match (one, a.get(1)) {
            (Null | Bool(_) | Num(_) | Str(_), Some(Null)) => Bool(false),
            (Null | Bool(_) | Num(_) | Str(_), Some(Str(s))) => Bool(!s.is_empty() && s.contains(&*if *one == Null { "null".into() } else { one.text() })),
            (Null | Bool(_) | Num(_) | Str(_), Some(List(l))) => Bool(l.contains(one)),
            _ => Bad,
        },
        Op::Length => match one { Str(s) => Num(s.chars().count() as f64), List(l) => Num(l.len() as f64), _ => Bad },
        Op::Concat => Str(a.iter().map(|o| o.text().to_string()).collect::<String>().into()),
        Op::Upcase => if let Str(s) = one { Str(s.to_uppercase().into()) } else { Bad },
        Op::Downcase => if let Str(s) = one { Str(s.to_lowercase().into()) } else { Bad },
        // Letters whose shapes hang together in ways no map engine of this line sets: Indic, Tibetan, Burmese, Khmer.
        Op::Script => if let Str(s) = one {
            Bool(!s.chars().any(|c| matches!(c as u32, 0x0900..=0x0dff | 0x0f00..=0x109f | 0x1780..=0x17ff)))
        } else { Bad },
        Op::Typeof => Str(one.type_name().into()),
        Op::ToString => Str(one.text()),
        Op::ToNumber => a.iter().find_map(|o| match o {
            Null => Some(0.0), Bool(b) => Some(*b as u8 as f64), Num(n) => Some(*n),
            Str(s) => if s.trim().is_empty() { Some(0.0) } else { s.trim().parse().ok().filter(|n: &f64| !n.is_nan()) },
            _ => None,
        }).map_or(Bad, Num),
        Op::ToBool => Bool(match one { Null => false, Bool(b) => *b, Num(n) => *n != 0.0 && !n.is_nan(), Str(s) => !s.is_empty(), _ => true }),
        Op::ToColor => a.iter().find_map(|o| match o {
            List(l) => channels(l),
            o => o.color(),
        }).map_or(Bad, Color),
        Op::Number => a.iter().find(|o| matches!(o, Num(_))).cloned().unwrap_or(Bad),
        Op::Text => a.iter().find(|o| matches!(o, Str(_))).cloned().unwrap_or(Bad),
        Op::Bool => a.iter().find(|o| matches!(o, Bool(_))).cloned().unwrap_or(Bad),
        Op::Rgba => channels(a).map_or(Bad, Color),
        Op::Add => fold(0.0, &|a, b| a + b), Op::Mul => fold(1.0, &|a, b| a * b),
        Op::Sub => if a.len() == 1 { num(&|n| -n) } else { two(&|a, b| a - b) },
        Op::Div => two(&|a, b| a / b), Op::Mod => two(&|a, b| a % b), Op::Pow => two(&f64::powf),
        Op::Min => fold(f64::INFINITY, &f64::min), Op::Max => fold(f64::NEG_INFINITY, &f64::max),
        Op::Abs => num(&f64::abs), Op::Floor => num(&f64::floor), Op::Ceil => num(&f64::ceil), Op::Round => num(&f64::round), Op::Sqrt => num(&f64::sqrt),
    }
}

// 0..255 three times, and an alpha of 0..1 if there is a fourth.
fn channels(l: &[Out]) -> Option<[f32; 4]> {
    let mut c = [0.0, 0.0, 0.0, 1.0f32];
    if !(3..=4).contains(&l.len()) { return None; }
    for (i, o) in l.iter().enumerate() {
        let (Out::Num(n), most) = (o, if i == 3 { 1.0 } else { 255.0 }) else { return None };
        if !(0.0..=most).contains(n) { return None; }
        c[i] = (n / most) as f32;
    }
    Some(c)
}

fn build(json: &Json) -> Result<Expr, String> {
    let Json::Array(a) = json else {
        return if json.is_object() { Err("an object where an expression should be".into()) } else { Ok(Expr::Const(json.into())) };
    };
    let Some((Json::String(name), args)) = a.split_first() else { return Err("a list that isn't an expression".into()) };
    let wrong = || format!("\"{name}\" with {} arguments", args.len());
    let many = |l: &[Json]| l.iter().map(build).collect::<Result<Vec<_>, _>>();
    let key = || match args { [Json::String(k)] => Ok(k.as_str().into()), _ => Err(format!("\"{name}\" of anything but a property's name")) };
    Ok(match name.as_str() {
        "zoom" if args.is_empty() => Expr::Zoom,
        "id" if args.is_empty() => Expr::Id,
        "geometry-type" if args.is_empty() => Expr::Geometry,
        "get" => Expr::Get(key()?),
        "has" => Expr::Has(key()?),
        "literal" => match args { [v] if !v.is_object() => Expr::Const(v.into()), _ => return Err(wrong()) },
        "all" | "any" => Expr::Both(name == "all", many(args)?),
        "coalesce" if !args.is_empty() => Expr::Coalesce(many(args)?),
        "case" if args.len() >= 3 && args.len() % 2 == 1 => {
            let (last, arms) = args.split_last().ok_or_else(wrong)?;
            Expr::Case(arms.chunks_exact(2).map(|p| Ok((build(&p[0])?, build(&p[1])?))).collect::<Result<_, String>>()?, Box::new(build(last)?))
        }
        "match" if args.len() >= 4 && args.len() % 2 == 0 => {
            let (last, arms) = args[1..].split_last().ok_or_else(wrong)?;
            let arms = arms.chunks_exact(2).map(|p| {
                let labels = if let Json::Array(l) = &p[0] { l.iter().map(Out::from).collect() } else { vec![Out::from(&p[0])] };
                Ok((labels, build(&p[1])?))
            }).collect::<Result<_, String>>()?;
            Expr::Match(Box::new(build(&args[0])?), arms, Box::new(build(last)?))
        }
        "step" if args.len() >= 2 && args.len() % 2 == 0 =>
            Expr::Step(Box::new(build(&args[0])?), Box::new(build(&args[1])?), stops(name, &args[2..])?),
        "interpolate" if args.len() >= 4 && args.len() % 2 == 0 =>
            Expr::Ramp(ease(&args[0])?, Box::new(build(&args[1])?), stops(name, &args[2..])?),
        "format" => {
            let mut parts: Vec<[Option<Expr>; 4]> = Vec::new();
            for a in args {
                let Json::Object(o) = a else { parts.push([Some(build(a)?), None, None, None]); continue };
                let part = parts.last_mut().ok_or("\"format\" that starts with no text")?;
                for (k, v) in o {
                    let i = match k.as_str() { "font-scale" => 1, "text-font" => 2, "text-color" => 3, _ => return Err(format!("\"{k}\" in a \"format\"")) };
                    part[i] = Some(build(v)?);
                }
            }
            Expr::Format(parts)
        }
        _ => match OPS.iter().find(|o| o.0 == name) {
            Some((_, op, least, most)) if (*least..=*most).contains(&args.len()) => Expr::Call(*op, many(args)?),
            Some(_) => return Err(wrong()),
            None if SHAPES.contains(&name.as_str()) => return Err(wrong()),
            None => return Err(format!("\"{name}\", which this map doesn't know")),
        },
    })
}

fn stops(name: &str, l: &[Json]) -> Result<Vec<(f64, Expr)>, String> {
    let mut out: Vec<(f64, Expr)> = Vec::new();
    for p in l.chunks_exact(2) {
        let at = p[0].as_f64().filter(|at| out.last().is_none_or(|l| l.0 < *at)).ok_or_else(|| format!("\"{name}\" whose stops don't rise"))?;
        out.push((at, build(&p[1])?));
    }
    Ok(out)
}

fn ease(json: &Json) -> Result<Ease, String> {
    let l = json.as_array().map(Vec::as_slice).unwrap_or_default();
    let n: Vec<f64> = l.iter().skip(1).filter_map(Json::as_f64).collect();
    match (l.first().and_then(Json::as_str), n.as_slice()) {
        (Some("linear"), _) => Ok(Ease::Exp(1.0)),
        (Some("exponential"), [base, ..]) if *base >= 0.0 => Ok(Ease::Exp(*base)),
        (Some("cubic-bezier"), &[x1, y1, x2, y2]) if n.iter().all(|v| (0.0..=1.0).contains(v)) => Ok(Ease::Bezier([x1, y1, x2, y2])),
        _ => Err(format!("a curve {json}")),
    }
}

fn filter(json: &Json) -> Result<Expr, String> {
    let Json::Array(a) = json else { return build(json) };
    let Some((Json::String(name), args)) = a.split_first() else { return Err("a filter that is an odd list".into()) };
    let values = || args[1..].iter().map(Out::from).collect::<Vec<_>>();
    let old = |op, key: &str, values| Ok(Expr::Old { op, key: key.into(), values });
    match (name.as_str(), args) {
        ("all" | "any", _) => Ok(Expr::Both(name == "all", args.iter().map(filter).collect::<Result<_, _>>()?)),
        ("none", _) => Ok(Expr::Call(Op::Not, vec![Expr::Both(false, args.iter().map(filter).collect::<Result<_, _>>()?)])),
        // The property and one plain value; with a list in either place it's an expression.
        ("==" | "!=" | "<" | ">" | "<=" | ">=", [Json::String(key), v]) if !v.is_array() => old(match name.as_str() {
            "==" => Old::In, "!=" => Old::NotIn, "<" => Old::Lt, ">" => Old::Gt, "<=" => Old::Le, _ => Old::Ge,
        }, key, values()),
        ("in", [Json::String(key), rest @ ..]) if !rest.first().is_some_and(Json::is_array) => old(Old::In, key, values()),
        ("!in", [Json::String(key), ..]) => old(Old::NotIn, key, values()),
        ("!has", [Json::String(key)]) => old(Old::HasNot, key, Vec::new()),
        ("has", [Json::String(key)]) if key.starts_with('$') => old(Old::Has, key, Vec::new()),
        _ => build(json),
    }
}

// The older "{name}" in a text or an icon's name.
pub fn tokens(s: &str) -> Expr {
    let mut parts = Vec::new();
    let mut rest = s;
    while let Some((before, key, after)) = rest.split_once('{').and_then(|(b, r)| r.split_once('}').map(|(k, a)| (b, k, a))) {
        if !before.is_empty() { parts.push(Expr::Const(Out::Str(before.into()))); }
        parts.push(Expr::Get(key.into()));
        rest = after;
    }
    if parts.is_empty() { return Expr::Const(Out::Str(s.into())); }
    if !rest.is_empty() { parts.push(Expr::Const(Out::Str(rest.into()))); }
    Expr::Call(Op::Concat, parts)
}

// The older {"base": 1.4, "stops": [[10, 1], [16, 8]]} of the zoom. ramps: whether what it gives can be mixed.
pub fn zoom_function(o: &serde_json::Map<String, Json>, ramps: bool, one: &dyn Fn(&Json) -> Result<Expr, String>) -> Result<Expr, String> {
    if o.contains_key("property") { return Err("an old function of a property".into()); }
    let mut list = Vec::new();
    for s in o.get("stops").and_then(Json::as_array).ok_or("an object without \"stops\"")? {
        let (at, v) = match s.as_array().map(Vec::as_slice) { Some([at, v]) => (at.as_f64().ok_or("a stop without a zoom")?, one(v)?), _ => return Err("an odd stop".into()) };
        if list.last().is_some_and(|l: &(f64, Expr)| l.0 >= at) { return Err("stops that don't rise".into()); }
        list.push((at, v));
    }
    if list.is_empty() { return Err("no stops".into()); }
    let ramps = match o.get("type").and_then(Json::as_str) { None => ramps, Some("exponential") => true, Some("interval") => false, Some(t) => return Err(format!("an old \"{t}\" function")) };
    let e = if ramps { Expr::Ramp(Ease::Exp(o.get("base").and_then(Json::as_f64).unwrap_or(1.0)), Box::new(Expr::Zoom), list) }
        else { let first = list.remove(0).1; Expr::Step(Box::new(Expr::Zoom), Box::new(first), list) };
    Ok(e.reduced(None))
}
