// The properties a layer may have: what each has to be, and what it is when the style doesn't say or it can't be worked out.
// From the style spec's own list (v8.json).
use super::color;
use super::expr::{Out, Section};
use std::sync::Arc;

#[derive(Copy, Clone, Debug, PartialEq)]
pub enum Want { Color, Num, Bool, Str, List, Format, Padding }

// A property's kind and default. None for one this map doesn't know.
pub fn known(name: &str) -> Option<(Want, Out)> {
    let num = |n: f64| (Want::Num, Out::Num(n));
    let color = |a: f32| (Want::Color, Out::Color([0.0, 0.0, 0.0, a]));
    let word = |s: &str| (Want::Str, Out::Str(s.into()));
    let is = |b: bool| (Want::Bool, Out::Bool(b));
    let list = |l: &[f64]| (Want::List, Out::List(l.iter().map(|n| Out::Num(*n)).collect()));
    Some(match name {
        "background-color" | "fill-color" | "line-color" | "text-color" | "icon-color" | "fill-extrusion-color" => color(1.0),
        "text-halo-color" | "icon-halo-color" | "fill-outline-color" => color(0.0),
        "background-opacity" | "fill-opacity" | "line-opacity" | "text-opacity" | "icon-opacity" | "fill-extrusion-opacity" | "raster-opacity" => num(1.0),
        "line-width" | "icon-size" => num(1.0),
        "line-gap-width" | "line-blur" | "text-halo-width" | "icon-halo-width" | "text-halo-blur" | "icon-halo-blur" | "fill-extrusion-height"
            | "fill-extrusion-base" | "icon-rotate" | "text-letter-spacing" | "text-radial-offset" | "text-rotate" => num(0.0),
        "line-dasharray" => list(&[]),
        "text-translate" | "icon-translate" | "icon-offset" | "text-offset" => list(&[0.0, 0.0]),
        "fill-antialias" | "text-keep-upright" => is(true),
        "icon-allow-overlap" | "icon-ignore-placement" | "icon-optional" | "icon-keep-upright" | "text-allow-overlap" | "text-ignore-placement"
            | "text-optional" | "symbol-avoid-edges" => is(false),
        "line-cap" => word("butt"), "line-join" => word("miter"), "line-miter-limit" => num(2.0), "line-round-limit" => num(1.05),
        "symbol-placement" => word("point"), "symbol-spacing" => num(250.0), "symbol-z-order" => word("auto"),
        "symbol-sort-key" | "line-sort-key" | "fill-sort-key" => (Want::Num, Out::Null),
        "icon-image" => (Want::Str, Out::Null),
        "icon-padding" => (Want::Padding, Out::Num(2.0)), "text-padding" => num(2.0),
        "icon-anchor" | "text-anchor" | "text-justify" => word("center"),
        "icon-rotation-alignment" | "text-rotation-alignment" | "icon-pitch-alignment" | "text-pitch-alignment" => word("auto"),
        "text-field" => (Want::Format, Out::Format(Vec::new())),
        "text-font" => (Want::List, Out::List(["Open Sans Regular", "Arial Unicode MS Regular"].iter().map(|s| Out::Str((*s).into())).collect())),
        "text-size" => num(16.0), "text-max-width" => num(10.0), "text-line-height" => num(1.2), "text-max-angle" => num(45.0),
        "text-variable-anchor" => (Want::List, Out::Null),
        "text-transform" => word("none"), "visibility" => word("visible"),
        "text-translate-anchor" | "icon-translate-anchor" => word("map"),
        _ => return None,
    })
}

pub fn default(name: &str) -> Out { known(name).map_or(Out::Null, |k| k.1) }

// What came out, as the property needs it. None when it can't be that: the default stands.
pub fn cast(name: &str, o: Out) -> Option<Out> { fit(known(name)?.0, o) }

pub fn fit(want: Want, o: Out) -> Option<Out> {
    match (want, o) {
        (Want::Format, Out::Format(f)) => Some(Out::Format(f)),
        (Want::Format, Out::Bad) | (_, Out::Null | Out::Bad) => None,
        (Want::Format, o) => { let text: Arc<str> = o.text(); Some(Out::Format(vec![Section { text, scale: None, font: None, color: None }])) }
        (Want::Color, Out::Color(c)) => Some(Out::Color(c)),
        (Want::Color, Out::Str(s)) => color::parse(&s).map(Out::Color),
        (Want::Num | Want::Padding, Out::Num(n)) if n.is_finite() => Some(Out::Num(n)),
        (Want::Str, o @ (Out::Num(_) | Out::Bool(_))) => Some(Out::Str(o.text())),
        (Want::Bool, o @ Out::Bool(_)) | (Want::Str, o @ Out::Str(_)) | (Want::List | Want::Padding, o @ Out::List(_)) => Some(o),
        _ => None,
    }
}
